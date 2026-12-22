/*
 * Copyright (C) 2026 Philip Helger (www.helger.com)
 * philip[at]helger[dot]com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.helger.phoss.ap.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.ClassRule;
import org.junit.Test;

import com.helger.base.state.EChange;
import com.helger.base.state.EContinue;
import com.helger.base.timing.StopWatch;
import com.helger.base.wrapper.Wrapper;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.db.api.helper.DBSystemHelper;
import com.helger.db.jdbc.callback.ConstantPreparedStatementDataProvider;
import com.helger.db.jdbc.executor.DBExecutor;
import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.phase4.duplicate.IAS4DuplicateItem;
import com.helger.phase4.duplicate.IAS4DuplicateManager;
import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppolid.peppol.doctype.EPredefinedDocumentTypeIdentifier;
import com.helger.peppolid.peppol.process.EPredefinedProcessIdentifier;
import com.helger.phoss.ap.api.CPhossAP;
import com.helger.phoss.ap.api.IArchivalManager;
import com.helger.phoss.ap.api.IInboundForwardingAttemptManager;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IClaimManager;
import com.helger.phoss.ap.api.IOutboundSendingAttemptManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EAttemptStatus;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.codelist.EMlsReceptionStatus;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.ESourceType;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.codelist.EVerificationResult;
import com.helger.phoss.ap.api.model.IInboundForwardingAttempt;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundSendingAttempt;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.ClaimResult;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.scope.mock.ScopeTestRule;

/**
 * Integration tests for all JDBC managers. Uses in-memory H2 with {@code db/migrate-h2} (kept in
 * sync with {@code db/migrate-postgresql}). All tests share a single scope/connection to avoid
 * issues with the static DataSourceProvider in APDBExecutor.
 *
 * @author Philip Helger
 */
public final class JdbcManagerIntegrationTest
{
  @ClassRule
  public static final ScopeTestRule RULE = new ScopeTestRule ();

  private static String _uniqueID ()
  {
    return "test-" + UUID.randomUUID ().toString ();
  }

  @NonNull
  private static OffsetDateTime _now ()
  {
    return APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();
  }

  // Another pooled connection is what a second AP instance looks like to the database
  private static <T> T _onOtherConnection (@NonNull final Callable <T> aCallable) throws Exception
  {
    final ExecutorService aES = Executors.newSingleThreadExecutor ();
    try
    {
      return aES.submit (aCallable).get (30, TimeUnit.SECONDS);
    }
    finally
    {
      aES.shutdownNow ();
    }
  }

  // Like an instance in the middle of an archival: this thread holds the row lock meanwhile
  private static <T> T _onOtherConnectionWhileRowLocked (@NonNull final String sTable,
                                                         @NonNull final String sID,
                                                         @NonNull final Callable <T> aCallable)
  {
    final var aJdbcConfig = APJdbcMetaManager.getJdbcConfig ();
    final String sTableNamePrefix = DBSystemHelper.getTableNamePrefix (aJdbcConfig.getJdbcDatabaseSystemType (),
                                                                       aJdbcConfig.getJdbcSchema ());
    final DBExecutor aExecutor = APDBExecutor.createNew ().get ();
    final Wrapper <T> aRet = new Wrapper <> ();
    assertTrue (aExecutor.performInTransaction ( () -> {
      final ICommonsList <DBResultRow> aRows = aExecutor.queryAll ("SELECT id FROM " +
                                                                   sTableNamePrefix +
                                                                   sTable +
                                                                   " WHERE id=?" +
                                                                   AbstractAPJdbcManager.getForUpdateClause (aJdbcConfig.getJdbcDatabaseSystemType ()),
                                                                   new ConstantPreparedStatementDataProvider (sID));
      assertEquals (1, aRows.size ());

      final StopWatch aSW = StopWatch.createdStarted ();
      aRet.set (_onOtherConnection (aCallable));
      // A lock timeout fails as well - only the duration tells skipping from waiting
      assertTrue ("Waited " + aSW.stopAndGetDuration () + " for the row lock", aSW.getMillis () < 1_000);
    }).isSuccess ());
    return aRet.get ();
  }

  // --- OutboundTransactionManager ---

  private static String _createOutboundTx (@NonNull final OffsetDateTime aCreationDT,
                                           @Nullable final String sMlsTo,
                                           @Nullable final EPeppolMLSType eMlsType)
  {
    return APJdbcMetaManager.getOutboundTransactionMgr ()
                            .create (ETransactionType.BUSINESS_DOCUMENT,
                                     "iso6523-actorid-upis::9915:sender",
                                     "iso6523-actorid-upis::9915:receiver",
                                     "busdox-docid-qns::urn:test:invoice",
                                     "cenbii-procid-ubl::urn:test:process",
                                     _uniqueID (),
                                     ESourceType.PAYLOAD_ONLY,
                                     "/tmp/test-outbound.sbd",
                                     1024L,
                                     "abc123hash012345678901234567890123456789012345678901234567890123",
                                     "DE",
                                     aCreationDT,
                                     sMlsTo,
                                     null,
                                     null,
                                     null,
                                     null,
                                     null,
                                     null,
                                     null,
                                     null,
                                     eMlsType,
                                     null);
  }

  private static String _createOutboundTx (@NonNull final OffsetDateTime aCreationDT)
  {
    return _createOutboundTx (aCreationDT, null, null);
  }

  // An MLS pending cutoff that holds nothing back
  @NonNull
  private static OffsetDateTime _noMlsHold ()
  {
    return _now ().plusMinutes (1);
  }

  private static String _createOutboundTx ()
  {
    return _createOutboundTx (_now ());
  }

  @Test
  public void testIsDBConnectionPossible ()
  {
    // Make sure the manager is initialised - the check itself never initialises it
    assertNotNull (APJdbcMetaManager.getJdbcConfig ());
    assertTrue (APJdbcMetaManager.isDBConnectionPossible (1));
  }

  @Test
  public void testOutboundCreateAndGetByID ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (sID, aTx.getID ());
    assertEquals (ETransactionType.BUSINESS_DOCUMENT, aTx.getTransactionType ());
    assertEquals ("iso6523-actorid-upis::9915:sender", aTx.getSenderID ());
    assertEquals ("iso6523-actorid-upis::9915:receiver", aTx.getReceiverID ());
    assertEquals ("busdox-docid-qns::urn:test:invoice", aTx.getDocTypeID ());
    assertEquals ("cenbii-procid-ubl::urn:test:process", aTx.getProcessID ());
    assertEquals (ESourceType.PAYLOAD_ONLY, aTx.getSourceType ());
    assertEquals ("/tmp/test-outbound.sbd", aTx.getDocumentPath ());
    assertEquals (1024L, aTx.getDocumentSize ());
    assertEquals ("abc123hash012345678901234567890123456789012345678901234567890123", aTx.getDocumentHash ());
    assertEquals ("DE", aTx.getC1CountryCode ());
    assertEquals (EOutboundStatus.PENDING, aTx.getStatus ());
    assertEquals (0, aTx.getAttemptCount ());
    assertNotNull (aTx.getCreatedDT ());
    assertNull (aTx.getCompletedDT ());
    assertEquals (EReportingStatus.PENDING, aTx.getReportingStatus ());
    assertNull (aTx.getNextRetryDT ());
    assertNull (aTx.getErrorDetails ());
    assertNull (aTx.getMlsTo ());
    assertEquals (EMlsReceptionStatus.PENDING, aTx.getMlsStatus ());
    assertNull (aTx.getMlsReceivedDT ());
    assertNull (aTx.getMlsID ());
    assertNull (aTx.getMlsInboundTransactionID ());
    assertNull (aTx.getCustom1 ());
    assertNull (aTx.getCustom2 ());
    assertNull (aTx.getCustom3 ());
  }

  @Test
  public void testOutboundGetByIDNotFound ()
  {
    assertNull (APJdbcMetaManager.getOutboundTransactionMgr ().getByID ("non-existent-id"));
  }

  @Test
  public void testOutboundGetBySbdhInstanceID ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sSbdhID = _uniqueID ();
    final String sID = aMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    sSbdhID,
                                    ESourceType.PAYLOAD_ONLY,
                                    "/tmp/test.sbd",
                                    512L,
                                    "hash456",
                                    "AT",
                                    _now (),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getBySbdhInstanceID (sSbdhID);
    assertNotNull (aTx);
    assertEquals (sID, aTx.getID ());
    assertEquals (sSbdhID, aTx.getSbdhInstanceID ());
  }

  @Test
  public void testOutboundGetBySbdhInstanceIDNotFound ()
  {
    assertNull (APJdbcMetaManager.getOutboundTransactionMgr ().getBySbdhInstanceID ("non-existent-sbdh"));
  }

  @Test
  public void testOutboundCreateWithMlsFields ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = aMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    _uniqueID (),
                                    ESourceType.PAYLOAD_ONLY,
                                    "/tmp/test.sbd",
                                    256L,
                                    "hashMls",
                                    "DE",
                                    _now (),
                                    "iso6523-actorid-upis::9915:mlsto",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals ("iso6523-actorid-upis::9915:mlsto", aTx.getMlsTo ());
    assertEquals (EMlsReceptionStatus.PENDING, aTx.getMlsStatus ());
  }

  @Test
  public void testOutboundCreateMlsResponse ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = aMgr.create (ETransactionType.MLS_RESPONSE,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "mls-doc-type",
                                    "mls-process",
                                    _uniqueID (),
                                    ESourceType.PAYLOAD_ONLY,
                                    "/tmp/test-mls.sbd",
                                    128L,
                                    "hashMlsResp",
                                    "DE",
                                    _now (),
                                    null,
                                    "inbound-tx-ref-123",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (ETransactionType.MLS_RESPONSE, aTx.getTransactionType ());
    assertNull (aTx.getMlsStatus ());
    assertEquals ("inbound-tx-ref-123", aTx.getMlsInboundTransactionID ());
  }

  @Test
  public void testOutboundCreateWithSbdhOverrides ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = aMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:facturx",
                                    "cenbii-procid-ubl::urn:test:process",
                                    _uniqueID (),
                                    ESourceType.PAYLOAD_ONLY,
                                    "/tmp/test-pdf.pdf",
                                    4096L,
                                    "hashPdf01234567890123456789012345678901234567890123456789012345",
                                    "FR",
                                    _now (),
                                    null,
                                    null,
                                    "urn:peppol:doctype:pdf+xml",
                                    "0",
                                    "factur-x",
                                    "application/pdf",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals ("urn:peppol:doctype:pdf+xml", aTx.getSbdhStandard ());
    assertEquals ("0", aTx.getSbdhTypeVersion ());
    assertEquals ("factur-x", aTx.getSbdhType ());
    assertEquals ("application/pdf", aTx.getPayloadMimeType ());
    assertEquals (4096L, aTx.getDocumentSize ());
    assertEquals ("FR", aTx.getC1CountryCode ());
  }

  @Test
  public void testOutboundCreateWithCustomFields ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = aMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    _uniqueID (),
                                    ESourceType.PAYLOAD_ONLY,
                                    "/tmp/test-custom.sbd",
                                    768L,
                                    "hashCustom0123456789012345678901234567890123456789012345678901",
                                    "IT",
                                    _now (),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    "my-custom-1",
                                    "my-custom-2",
                                    "my-custom-3",
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals ("my-custom-1", aTx.getCustom1 ());
    assertEquals ("my-custom-2", aTx.getCustom2 ());
    assertEquals ("my-custom-3", aTx.getCustom3 ());
  }

  @Test
  public void testOutboundCreateWithoutSbdhOverrides ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertNull (aTx.getSbdhStandard ());
    assertNull (aTx.getSbdhTypeVersion ());
    assertNull (aTx.getSbdhType ());
    assertNull (aTx.getPayloadMimeType ());
  }

  @Test
  public void testOutboundCreatePrebuiltSBD ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = aMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    _uniqueID (),
                                    ESourceType.PREBUILT_SBD,
                                    "/tmp/test-prebuilt.sbd",
                                    2048L,
                                    "hashPrebuilt",
                                    "AT",
                                    _now (),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null);
    assertNotNull (sID);

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (ESourceType.PREBUILT_SBD, aTx.getSourceType ());
    assertEquals (2048L, aTx.getDocumentSize ());
  }

  @Test
  public void testOutboundUpdateStatus ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateStatus (sID, EOutboundStatus.SENDING).isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EOutboundStatus.SENDING, aTx.getStatus ());
  }

  @Test
  public void testOutboundUpdateStatusAndRetry ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final OffsetDateTime aNextRetry = _now ().plusHours (1);
    assertTrue (aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, aNextRetry, "Connection refused")
                    .isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EOutboundStatus.FAILED, aTx.getStatus ());
    assertEquals (1, aTx.getAttemptCount ());
    assertNotNull (aTx.getNextRetryDT ());
    assertEquals ("Connection refused", aTx.getErrorDetails ());
  }

  @Test
  public void testOutboundUpdateStatusCompleted ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT).isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EOutboundStatus.SENT, aTx.getStatus ());
    assertNotNull (aTx.getCompletedDT ());
  }

  @Test
  public void testOutboundUpdateMlsStatus ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final OffsetDateTime aMlsReceivedDT = _now ();
    assertTrue (aMgr.updateMlsStatus (sID,
                                      EMlsReceptionStatus.RECEIVED_AP,
                                      aMlsReceivedDT,
                                      "mls-msg-001",
                                      "inbound-mls-tx-001").isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EMlsReceptionStatus.RECEIVED_AP, aTx.getMlsStatus ());
    assertNotNull (aTx.getMlsReceivedDT ());
    assertEquals ("mls-msg-001", aTx.getMlsID ());
    assertEquals ("inbound-mls-tx-001", aTx.getMlsInboundTransactionID ());
  }

  @Test
  public void testOutboundUpdateMlsStatusOnlyFirstWins ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);
    assertEquals (EMlsReceptionStatus.PENDING, aMgr.getByID (sID).getMlsStatus ());

    assertTrue (aMgr.updateMlsStatus (sID,
                                      EMlsReceptionStatus.RECEIVED_AB,
                                      _now (),
                                      "mls-msg-first",
                                      "inbound-mls-tx-first").isSuccess ());

    // Only the first MLS needs to be considered - a second, different one is not stored
    assertTrue (aMgr.updateMlsStatus (sID,
                                      EMlsReceptionStatus.RECEIVED_RE,
                                      _now (),
                                      "mls-msg-second",
                                      "inbound-mls-tx-second").isFailure ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EMlsReceptionStatus.RECEIVED_AB, aTx.getMlsStatus ());
    assertEquals ("mls-msg-first", aTx.getMlsID ());
    assertEquals ("inbound-mls-tx-first", aTx.getMlsInboundTransactionID ());
  }

  @Test
  public void testOutboundUpdateReportingStatus ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED).isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EReportingStatus.REPORTED, aTx.getReportingStatus ());
  }

  @Test
  public void testOutboundGetAllInTransmission ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final ICommonsList <IOutboundTransaction> aList = aMgr.getAllInTransmission ();
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundGetAllForRetry ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    final OffsetDateTime aPast = _now ().minusHours (1);
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, aPast, "test error");

    final ICommonsList <IOutboundTransaction> aList = aMgr.getAllForRetry (100);
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundRetryClaimIsExclusiveAcrossConnections () throws Exception
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, _now ().minusHours (1), "test error");

    final ICommonsList <IOutboundTransaction> aBatchA = aMgr.getAllForRetry (1000);
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sID)));

    // The SELECT does not lock, so the second instance gets the same candidate
    final ICommonsList <IOutboundTransaction> aBatchB = _onOtherConnection ( () -> aMgr.getAllForRetry (1000));
    assertTrue (aBatchB.containsAny (x -> x.getID ().equals (sID)));

    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertFalse (_onOtherConnection ( () -> aMgr.claimForRetry (sID)).isSuccess ());
    assertEquals (EOutboundStatus.SENDING, aMgr.getByID (sID).getStatus ());
  }

  @Test
  public void testOutboundRetryClaimAfterOtherInstanceFailedItAgain () throws Exception
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, _now ().minusHours (1), "test error");

    final ICommonsList <IOutboundTransaction> aBatchA = aMgr.getAllForRetry (1000);
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sID)));

    // B claims it, the attempt fails again
    assertTrue (_onOtherConnection ( () -> aMgr.claimForRetry (sID)).isSuccess ());
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 2, _now ().plusHours (1), "test error");

    // A with its old batch must not claim it before the next retry
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EOutboundStatus.FAILED, aMgr.getByID (sID).getStatus ());
  }

  @Test
  public void testOutboundClaimForRetry ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();

    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EOutboundStatus.PENDING, aMgr.getByID (sID).getStatus ());

    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, _now ().plusHours (1), "test error");
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EOutboundStatus.FAILED, aMgr.getByID (sID).getStatus ());

    aMgr.updateStatusAndRetry (sID, EOutboundStatus.FAILED, 1, _now ().minusHours (1), "test error");
    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EOutboundStatus.SENDING, aMgr.getByID (sID).getStatus ());

    assertFalse (aMgr.claimForRetry (sID).isSuccess ());

    assertFalse (aMgr.claimForRetry ("does-not-exist").isSuccess ());
  }

  @Test
  public void testOutboundClaimForSending ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final Duration aGracePeriod = Duration.ofMinutes (30);

    // Pending
    final String sID = _createOutboundTx ();
    assertTrue (aMgr.claimForSending (sID, aGracePeriod).isSuccess ());
    assertEquals (EOutboundStatus.SENDING, aMgr.getByID (sID).getStatus ());
    assertFalse (aMgr.claimForSending (sID, aGracePeriod).isSuccess ());

    // Marked as recovering, but not yet claimed by the retry scheduler
    final String sRecoveringID = _createOutboundTx ();
    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().plusHours (1)) >= 1);
    assertTrue (aMgr.claimForSending (sRecoveringID, aGracePeriod).isSuccess ());
    assertEquals (EOutboundStatus.SENDING, aMgr.getByID (sRecoveringID).getStatus ());

    // Claimed by the retry scheduler first
    final String sRetriedID = _createOutboundTx ();
    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().minusMinutes (1)) >= 1);
    assertTrue (aMgr.claimForRetry (sRetriedID).isSuccess ());
    assertFalse (aMgr.claimForSending (sRetriedID, aGracePeriod).isSuccess ());

    // Already failed or sent
    final String sFailedID = _createOutboundTx ();
    assertTrue (aMgr.updateStatusAndRetry (sFailedID, EOutboundStatus.FAILED, 1, _now (), "error").isSuccess ());
    assertFalse (aMgr.claimForSending (sFailedID, aGracePeriod).isSuccess ());
    final String sSentID = _createOutboundTx ();
    assertTrue (aMgr.updateStatusAndRetry (sSentID, EOutboundStatus.SENT, 1, null, null).isSuccess ());
    assertFalse (aMgr.claimForSending (sSentID, aGracePeriod).isSuccess ());

    // Created before the grace period - the retry scheduler may claim it already
    final String sOldID = _createOutboundTx (_now ().minus (aGracePeriod).minusMinutes (1));
    assertFalse (aMgr.claimForSending (sOldID, aGracePeriod).isSuccess ());
    assertEquals (EOutboundStatus.PENDING, aMgr.getByID (sOldID).getStatus ());
    assertTrue (aMgr.claimForSending (sOldID, aGracePeriod.plusMinutes (2)).isSuccess ());

    assertFalse (aMgr.claimForSending ("does-not-exist", aGracePeriod).isSuccess ());
  }

  @Test
  public void testOutboundMarkAllInFlightAsRecovering ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sPendingID = _createOutboundTx ();
    final String sSendingID = _createOutboundTx ();
    aMgr.updateStatus (sSendingID, EOutboundStatus.SENDING);
    final String sFailedID = _createOutboundTx ();
    aMgr.updateStatusAndRetry (sFailedID, EOutboundStatus.FAILED, 1, _now ().plusHours (1), "test error");

    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().plusHours (1)) >= 2);
    assertEquals (EOutboundStatus.RECOVERING, aMgr.getByID (sPendingID).getStatus ());
    assertEquals (EOutboundStatus.RECOVERING, aMgr.getByID (sSendingID).getStatus ());
    assertEquals (EOutboundStatus.FAILED, aMgr.getByID (sFailedID).getStatus ());
    assertTrue (aMgr.getAllInTransmission ().containsAny (x -> x.getID ().equals (sSendingID)));

    // Not due before the grace period has passed
    assertFalse (aMgr.getAllForRetry (1000).containsAny (x -> x.getID ().equals (sSendingID)));
    assertFalse (aMgr.claimForRetry (sSendingID).isSuccess ());

    // A recovering transaction is not marked again, so its grace period is not extended or shortened
    aMgr.markAllInFlightAsRecovering (_now ().minusMinutes (1));
    assertFalse (aMgr.claimForRetry (sSendingID).isSuccess ());

    // The instance that is still processing it finishes it
    aMgr.updateStatusCompleted (sPendingID, EOutboundStatus.SENT);
    assertEquals (EOutboundStatus.SENT, aMgr.getByID (sPendingID).getStatus ());
  }

  @Test
  public void testOutboundRecoveringIsRetriedWhenDue ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    aMgr.updateStatus (sID, EOutboundStatus.SENDING);

    // The grace period has already passed
    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().minusMinutes (1)) >= 1);
    assertEquals (EOutboundStatus.RECOVERING, aMgr.getByID (sID).getStatus ());
    assertTrue (aMgr.getAllForRetry (1000).containsAny (x -> x.getID ().equals (sID)));

    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EOutboundStatus.SENDING, aMgr.getByID (sID).getStatus ());
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
  }

  @Test
  public void testOutboundGetAllForArchival ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);

    final ICommonsList <IOutboundTransaction> aList = aMgr.getAllForArchival (100, _now (), _noMlsHold ());
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundGetAllForArchivalHoldsMlsPending ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final String sID = _createOutboundTx ();
    aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);
    assertEquals (EMlsReceptionStatus.PENDING, aMgr.getByID (sID).getMlsStatus ());

    // Still waiting for the MLS and sent after the cutoff: held back
    final OffsetDateTime aPastMlsCutoff = _now ().minusMinutes (85);
    assertFalse (aMgr.getAllForArchival (100_000, _now (), aPastMlsCutoff).containsAny (x -> x.getID ().equals (sID)));
    assertFalse (aArchivalMgr.archiveOutboundTransaction (sID, _now (), aPastMlsCutoff).isSuccess ());

    // Sent before the cutoff: archived even without an MLS
    assertTrue (aMgr.getAllForArchival (100_000, _now (), _noMlsHold ()).containsAny (x -> x.getID ().equals (sID)));

    // Once the MLS was received, the cutoff does not matter
    aMgr.updateMlsStatus (sID, EMlsReceptionStatus.RECEIVED_AP, _now (), _uniqueID (), null);
    assertTrue (aMgr.getAllForArchival (100_000, _now (), aPastMlsCutoff).containsAny (x -> x.getID ().equals (sID)));
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sID, _now (), aPastMlsCutoff).isSuccess ());
  }

  @Test
  public void testOutboundGetAllForArchivalExcludedFromReporting ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT);
    aMgr.updateReportingStatus (sID, EReportingStatus.EXCLUDED);

    // Transactions excluded from Peppol Reporting must be archived as well
    final ICommonsList <IOutboundTransaction> aList = aMgr.getAllForArchival (100, _now (), _noMlsHold ());
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundFailedFinalStateSetsCompletedDT ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();

    // A retryable failure is not completed
    final String sFailedID = _createOutboundTx ();
    assertTrue (aMgr.updateStatusAndRetry (sFailedID, EOutboundStatus.FAILED, 1, _now (), "error").isSuccess ());
    assertNull (aMgr.getByID (sFailedID).getCompletedDT ());

    // Both failed final states are completed
    final String sPermFailedID = _createOutboundTx ();
    assertTrue (aMgr.updateStatusAndRetry (sPermFailedID, EOutboundStatus.PERMANENTLY_FAILED, 3, null, "error")
                    .isSuccess ());
    final IOutboundTransaction aPermFailedTx = aMgr.getByID (sPermFailedID);
    assertEquals (EOutboundStatus.PERMANENTLY_FAILED, aPermFailedTx.getStatus ());
    assertEquals (3, aPermFailedTx.getAttemptCount ());
    assertEquals ("error", aPermFailedTx.getErrorDetails ());
    assertNotNull (aPermFailedTx.getCompletedDT ());

    final String sRejectedID = _createOutboundTx ();
    assertTrue (aMgr.updateStatus (sRejectedID, EOutboundStatus.REJECTED).isSuccess ());
    assertEquals (EOutboundStatus.REJECTED, aMgr.getByID (sRejectedID).getStatus ());
    assertNotNull (aMgr.getByID (sRejectedID).getCompletedDT ());
  }

  @Test
  public void testOutboundClose ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();

    // Unknown transaction
    assertFalse (aMgr.close ("does-not-exist", null).isSuccess ());

    // Only failed transactions can be closed
    final String sSentID = _createOutboundTx ();
    aMgr.updateStatusCompleted (sSentID, EOutboundStatus.SENT);
    assertFalse (aMgr.close (sSentID, "note").isSuccess ());
    assertNull (aMgr.getByID (sSentID).getClosedDT ());

    final String sID = _createOutboundTx ();
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    assertNull (aMgr.getByID (sID).getClosedDT ());
    assertTrue (aMgr.close (sID, "Sent again as a new transaction").isSuccess ());

    final IOutboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx.getClosedDT ());
    assertEquals ("Sent again as a new transaction", aTx.getClosedNote ());
    // The status is not touched
    assertEquals (EOutboundStatus.PERMANENTLY_FAILED, aTx.getStatus ());

    // A closed transaction cannot be closed again - the first note stays
    assertFalse (aMgr.close (sID, "other").isSuccess ());
    assertEquals ("Sent again as a new transaction", aMgr.getByID (sID).getClosedNote ());

    // The note is optional
    final String sRejectedID = _createOutboundTx ();
    aMgr.updateStatus (sRejectedID, EOutboundStatus.REJECTED);
    assertTrue (aMgr.close (sRejectedID, null).isSuccess ());
    assertNotNull (aMgr.getByID (sRejectedID).getClosedDT ());
    assertNull (aMgr.getByID (sRejectedID).getClosedNote ());
  }

  @Test
  public void testOutboundGetAllForArchivalFailed ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    // Failed transactions never get a Peppol Reporting record - the reporting status stays pending
    aMgr.updateStatusAndRetry (sID, EOutboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    assertEquals (EReportingStatus.PENDING, aMgr.getByID (sID).getReportingStatus ());

    // Failed after the cutoff and not closed: not archived yet
    final OffsetDateTime aPastCutoff = _now ().minusDays (30);
    assertFalse (aMgr.getAllForArchival (1000, aPastCutoff, _noMlsHold ()).containsAny (x -> x.getID ().equals (sID)));

    // Failed before the cutoff: archived without being closed
    assertTrue (aMgr.getAllForArchival (1000, _now ().plusMinutes (1), _noMlsHold ()).containsAny (x -> x.getID ().equals (sID)));

    // Closed: archived independent of the cutoff
    aMgr.close (sID, null);
    assertTrue (aMgr.getAllForArchival (1000, aPastCutoff, _noMlsHold ()).containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundGetAllForArchivalSentNeedsReporting ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final String sID = _createOutboundTx ();
    assertNotNull (sID);

    // A sent transaction still waits for its Peppol Reporting, even if the cutoff passed
    aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT);
    assertFalse (aMgr.getAllForArchival (1000, _now ().plusMinutes (1), _noMlsHold ()).containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testOutboundGetAllWaitingForMls ()
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();

    final String sDefaultTypeID = _createOutboundTx (_now (), null, null);
    aMgr.updateStatusCompleted (sDefaultTypeID, EOutboundStatus.SENT);
    final String sAlwaysSendID = _createOutboundTx (_now (), null, EPeppolMLSType.ALWAYS_SEND);
    aMgr.updateStatusCompleted (sAlwaysSendID, EOutboundStatus.SENT);
    // No MLS is the regular outcome
    final String sFailureOnlyID = _createOutboundTx (_now (), null, EPeppolMLSType.FAILURE_ONLY);
    aMgr.updateStatusCompleted (sFailureOnlyID, EOutboundStatus.SENT);
    // The MLS is not necessarily sent to this AP
    final String sMlsToID = _createOutboundTx (_now (), "iso6523-actorid-upis::0242:000000", null);
    aMgr.updateStatusCompleted (sMlsToID, EOutboundStatus.SENT);
    // Not sent yet
    final String sPendingID = _createOutboundTx (_now (), null, null);
    // MLS already received
    final String sReceivedID = _createOutboundTx (_now (), null, null);
    aMgr.updateStatusCompleted (sReceivedID, EOutboundStatus.SENT);
    aMgr.updateMlsStatus (sReceivedID, EMlsReceptionStatus.RECEIVED_AP, _now (), _uniqueID (), null);

    ICommonsList <IOutboundTransaction> aList = aMgr.getAllWaitingForMls (null, EPeppolMLSType.ALWAYS_SEND);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sDefaultTypeID)));
    assertTrue (aList.containsAny (x -> x.getID ().equals (sAlwaysSendID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sFailureOnlyID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sMlsToID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sPendingID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sReceivedID)));

    // Without an own MLS type the configured default applies
    aList = aMgr.getAllWaitingForMls (null, EPeppolMLSType.FAILURE_ONLY);
    assertFalse (aList.containsAny (x -> x.getID ().equals (sDefaultTypeID)));
    assertTrue (aList.containsAny (x -> x.getID ().equals (sAlwaysSendID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sFailureOnlyID)));

    // Only the ones sent before the provided date time
    aList = aMgr.getAllWaitingForMls (_now ().minusMinutes (25), EPeppolMLSType.ALWAYS_SEND);
    assertFalse (aList.containsAny (x -> x.getID ().equals (sDefaultTypeID)));
    aList = aMgr.getAllWaitingForMls (_now ().plusMinutes (1), EPeppolMLSType.ALWAYS_SEND);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sDefaultTypeID)));
  }

  @Test
  public void testOutboundGetAllForMlsMissingNotification () throws Exception
  {
    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IClaimManager aClaimMgr = APJdbcMetaManager.getClaimMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final String sClaimType = CPhossAP.CLAIM_TYPE_OUTBOUND_MLS_MISSING;

    final String sID = _createOutboundTx ();
    aMgr.updateStatusCompleted (sID, EOutboundStatus.SENT);

    // Not overdue yet
    assertFalse (aMgr.getAllForMlsMissingNotification (100_000, _now ().minusMinutes (25), EPeppolMLSType.ALWAYS_SEND)
                     .containsAny (x -> x.getID ().equals (sID)));
    final OffsetDateTime aMaxCompletedDT = _now ().plusMinutes (1);
    assertTrue (aMgr.getAllForMlsMissingNotification (100_000, aMaxCompletedDT, EPeppolMLSType.ALWAYS_SEND)
                    .containsAny (x -> x.getID ().equals (sID)));

    // Being notified
    final ClaimResult aClaim = aClaimMgr.tryClaim (sClaimType, sID, Duration.ofHours (1), false);
    assertTrue (aClaim.isSuccess ());
    assertFalse (aMgr.getAllForMlsMissingNotification (100_000, aMaxCompletedDT, EPeppolMLSType.ALWAYS_SEND)
                     .containsAny (x -> x.getID ().equals (sID)));

    // A failed notification is retried
    assertTrue (aClaimMgr.markFailed (sClaimType, sID, aClaim.getClaimToken ()).isSuccess ());
    assertTrue (aMgr.getAllForMlsMissingNotification (100_000, aMaxCompletedDT, EPeppolMLSType.ALWAYS_SEND)
                    .containsAny (x -> x.getID ().equals (sID)));

    // An expired lease is taken over
    final ClaimResult aShortClaim = aClaimMgr.tryClaim (sClaimType, sID, Duration.ofMillis (1), false);
    assertTrue (aShortClaim.isSuccess ());
    Thread.sleep (50);
    assertTrue (aMgr.getAllForMlsMissingNotification (100_000, _now ().plusMinutes (1), EPeppolMLSType.ALWAYS_SEND)
                    .containsAny (x -> x.getID ().equals (sID)));

    // Notified - never again
    final ClaimResult aDoneClaim = aClaimMgr.tryClaim (sClaimType, sID, Duration.ofHours (1), false);
    assertTrue (aDoneClaim.isSuccess ());
    assertTrue (aClaimMgr.markDone (sClaimType, sID, aDoneClaim.getClaimToken ()).isSuccess ());
    assertFalse (aMgr.getAllForMlsMissingNotification (100_000, _now ().plusMinutes (1), EPeppolMLSType.ALWAYS_SEND)
                     .containsAny (x -> x.getID ().equals (sID)));
    // Still listed as waiting
    assertTrue (aMgr.getAllWaitingForMls (null, EPeppolMLSType.ALWAYS_SEND).containsAny (x -> x.getID ().equals (sID)));
    assertTrue (aClaimMgr.tryClaim (sClaimType, sID, Duration.ofHours (1), false).isAlreadyDone ());

    // The archival removes the claim together with the transaction
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sID, _now (), _noMlsHold ()).isSuccess ());
    final ClaimResult aAfterArchival = aClaimMgr.tryClaim (sClaimType, sID, Duration.ofHours (1), false);
    assertTrue (aAfterArchival.isSuccess ());
    aClaimMgr.markDone (sClaimType, sID, aAfterArchival.getClaimToken ());
  }

  // --- InboundTransactionManager ---

  private static String _createInboundTx ()
  {
    return _createInboundTx ("busdox-docid-qns::urn:test:invoice", "cenbii-procid-ubl::urn:test:process");
  }

  private static String _createInboundTx (@NonNull final String sDocTypeID, @NonNull final String sProcessID)
  {
    return _createInboundTx (sDocTypeID, sProcessID, EPeppolMLSType.ALWAYS_SEND);
  }

  private static String _createInboundTx (@NonNull final String sDocTypeID,
                                          @NonNull final String sProcessID,
                                          @NonNull final EPeppolMLSType eMlsType)
  {
    return APJdbcMetaManager.getInboundTransactionMgr ()
                            .create (_uniqueID (),
                                     "POP000001",
                                     "POP000002",
                                     "CN=TestCert",
                                     "iso6523-actorid-upis::9915:sender",
                                     "iso6523-actorid-upis::9915:receiver",
                                     sDocTypeID,
                                     sProcessID,
                                     "/tmp/test-inbound.sbd",
                                     2048L,
                                     "sha256hash012345678901234567890123456789012345678901234567890123",
                                     _uniqueID (),
                                     _now (),
                                     _uniqueID (),
                                     "DE",
                                     false,
                                     false,
                                     null,
                                     eMlsType);
  }

  @Test
  public void testInboundCreateAndGetByID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (sID, aTx.getID ());
    assertEquals ("POP000001", aTx.getC2SeatID ());
    assertEquals ("POP000002", aTx.getC3SeatID ());
    assertEquals ("CN=TestCert", aTx.getSigningCertCN ());
    assertEquals ("iso6523-actorid-upis::9915:sender", aTx.getSenderID ());
    assertEquals ("iso6523-actorid-upis::9915:receiver", aTx.getReceiverID ());
    assertEquals ("/tmp/test-inbound.sbd", aTx.getDocumentPath ());
    assertEquals (2048L, aTx.getDocumentSize ());
    assertEquals ("sha256hash012345678901234567890123456789012345678901234567890123", aTx.getDocumentHash ());
    assertEquals ("DE", aTx.getC1CountryCode ());
    assertFalse (aTx.isDuplicateAS4 ());
    assertFalse (aTx.isDuplicateSBDH ());
    assertEquals (EInboundStatus.RECEIVED, aTx.getStatus ());
    assertEquals (0, aTx.getAttemptCount ());
    assertNotNull (aTx.getReceivedDT ());
    assertNull (aTx.getCompletedDT ());
    assertEquals (EReportingStatus.PENDING, aTx.getReportingStatus ());
    assertNull (aTx.getMlsTo ());
    assertEquals (EPeppolMLSType.ALWAYS_SEND, aTx.getMlsType ());
    assertNull (aTx.getMlsResponseCode ());
    assertNull (aTx.getMlsOutboundTransactionID ());
  }

  @Test
  public void testInboundGetByIDNotFound ()
  {
    assertNull (APJdbcMetaManager.getInboundTransactionMgr ().getByID ("non-existent-id"));
  }

  @Test
  public void testInboundGetByAS4MessageID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sAS4MsgID = _uniqueID ();
    final String sID = aMgr.create (_uniqueID (),
                                    "POP000001",
                                    "POP000002",
                                    "CN=TestCert",
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    "/tmp/test.sbd",
                                    100L,
                                    "hash1",
                                    sAS4MsgID,
                                    _now (),
                                    _uniqueID (),
                                    "AT",
                                    false,
                                    false,
                                    null,
                                    EPeppolMLSType.FAILURE_ONLY);
    assertNotNull (sID);

    final IInboundTransaction aTx = aMgr.getByAS4MessageID (sAS4MsgID);
    assertNotNull (aTx);
    assertEquals (sID, aTx.getID ());
  }

  @Test
  public void testInboundContainsByAS4MessageID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sAS4MsgID = _uniqueID ();
    assertFalse (aMgr.containsByAS4MessageID (sAS4MsgID));

    aMgr.create (_uniqueID (),
                 "POP000001",
                 "POP000002",
                 "CN=TestCert",
                 "iso6523-actorid-upis::9915:sender",
                 "iso6523-actorid-upis::9915:receiver",
                 "busdox-docid-qns::urn:test:invoice",
                 "cenbii-procid-ubl::urn:test:process",
                 "/tmp/test.sbd",
                 100L,
                 "hash2",
                 sAS4MsgID,
                 _now (),
                 _uniqueID (),
                 "DE",
                 false,
                 false,
                 null,
                 EPeppolMLSType.ALWAYS_SEND);

    assertTrue (aMgr.containsByAS4MessageID (sAS4MsgID));
  }

  @Test
  public void testInboundGetBySbdhInstanceID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sSbdhID = _uniqueID ();
    final String sID = aMgr.create (_uniqueID (),
                                    "POP000001",
                                    "POP000002",
                                    "CN=TestCert",
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    "/tmp/test.sbd",
                                    100L,
                                    "hash3",
                                    _uniqueID (),
                                    _now (),
                                    sSbdhID,
                                    "DE",
                                    false,
                                    false,
                                    null,
                                    EPeppolMLSType.ALWAYS_SEND);
    assertNotNull (sID);

    final IInboundTransaction aTx = aMgr.getBySbdhInstanceID (sSbdhID);
    assertNotNull (aTx);
    assertEquals (sID, aTx.getID ());
    assertEquals (sSbdhID, aTx.getSbdhInstanceID ());
  }

  @Test
  public void testInboundContainsBySbdhInstanceID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sSbdhID = _uniqueID ();
    assertFalse (aMgr.containsBySbdhInstanceID (sSbdhID));

    aMgr.create (_uniqueID (),
                 "POP000001",
                 "POP000002",
                 "CN=TestCert",
                 "iso6523-actorid-upis::9915:sender",
                 "iso6523-actorid-upis::9915:receiver",
                 "busdox-docid-qns::urn:test:invoice",
                 "cenbii-procid-ubl::urn:test:process",
                 "/tmp/test.sbd",
                 100L,
                 "hash4",
                 _uniqueID (),
                 _now (),
                 sSbdhID,
                 "DE",
                 false,
                 false,
                 null,
                 EPeppolMLSType.ALWAYS_SEND);

    assertTrue (aMgr.containsBySbdhInstanceID (sSbdhID));
  }

  @Test
  public void testInboundCreateWithDuplicateFlags ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = aMgr.create (_uniqueID (),
                                    "POP000001",
                                    "POP000002",
                                    "CN=TestCert",
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    "/tmp/test.sbd",
                                    100L,
                                    "hash5",
                                    _uniqueID (),
                                    _now (),
                                    _uniqueID (),
                                    "DE",
                                    true,
                                    true,
                                    null,
                                    EPeppolMLSType.ALWAYS_SEND);
    assertNotNull (sID);

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertTrue (aTx.isDuplicateAS4 ());
    assertTrue (aTx.isDuplicateSBDH ());
  }

  @Test
  public void testInboundCreateWithMlsTo ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = aMgr.create (_uniqueID (),
                                    "POP000001",
                                    "POP000002",
                                    "CN=TestCert",
                                    "iso6523-actorid-upis::9915:sender",
                                    "iso6523-actorid-upis::9915:receiver",
                                    "busdox-docid-qns::urn:test:invoice",
                                    "cenbii-procid-ubl::urn:test:process",
                                    "/tmp/test.sbd",
                                    100L,
                                    "hash6",
                                    _uniqueID (),
                                    _now (),
                                    _uniqueID (),
                                    "DE",
                                    false,
                                    false,
                                    "iso6523-actorid-upis::9915:mlsto",
                                    EPeppolMLSType.FAILURE_ONLY);
    assertNotNull (sID);

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals ("iso6523-actorid-upis::9915:mlsto", aTx.getMlsTo ());
    assertEquals (EPeppolMLSType.FAILURE_ONLY, aTx.getMlsType ());
  }

  @Test
  public void testInboundUpdateStatus ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateStatus (sID, EInboundStatus.FORWARDING).isSuccess ());

    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());
  }

  @Test
  public void testInboundUpdateStatusAndRetry ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    final OffsetDateTime aNextRetry = _now ().plusHours (1);
    assertTrue (aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, aNextRetry, "Forwarding timeout")
                    .isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EInboundStatus.FORWARD_FAILED, aTx.getStatus ());
    assertEquals (1, aTx.getAttemptCount ());
    assertNotNull (aTx.getNextRetryDT ());
    assertEquals ("Forwarding timeout", aTx.getErrorDetails ());
  }

  @Test
  public void testInboundUpdateStatusCompleted ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED).isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EInboundStatus.FORWARDED, aTx.getStatus ());
    assertNotNull (aTx.getCompletedDT ());
  }

  @Test
  public void testInboundUpdateVerificationResult ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // Nothing verified yet
    assertNull (aMgr.getByID (sID).getVerificationResult ());
    assertNull (aMgr.getByID (sID).getVerificationDetails ());

    final String sDetails = "[{\"level\":\"error\",\"type\":\"business_rule\",\"code\":\"PEPPOL-EN16931-R001\",\"description\":\"Missing ID\"}]";
    assertTrue (aMgr.updateVerificationResult (sID, EVerificationResult.REJECTED, sDetails).isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EVerificationResult.REJECTED, aTx.getVerificationResult ());
    assertEquals (sDetails, aTx.getVerificationDetails ());
  }

  @Test
  public void testInboundUpdateVerificationResultWithoutDetails ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateVerificationResult (sID, EVerificationResult.PASSED, null).isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EVerificationResult.PASSED, aTx.getVerificationResult ());
    assertNull (aTx.getVerificationDetails ());
  }

  @Test
  public void testInboundVerificationResultSurvivesStatusCompleted ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    final String sDetails = "[{\"level\":\"error\",\"type\":\"business_rule\",\"description\":\"Nope\"}]";
    assertTrue (aMgr.updateVerificationResult (sID, EVerificationResult.REJECTED, sDetails).isSuccess ());
    assertTrue (aMgr.updateStatusAndNextRetry (sID, EInboundStatus.FORWARD_FAILED, _now (), "some error").isSuccess ());

    // "updateStatusCompleted" deliberately clears the error details and the next retry - but it
    // must not touch the verification verdict, because that has to outlive the forwarding
    assertTrue (aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED).isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EInboundStatus.FORWARDED, aTx.getStatus ());
    assertNull (aTx.getErrorDetails ());
    assertNull (aTx.getNextRetryDT ());
    assertEquals (EVerificationResult.REJECTED, aTx.getVerificationResult ());
    assertEquals (sDetails, aTx.getVerificationDetails ());
  }

  @Test
  public void testInboundUpdateMlsCorrelatedOutboundTransactionID ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // Not correlated yet
    assertNull (aMgr.getByID (sID).getMlsCorrelatedOutboundTransactionID ());

    final String sOutboundTxID = _uniqueID ();
    assertTrue (aMgr.updateMlsCorrelatedOutboundTransactionID (sID, sOutboundTxID).isSuccess ());
    assertEquals (sOutboundTxID, aMgr.getByID (sID).getMlsCorrelatedOutboundTransactionID ());

    // The other MLS fields are not touched
    assertNull (aMgr.getByID (sID).getMlsOutboundTransactionID ());

    // Unknown transaction - an ID of the regular length, because DB2 rejects a longer one
    assertTrue (aMgr.updateMlsCorrelatedOutboundTransactionID (UUID.randomUUID ().toString (), sOutboundTxID)
                    .isFailure ());
  }

  @Test
  public void testInboundUpdateC4CountryCode ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateC4CountryCode (sID, "AT").isSuccess ());

    assertEquals ("AT", aMgr.getByID (sID).getC4CountryCode ());
  }

  @Test
  public void testInboundUpdateMlsFields ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateMlsFields (sID, EPeppolMLSResponseCode.ACCEPTANCE, "mls-outbound-tx-001").isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EPeppolMLSResponseCode.ACCEPTANCE, aTx.getMlsResponseCode ());
    assertEquals ("mls-outbound-tx-001", aTx.getMlsOutboundTransactionID ());
  }

  @Test
  public void testInboundUpdateMlsFieldsNull ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateMlsFields (sID, null, null).isSuccess ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertNull (aTx.getMlsResponseCode ());
    assertNull (aTx.getMlsOutboundTransactionID ());
  }

  @Test
  public void testInboundClaimMlsResponseCode ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // The first claim wins
    assertTrue (aMgr.claimMlsResponseCode (sID, EPeppolMLSResponseCode.ACCEPTANCE).isSuccess ());
    assertEquals (EPeppolMLSResponseCode.ACCEPTANCE, aMgr.getByID (sID).getMlsResponseCode ());

    // Every later one is told that the MLS is already decided, and changes nothing
    assertTrue (aMgr.claimMlsResponseCode (sID, EPeppolMLSResponseCode.REJECTION).isFailure ());
    assertEquals (EPeppolMLSResponseCode.ACCEPTANCE, aMgr.getByID (sID).getMlsResponseCode ());
  }

  @Test
  public void testInboundReleaseMlsResponseCodeClaim ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // A claim whose MLS was never created can be given back, so a later attempt can answer C2
    assertTrue (aMgr.claimMlsResponseCode (sID, EPeppolMLSResponseCode.ACCEPTANCE).isSuccess ());
    assertTrue (aMgr.releaseMlsResponseCodeClaim (sID).isSuccess ());
    assertNull (aMgr.getByID (sID).getMlsResponseCode ());

    assertTrue (aMgr.claimMlsResponseCode (sID, EPeppolMLSResponseCode.REJECTION).isSuccess ());
    assertEquals (EPeppolMLSResponseCode.REJECTION, aMgr.getByID (sID).getMlsResponseCode ());
  }

  @Test
  public void testInboundReleaseMlsResponseCodeClaimKeepsSentMls ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // An MLS that made it to an outbound transaction must never be erased by a release
    assertTrue (aMgr.updateMlsFields (sID, EPeppolMLSResponseCode.ACCEPTANCE, "mls-outbound-tx-002").isSuccess ());
    assertTrue (aMgr.releaseMlsResponseCodeClaim (sID).isFailure ());

    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx);
    assertEquals (EPeppolMLSResponseCode.ACCEPTANCE, aTx.getMlsResponseCode ());
    assertEquals ("mls-outbound-tx-002", aTx.getMlsOutboundTransactionID ());
  }

  @Test
  public void testInboundUpdateReportingStatus ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    assertTrue (aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED).isSuccess ());

    assertEquals (EReportingStatus.REPORTED, aMgr.getByID (sID).getReportingStatus ());
  }

  @Test
  public void testInboundGetAllInProcessing ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    final ICommonsList <IInboundTransaction> aList = aMgr.getAllInProcessing ();
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForRetry ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    final OffsetDateTime aPast = _now ().minusHours (1);
    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, aPast, "test error");

    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForRetry (100);
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundRetryClaimIsExclusiveAcrossConnections () throws Exception
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, _now ().minusHours (1), "test error");

    final ICommonsList <IInboundTransaction> aBatchA = aMgr.getAllForRetry (1000);
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sID)));
    final ICommonsList <IInboundTransaction> aBatchB = _onOtherConnection ( () -> aMgr.getAllForRetry (1000));
    assertTrue (aBatchB.containsAny (x -> x.getID ().equals (sID)));

    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertFalse (_onOtherConnection ( () -> aMgr.claimForRetry (sID)).isSuccess ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());
  }

  @Test
  public void testInboundRetryClaimAfterOtherInstanceFailedItAgain () throws Exception
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, _now ().minusHours (1), "test error");

    final ICommonsList <IInboundTransaction> aBatchA = aMgr.getAllForRetry (1000);
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sID)));

    assertTrue (_onOtherConnection ( () -> aMgr.claimForRetry (sID)).isSuccess ());
    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 2, _now ().plusHours (1), "test error");

    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EInboundStatus.FORWARD_FAILED, aMgr.getByID (sID).getStatus ());
  }

  @Test
  public void testInboundClaimForRetry ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();

    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EInboundStatus.RECEIVED, aMgr.getByID (sID).getStatus ());

    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, _now ().plusHours (1), "test error");
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EInboundStatus.FORWARD_FAILED, aMgr.getByID (sID).getStatus ());

    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, _now ().minusHours (1), "test error");
    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());

    assertFalse (aMgr.claimForRetry (sID).isSuccess ());

    assertFalse (aMgr.claimForRetry ("does-not-exist").isSuccess ());
  }

  @Test
  public void testInboundClaimForReplay () throws Exception
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();

    // Not due yet - a replay ignores the next retry date time
    aMgr.updateStatusAndRetry (sID, EInboundStatus.FORWARD_FAILED, 1, _now ().plusHours (1), "test error");

    // The status was read before somebody else changed it
    assertFalse (aMgr.claimForReplay (sID, EInboundStatus.RECOVERING).isSuccess ());
    assertEquals (EInboundStatus.FORWARD_FAILED, aMgr.getByID (sID).getStatus ());

    assertTrue (aMgr.claimForReplay (sID, EInboundStatus.FORWARD_FAILED).isSuccess ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());

    // A second replay or the retry scheduler loses
    assertFalse (_onOtherConnection ( () -> aMgr.claimForReplay (sID, EInboundStatus.FORWARD_FAILED)).isSuccess ());
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());

    // A final status can be replayed as well
    aMgr.updateStatusCompleted (sID, EInboundStatus.PERMANENTLY_FAILED);
    assertTrue (aMgr.claimForReplay (sID, EInboundStatus.PERMANENTLY_FAILED).isSuccess ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());

    assertFalse (aMgr.claimForReplay ("does-not-exist", EInboundStatus.FORWARD_FAILED).isSuccess ());
  }

  @Test
  public void testInboundArchivedCannotBeClaimedOrAnswered ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    final String sSbdhID = aTxMgr.getByID (sTxID).getSbdhInstanceID ();
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());

    // Only found including the archive
    assertNull (aTxMgr.getBySbdhInstanceID (sSbdhID));
    final IInboundTransaction aArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aArchived);
    assertEquals (EInboundStatus.FORWARDED, aArchived.getStatus ());

    // Neither a replay nor an MLS can touch an archived transaction
    assertFalse (aTxMgr.claimForReplay (sTxID, EInboundStatus.FORWARDED).isSuccess ());
    assertFalse (aTxMgr.claimMlsResponseCode (sTxID, EPeppolMLSResponseCode.ACCEPTANCE).isSuccess ());
    assertEquals (EInboundStatus.FORWARDED, aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID).getStatus ());
  }

  @Test
  public void testInboundMarkAllInFlightAsRecovering ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sReceivedID = _createInboundTx ();
    final String sForwardingID = _createInboundTx ();
    aMgr.updateStatus (sForwardingID, EInboundStatus.FORWARDING);
    final String sFailedID = _createInboundTx ();
    aMgr.updateStatusAndRetry (sFailedID, EInboundStatus.FORWARD_FAILED, 1, _now ().plusHours (1), "test error");

    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().plusHours (1)) >= 1);
    assertEquals (EInboundStatus.RECEIVED, aMgr.getByID (sReceivedID).getStatus ());
    assertEquals (EInboundStatus.RECOVERING, aMgr.getByID (sForwardingID).getStatus ());
    assertEquals (EInboundStatus.FORWARD_FAILED, aMgr.getByID (sFailedID).getStatus ());
    assertTrue (aMgr.getAllInProcessing ().containsAny (x -> x.getID ().equals (sForwardingID)));

    assertFalse (aMgr.getAllForRetry (1000).containsAny (x -> x.getID ().equals (sForwardingID)));
    assertFalse (aMgr.claimForRetry (sForwardingID).isSuccess ());

    aMgr.markAllInFlightAsRecovering (_now ().minusMinutes (1));
    assertFalse (aMgr.claimForRetry (sForwardingID).isSuccess ());

    // The instance that is still forwarding it finishes it
    aMgr.updateStatusCompleted (sForwardingID, EInboundStatus.FORWARDED);
    assertEquals (EInboundStatus.FORWARDED, aMgr.getByID (sForwardingID).getStatus ());
  }

  @Test
  public void testInboundRecoveringIsRetriedWhenDue ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    aMgr.updateStatus (sID, EInboundStatus.FORWARDING);

    assertTrue (aMgr.markAllInFlightAsRecovering (_now ().minusMinutes (1)) >= 1);
    assertEquals (EInboundStatus.RECOVERING, aMgr.getByID (sID).getStatus ());
    assertTrue (aMgr.getAllForRetry (1000).containsAny (x -> x.getID ().equals (sID)));

    assertTrue (aMgr.claimForRetry (sID).isSuccess ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sID).getStatus ());
    assertFalse (aMgr.claimForRetry (sID).isSuccess ());
  }

  @Test
  public void testInboundMarkAllReceivedAsRecovering ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sReceivedID = _createInboundTx ();
    final String sForwardingID = _createInboundTx ();
    aMgr.updateStatus (sForwardingID, EInboundStatus.FORWARDING);

    assertTrue (aMgr.markAllReceivedAsRecovering (_now ().plusHours (1)) >= 1);
    assertEquals (EInboundStatus.RECEIVE_RECOVERING, aMgr.getByID (sReceivedID).getStatus ());
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sForwardingID).getStatus ());
    assertTrue (aMgr.getAllInProcessing ().containsAny (x -> x.getID ().equals (sReceivedID)));

    // Not due before the grace period has passed
    assertFalse (aMgr.getAllForReceiveRecovery (1000).containsAny (x -> x.getID ().equals (sReceivedID)));
    assertFalse (aMgr.claimForReceiveRecovery (sReceivedID).isSuccess ());

    // Not marked again
    aMgr.markAllReceivedAsRecovering (_now ().minusMinutes (1));
    assertFalse (aMgr.claimForReceiveRecovery (sReceivedID).isSuccess ());

    // The instance that is still processing it starts the forwarding
    aMgr.updateStatus (sReceivedID, EInboundStatus.FORWARDING);
    assertEquals (EInboundStatus.FORWARDING, aMgr.getByID (sReceivedID).getStatus ());
    assertFalse (aMgr.claimForReceiveRecovery (sReceivedID).isSuccess ());
  }

  @Test
  public void testInboundReceiveRecoveringIsResumedWhenDue ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();

    assertTrue (aMgr.markAllReceivedAsRecovering (_now ().minusMinutes (1)) >= 1);
    assertEquals (EInboundStatus.RECEIVE_RECOVERING, aMgr.getByID (sID).getStatus ());
    assertTrue (aMgr.getAllForReceiveRecovery (1000).containsAny (x -> x.getID ().equals (sID)));
    // The forwarding retry does not pick it up
    assertFalse (aMgr.getAllForRetry (1000).containsAny (x -> x.getID ().equals (sID)));

    // Claimed back to "received", so it is marked again if the claiming instance stops too
    assertTrue (aMgr.claimForReceiveRecovery (sID).isSuccess ());
    assertEquals (EInboundStatus.RECEIVED, aMgr.getByID (sID).getStatus ());
    assertFalse (aMgr.claimForReceiveRecovery (sID).isSuccess ());
    assertFalse (aMgr.claimForReceiveRecovery ("does-not-exist").isSuccess ());
  }

  @Test
  public void testInboundVerificationRetryClaimIsExclusiveAcrossConnections () throws Exception
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    aMgr.updateStatusAndNextRetry (sID, EInboundStatus.VERIFICATION_DEFERRED, _now ().minusHours (1), "verifier down");

    final ICommonsList <IInboundTransaction> aBatchA = aMgr.getAllForVerificationRetry (1000);
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sID)));
    final var aBatchB = _onOtherConnection ( () -> aMgr.getAllForVerificationRetry (1000));
    assertTrue (aBatchB.containsAny (x -> x.getID ().equals (sID)));

    final OffsetDateTime aLeaseEndDT = _now ().plusMinutes (5);
    assertTrue (aMgr.claimForVerificationRetry (sID, aLeaseEndDT).isSuccess ());
    final IInboundTransaction aClaimed = aMgr.getByID (sID);
    assertEquals (EInboundStatus.VERIFICATION_DEFERRED, aClaimed.getStatus ());
    assertTrue (aClaimed.getNextRetryDT ().isAfter (_now ()));
    assertFalse (aMgr.getAllForVerificationRetry (1000).containsAny (x -> x.getID ().equals (sID)));

    assertFalse (_onOtherConnection ( () -> aMgr.claimForVerificationRetry (sID, aLeaseEndDT)).isSuccess ());

    // Lease ended (claiming instance died)
    aMgr.updateStatusAndNextRetry (sID, EInboundStatus.VERIFICATION_DEFERRED, _now ().minusMinutes (1), "lease ended");
    assertTrue (_onOtherConnection ( () -> aMgr.claimForVerificationRetry (sID, aLeaseEndDT)).isSuccess ());

    final String sOtherID = _createInboundTx ();
    assertFalse (aMgr.claimForVerificationRetry (sOtherID, aLeaseEndDT).isSuccess ());
  }

  @Test
  public void testInboundGetAllForArchival ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);

    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForArchival (100, false, _now ());
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForArchivalNotForwarded ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EInboundStatus.NOT_FORWARDED);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);

    // A deliberately not forwarded transaction is final and must be archived as well
    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForArchival (100, false, _now ());
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForArchivalExcludedFromReporting ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);
    aMgr.updateReportingStatus (sID, EReportingStatus.EXCLUDED);

    // Transactions excluded from Peppol Reporting must be archived as well
    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForArchival (100, false, _now ());
    assertNotNull (aList);
    assertTrue (aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForArchivalExcludesPendingMls ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);

    // Forwarded, but no MLS yet
    assertFalse (aMgr.getAllForArchival (100, true, _now ()).containsAny (x -> x.getID ().equals (sID)));

    // Once the MLS was determined, it may be archived
    aMgr.updateMlsFields (sID, EPeppolMLSResponseCode.ACKNOWLEDGING, null);
    assertTrue (aMgr.getAllForArchival (100, true, _now ()).containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForArchivalPendingMlsWithoutWatchdog ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);
    aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);

    assertTrue (aMgr.getAllForArchival (100, false, _now ()).containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForArchivalWithoutMlsExpected ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    // Documents that never get a positive MLS must not wait for one
    final String sFailureOnlyID = _createInboundTx ("busdox-docid-qns::urn:test:invoice",
                                                    "cenbii-procid-ubl::urn:test:process",
                                                    EPeppolMLSType.FAILURE_ONLY);
    final String sMlsID = _createInboundTx (EPredefinedDocumentTypeIdentifier.PEPPOL_MLS_1_0.getURIEncoded (),
                                            EPredefinedProcessIdentifier.urn_peppol_edec_mls.getURIEncoded ());
    final String sMlrID = _createInboundTx (EPredefinedDocumentTypeIdentifier.APPLICATIONRESPONSE_FDC_PEPPOL_EU_POACC_TRNS_MLR_3.getURIEncoded (),
                                            EPredefinedProcessIdentifier.BIS3_MLR.getURIEncoded ());
    final String sRejectedForwardedID = _createInboundTx ();
    aMgr.updateVerificationResult (sRejectedForwardedID, EVerificationResult.REJECTED, null);
    for (final String sID : new String [] { sFailureOnlyID, sMlsID, sMlrID, sRejectedForwardedID })
    {
      aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);
      aMgr.updateReportingStatus (sID, EReportingStatus.REPORTED);
    }

    // Not forwarded at all - a failed transaction does not wait for its MLS either; the cutoff in the
    // future makes it eligible without closing it
    final String sRejectedID = _createInboundTx ();
    aMgr.updateStatusCompleted (sRejectedID, EInboundStatus.REJECTED);
    aMgr.updateReportingStatus (sRejectedID, EReportingStatus.REPORTED);

    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForArchival (100, true, _now ().plusMinutes (1));
    for (final String sID : new String [] { sFailureOnlyID, sMlsID, sMlrID, sRejectedForwardedID, sRejectedID })
      assertTrue (sID, aList.containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundFailedFinalStateSetsCompletedDT ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    // A retryable failure is not completed
    final String sFailedID = _createInboundTx ();
    aMgr.updateStatusAndRetry (sFailedID, EInboundStatus.FORWARD_FAILED, 1, _now (), "error");
    assertNull (aMgr.getByID (sFailedID).getCompletedDT ());

    // All three update methods complete a failed final state
    final String sID1 = _createInboundTx ();
    assertTrue (aMgr.updateStatusAndRetry (sID1, EInboundStatus.PERMANENTLY_FAILED, 3, null, "error").isSuccess ());
    assertEquals (EInboundStatus.PERMANENTLY_FAILED, aMgr.getByID (sID1).getStatus ());
    assertEquals (3, aMgr.getByID (sID1).getAttemptCount ());
    assertNotNull (aMgr.getByID (sID1).getCompletedDT ());

    final String sID2 = _createInboundTx ();
    assertTrue (aMgr.updateStatusAndNextRetry (sID2, EInboundStatus.REJECTED, null, "rejected").isSuccess ());
    assertEquals (EInboundStatus.REJECTED, aMgr.getByID (sID2).getStatus ());
    assertEquals ("rejected", aMgr.getByID (sID2).getErrorDetails ());
    assertNotNull (aMgr.getByID (sID2).getCompletedDT ());

    final String sID3 = _createInboundTx ();
    assertTrue (aMgr.updateStatus (sID3, EInboundStatus.PERMANENTLY_FAILED).isSuccess ());
    assertNotNull (aMgr.getByID (sID3).getCompletedDT ());
  }

  @Test
  public void testInboundClose ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    assertFalse (aMgr.close ("does-not-exist", null).isSuccess ());

    // Only failed transactions can be closed
    final String sForwardedID = _createInboundTx ();
    aMgr.updateStatusCompleted (sForwardedID, EInboundStatus.FORWARDED);
    assertFalse (aMgr.close (sForwardedID, null).isSuccess ());

    final String sID = _createInboundTx ();
    aMgr.updateStatusAndNextRetry (sID, EInboundStatus.REJECTED, null, "rejected");
    assertTrue (aMgr.close (sID, "Accepted as is").isSuccess ());
    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertNotNull (aTx.getClosedDT ());
    assertEquals ("Accepted as is", aTx.getClosedNote ());
    assertEquals (EInboundStatus.REJECTED, aTx.getStatus ());

    assertFalse (aMgr.close (sID, "other").isSuccess ());
  }

  @Test
  public void testInboundGetAllForArchivalFailed ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusAndRetry (sID, EInboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    assertEquals (EReportingStatus.PENDING, aMgr.getByID (sID).getReportingStatus ());

    final OffsetDateTime aPastCutoff = _now ().minusDays (30);
    for (final boolean bExcludeMlsPending : new boolean [] { false, true })
    {
      assertFalse (aMgr.getAllForArchival (1000, bExcludeMlsPending, aPastCutoff)
                       .containsAny (x -> x.getID ().equals (sID)));
      assertTrue (aMgr.getAllForArchival (1000, bExcludeMlsPending, _now ().plusMinutes (1))
                      .containsAny (x -> x.getID ().equals (sID)));
    }

    aMgr.close (sID, null);
    for (final boolean bExcludeMlsPending : new boolean [] { false, true })
      assertTrue (aMgr.getAllForArchival (1000, bExcludeMlsPending, aPastCutoff)
                      .containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundClaimForReplayRevertsClose ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    aMgr.updateStatusAndRetry (sID, EInboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    assertTrue (aMgr.close (sID, "Handled").isSuccess ());

    // A replay reopens the case
    assertTrue (aMgr.claimForReplay (sID, EInboundStatus.PERMANENTLY_FAILED).isSuccess ());
    final IInboundTransaction aTx = aMgr.getByID (sID);
    assertEquals (EInboundStatus.FORWARDING, aTx.getStatus ());
    assertNull (aTx.getClosedDT ());
    assertNull (aTx.getClosedNote ());

    // Being forwarded - not archived and cannot be closed
    assertFalse (aMgr.getAllForArchival (1000, false, _now ().plusMinutes (1))
                     .containsAny (x -> x.getID ().equals (sID)));
    assertFalse (aMgr.close (sID, null).isSuccess ());

    // The replay failed again: an open case, that can be closed again
    aMgr.updateStatusAndRetry (sID, EInboundStatus.PERMANENTLY_FAILED, 4, null, "error");
    assertNull (aMgr.getByID (sID).getClosedDT ());
    assertTrue (aMgr.close (sID, null).isSuccess ());
  }

  @Test
  public void testInboundGetAllForMlsApiTimeout ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sID = _createInboundTx ();
    assertNotNull (sID);

    // Not forwarded yet
    assertFalse (aMgr.getAllForMlsApiTimeout (100, _now ().plusHours (1)).containsAny (x -> x.getID ().equals (sID)));

    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);

    // Forwarded, no MLS response code yet - waiting for the Receiver Backend
    assertTrue (aMgr.getAllForMlsApiTimeout (100, _now ().plusHours (1)).containsAny (x -> x.getID ().equals (sID)));

    // The timeout has not expired yet
    assertFalse (aMgr.getAllForMlsApiTimeout (100, _now ().minusHours (1)).containsAny (x -> x.getID ().equals (sID)));

    // Once an MLS was determined, the watchdog must not touch it again
    aMgr.updateMlsFields (sID, EPeppolMLSResponseCode.ACCEPTANCE, null);
    assertFalse (aMgr.getAllForMlsApiTimeout (100, _now ().plusHours (1)).containsAny (x -> x.getID ().equals (sID)));
  }

  @Test
  public void testInboundGetAllForMlsApiTimeoutExcludesMlsAndRejected ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    // An inbound MLS is never answered with an MLS
    final String sMlsID = _createInboundTx (EPredefinedDocumentTypeIdentifier.PEPPOL_MLS_1_0.getURIEncoded (),
                                            EPredefinedProcessIdentifier.urn_peppol_edec_mls.getURIEncoded ());
    assertNotNull (sMlsID);
    aMgr.updateStatusCompleted (sMlsID, EInboundStatus.FORWARDED);

    // ... and neither is an inbound MLR
    final String sMlrID = _createInboundTx (EPredefinedDocumentTypeIdentifier.APPLICATIONRESPONSE_FDC_PEPPOL_EU_POACC_TRNS_MLR_3.getURIEncoded (),
                                            EPredefinedProcessIdentifier.BIS3_MLR.getURIEncoded ());
    assertNotNull (sMlrID);
    aMgr.updateStatusCompleted (sMlrID, EInboundStatus.FORWARDED);

    // A rejected but forwarded document already got the negative MLS of its rejection
    final String sRejectedID = _createInboundTx ();
    assertNotNull (sRejectedID);
    aMgr.updateVerificationResult (sRejectedID, EVerificationResult.REJECTED, null);
    aMgr.updateStatusCompleted (sRejectedID, EInboundStatus.FORWARDED);

    final ICommonsList <IInboundTransaction> aList = aMgr.getAllForMlsApiTimeout (100, _now ().plusHours (1));
    assertNotNull (aList);
    assertFalse (aList.containsAny (x -> x.getID ().equals (sMlsID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sMlrID)));
    assertFalse (aList.containsAny (x -> x.getID ().equals (sRejectedID)));
  }

  @Test
  public void testInboundGetAllForMlsApiTimeoutExcludesFailureOnly ()
  {
    final IInboundTransactionManager aMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    // A FAILURE_ONLY transaction never gets a positive MLS, so the watchdog must not record a
    // fallback response code for it - that would block the rejection the backend may still report
    final String sID = _createInboundTx ("busdox-docid-qns::urn:test:invoice",
                                         "cenbii-procid-ubl::urn:test:process",
                                         EPeppolMLSType.FAILURE_ONLY);
    assertNotNull (sID);
    aMgr.updateStatusCompleted (sID, EInboundStatus.FORWARDED);

    assertFalse (aMgr.getAllForMlsApiTimeout (100, _now ().plusHours (1)).containsAny (x -> x.getID ().equals (sID)));
  }

  // --- OutboundSendingAttemptManager ---

  @Test
  public void testSendingAttemptCreateSuccess ()
  {
    final IOutboundSendingAttemptManager aMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final String sTxID = _createOutboundTx ();
    assertNotNull (sTxID);

    final String sAttemptID = aMgr.create (sTxID,
                                           "as4-msg-" + UUID.randomUUID ().toString (),
                                           _now (),
                                           "receipt-msg-001",
                                           Integer.valueOf (200),
                                           EAttemptStatus.SUCCESS,
                                           null,
                                           null);
    assertNotNull (sAttemptID);

    final ICommonsList <IOutboundSendingAttempt> aAttempts = aMgr.getByTransactionID (sTxID);
    assertEquals (1, aAttempts.size ());

    final IOutboundSendingAttempt aAttempt = aAttempts.getFirstOrNull ();
    assertNotNull (aAttempt);
    assertEquals (sAttemptID, aAttempt.getID ());
    assertEquals (sTxID, aAttempt.getOutboundTransactionID ());
    assertEquals (EAttemptStatus.SUCCESS, aAttempt.getAttemptStatus ());
    assertNotNull (aAttempt.getAttemptDT ());
    assertNull (aAttempt.getErrorDetails ());
  }

  @Test
  public void testSendingAttemptCreateFailure ()
  {
    final IOutboundSendingAttemptManager aMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final String sTxID = _createOutboundTx ();
    assertNotNull (sTxID);

    final String sAttemptID = aMgr.create (sTxID,
                                           "as4-msg-" + UUID.randomUUID ().toString (),
                                           _now (),
                                           null,
                                           null,
                                           EAttemptStatus.FAILED,
                                           "Connection refused",
                                           null);
    assertNotNull (sAttemptID);

    final IOutboundSendingAttempt aAttempt = aMgr.getByTransactionID (sTxID).getFirstOrNull ();
    assertNotNull (aAttempt);
    assertEquals (EAttemptStatus.FAILED, aAttempt.getAttemptStatus ());
    assertEquals ("Connection refused", aAttempt.getErrorDetails ());
  }

  @Test
  public void testSendingAttemptMultiple ()
  {
    final IOutboundSendingAttemptManager aMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final String sTxID = _createOutboundTx ();
    assertNotNull (sTxID);

    final OffsetDateTime aNow = _now ();
    aMgr.create (sTxID, _uniqueID (), aNow, null, null, EAttemptStatus.FAILED, "Timeout", null);
    aMgr.create (sTxID,
                 _uniqueID (),
                 aNow.plusMinutes (5),
                 null,
                 Integer.valueOf (503),
                 EAttemptStatus.FAILED,
                 "Service unavailable",
                 null);
    aMgr.create (sTxID,
                 _uniqueID (),
                 aNow.plusMinutes (10),
                 "receipt-002",
                 Integer.valueOf (200),
                 EAttemptStatus.SUCCESS,
                 null,
                 null);

    final ICommonsList <IOutboundSendingAttempt> aAttempts = aMgr.getByTransactionID (sTxID);
    assertEquals (3, aAttempts.size ());
    assertEquals (EAttemptStatus.FAILED, aAttempts.get (0).getAttemptStatus ());
    assertEquals (EAttemptStatus.FAILED, aAttempts.get (1).getAttemptStatus ());
    assertEquals (EAttemptStatus.SUCCESS, aAttempts.get (2).getAttemptStatus ());
  }

  @Test
  public void testSendingAttemptGetByTransactionIDEmpty ()
  {
    final ICommonsList <IOutboundSendingAttempt> aAttempts = APJdbcMetaManager.getOutboundSendingAttemptMgr ()
                                                                              .getByTransactionID ("non-existent-tx");
    assertNotNull (aAttempts);
    assertTrue (aAttempts.isEmpty ());
  }

  // --- InboundForwardingAttemptManager ---

  @Test
  public void testForwardingAttemptCreateSuccess ()
  {
    final IInboundForwardingAttemptManager aMgr = APJdbcMetaManager.getInboundForwardingAttemptMgr ();
    final String sTxID = _createInboundTx ();
    assertNotNull (sTxID);

    final String sAttemptID = aMgr.createSuccess (sTxID);
    assertNotNull (sAttemptID);

    final ICommonsList <IInboundForwardingAttempt> aAttempts = aMgr.getByTransactionID (sTxID);
    assertEquals (1, aAttempts.size ());

    final IInboundForwardingAttempt aAttempt = aAttempts.getFirstOrNull ();
    assertNotNull (aAttempt);
    assertEquals (sAttemptID, aAttempt.getID ());
    assertEquals (sTxID, aAttempt.getInboundTransactionID ());
    assertEquals (EAttemptStatus.SUCCESS, aAttempt.getAttemptStatus ());
    assertNotNull (aAttempt.getAttemptDT ());
    assertNull (aAttempt.getErrorCode ());
    assertNull (aAttempt.getErrorDetails ());
  }

  @Test
  public void testForwardingAttemptCreateFailure ()
  {
    final IInboundForwardingAttemptManager aMgr = APJdbcMetaManager.getInboundForwardingAttemptMgr ();
    final String sTxID = _createInboundTx ();
    assertNotNull (sTxID);

    final String sAttemptID = aMgr.createFailure (sTxID, "HTTP_500", "Internal server error");
    assertNotNull (sAttemptID);

    final IInboundForwardingAttempt aAttempt = aMgr.getByTransactionID (sTxID).getFirstOrNull ();
    assertNotNull (aAttempt);
    assertEquals (EAttemptStatus.FAILED, aAttempt.getAttemptStatus ());
    assertEquals ("HTTP_500", aAttempt.getErrorCode ());
    assertEquals ("Internal server error", aAttempt.getErrorDetails ());
  }

  @Test
  public void testForwardingAttemptMultiple ()
  {
    final IInboundForwardingAttemptManager aMgr = APJdbcMetaManager.getInboundForwardingAttemptMgr ();
    final String sTxID = _createInboundTx ();
    assertNotNull (sTxID);

    aMgr.createFailure (sTxID, "HTTP_503", "Service unavailable");
    aMgr.createFailure (sTxID, "HTTP_502", "Bad gateway");
    aMgr.createSuccess (sTxID);

    final ICommonsList <IInboundForwardingAttempt> aAttempts = aMgr.getByTransactionID (sTxID);
    assertEquals (3, aAttempts.size ());
    assertEquals (EAttemptStatus.FAILED, aAttempts.get (0).getAttemptStatus ());
    assertEquals (EAttemptStatus.FAILED, aAttempts.get (1).getAttemptStatus ());
    assertEquals (EAttemptStatus.SUCCESS, aAttempts.get (2).getAttemptStatus ());
  }

  @Test
  public void testForwardingAttemptGetByTransactionIDEmpty ()
  {
    final ICommonsList <IInboundForwardingAttempt> aAttempts = APJdbcMetaManager.getInboundForwardingAttemptMgr ()
                                                                                .getByTransactionID ("non-existent-tx");
    assertNotNull (aAttempts);
    assertTrue (aAttempts.isEmpty ());
  }

  // --- ArchivalManager ---

  @Test
  public void testArchiveOutboundTransaction ()
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundSendingAttemptManager aAttemptMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createOutboundTx ();
    assertNotNull (sTxID);

    aAttemptMgr.create (sTxID,
                        _uniqueID (),
                        _now (),
                        "receipt-archive",
                        Integer.valueOf (200),
                        EAttemptStatus.SUCCESS,
                        null,
                        null);
    aTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);

    assertNotNull (aTxMgr.getByIDIncludingArchive (sTxID));

    assertTrue (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());

    assertNull (aTxMgr.getByID (sTxID));
    assertTrue (aAttemptMgr.getByTransactionID (sTxID).isEmpty ());

    // Still found in the archive
    final IOutboundTransaction aArchivedTx = aTxMgr.getByIDIncludingArchive (sTxID);
    assertNotNull (aArchivedTx);
    assertEquals (sTxID, aArchivedTx.getID ());
    assertEquals (EOutboundStatus.SENT, aArchivedTx.getStatus ());
  }

  @Test
  public void testArchiveOutboundTransactionIsExclusiveAcrossConnections () throws Exception
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createOutboundTx ();
    final String sSbdhID = aTxMgr.getByID (sTxID).getSbdhInstanceID ();
    aTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);

    final ICommonsList <IOutboundTransaction> aBatchA = aTxMgr.getAllForArchival (1000, _now (), _noMlsHold ());
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sTxID)));
    final ICommonsList <IOutboundTransaction> aBatchB = _onOtherConnection ( () -> aTxMgr.getAllForArchival (1000, _now (), _noMlsHold ()));
    assertTrue (aBatchB.containsAny (x -> x.getID ().equals (sTxID)));

    // Overlap: skipped instead of failing on the archive primary key
    assertFalse (_onOtherConnectionWhileRowLocked ("outbound_transaction",
                                                   sTxID,
                                                   () -> aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ())).isSuccess ());
    assertNotNull (aTxMgr.getByID (sTxID));

    assertTrue (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());
    assertNull (aTxMgr.getByID (sTxID));

    // Already archived: no second "successful" archival
    assertFalse (_onOtherConnection ( () -> aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ())).isSuccess ());

    final IOutboundTransaction aArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aArchived);
    assertEquals (sTxID, aArchived.getID ());
  }

  @Test
  public void testArchiveInboundTransactionIsExclusiveAcrossConnections () throws Exception
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    final String sSbdhID = aTxMgr.getByID (sTxID).getSbdhInstanceID ();
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);

    // No MLS response code, so only a candidate with bExcludeMlsPending=false
    final ICommonsList <IInboundTransaction> aBatchA = aTxMgr.getAllForArchival (1000, false, _now ());
    assertTrue (aBatchA.containsAny (x -> x.getID ().equals (sTxID)));
    final var aBatchB = _onOtherConnection ( () -> aTxMgr.getAllForArchival (1000, false, _now ()));
    assertTrue (aBatchB.containsAny (x -> x.getID ().equals (sTxID)));

    assertFalse (_onOtherConnectionWhileRowLocked ("inbound_transaction",
                                                   sTxID,
                                                   () -> aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ())).isSuccess ());
    assertNotNull (aTxMgr.getByID (sTxID));

    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());
    assertNull (aTxMgr.getByID (sTxID));
    assertFalse (_onOtherConnection ( () -> aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ())).isSuccess ());

    final IInboundTransaction aArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aArchived);
    assertEquals (sTxID, aArchived.getID ());
  }

  @Test
  public void testArchiveOutboundTransactionNoLongerEligible ()
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createOutboundTx ();
    aTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);
    assertFalse (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());

    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aTxMgr.getAllForArchival (1000, _now (), _noMlsHold ()).containsAny (x -> x.getID ().equals (sTxID)));

    // Changed after it was selected
    aTxMgr.updateStatus (sTxID, EOutboundStatus.SENDING);
    assertFalse (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());
    assertNotNull (aTxMgr.getByID (sTxID));
  }

  @Test
  public void testArchiveInboundTransactionNoLongerEligible ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    assertFalse (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());

    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aTxMgr.getAllForArchival (1000, false, _now ()).containsAny (x -> x.getID ().equals (sTxID)));

    // Changed after it was selected, e.g. by a replay
    aTxMgr.updateStatus (sTxID, EInboundStatus.FORWARDING);
    assertFalse (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());
    assertNotNull (aTxMgr.getByID (sTxID));
  }

  @Test
  public void testArchiveInboundTransactionMlsPendingAgain ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aTxMgr.claimMlsResponseCode (sTxID, EPeppolMLSResponseCode.ACKNOWLEDGING).isSuccess ());
    assertTrue (aTxMgr.getAllForArchival (1000, true, _now ()).containsAny (x -> x.getID ().equals (sTxID)));

    // Sending the MLS failed after the selection, so it waits for its MLS again
    assertTrue (aTxMgr.releaseMlsResponseCodeClaim (sTxID).isSuccess ());
    assertFalse (aArchivalMgr.archiveInboundTransaction (sTxID, true, _now ()).isSuccess ());
    assertNotNull (aTxMgr.getByID (sTxID));

    // Without the MLS exclusion it is eligible
    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());
    assertNull (aTxMgr.getByID (sTxID));
  }

  @Test
  public void testArchiveInboundTransaction ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IInboundForwardingAttemptManager aAttemptMgr = APJdbcMetaManager.getInboundForwardingAttemptMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    assertNotNull (sTxID);

    aAttemptMgr.createSuccess (sTxID);
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);

    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());

    assertNull (aTxMgr.getByID (sTxID));
    assertTrue (aAttemptMgr.getByTransactionID (sTxID).isEmpty ());
  }

  @Test
  public void testArchiveClosedFailedTransactions ()
  {
    final IOutboundTransactionManager aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IInboundTransactionManager aInboundMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final OffsetDateTime aPastCutoff = _now ().minusDays (30);

    final String sOutboundID = _createOutboundTx ();
    aOutboundMgr.updateStatusAndRetry (sOutboundID, EOutboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    // Neither closed nor old enough
    assertFalse (aArchivalMgr.archiveOutboundTransaction (sOutboundID, aPastCutoff, _noMlsHold ()).isSuccess ());
    aOutboundMgr.close (sOutboundID, "Outbound note");
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sOutboundID, aPastCutoff, _noMlsHold ()).isSuccess ());
    assertNull (aOutboundMgr.getByID (sOutboundID));
    // The closing is mirrored into the archive table
    final IOutboundTransaction aArchivedOutbound = aOutboundMgr.getByIDIncludingArchive (sOutboundID);
    assertNotNull (aArchivedOutbound);
    assertNotNull (aArchivedOutbound.getClosedDT ());
    assertEquals ("Outbound note", aArchivedOutbound.getClosedNote ());
    assertNotNull (aArchivedOutbound.getCompletedDT ());

    final String sInboundID = _createInboundTx ();
    final String sSbdhInstanceID = aInboundMgr.getByID (sInboundID).getSbdhInstanceID ();
    aInboundMgr.updateStatusAndNextRetry (sInboundID, EInboundStatus.REJECTED, null, "rejected");
    assertFalse (aArchivalMgr.archiveInboundTransaction (sInboundID, true, aPastCutoff).isSuccess ());
    aInboundMgr.close (sInboundID, "Inbound note");
    assertTrue (aArchivalMgr.archiveInboundTransaction (sInboundID, true, aPastCutoff).isSuccess ());
    assertNull (aInboundMgr.getByID (sInboundID));
    final IInboundTransaction aArchivedInbound = aInboundMgr.getBySbdhInstanceIDIncludingArchive (sSbdhInstanceID);
    assertNotNull (aArchivedInbound);
    assertEquals (sInboundID, aArchivedInbound.getID ());
    assertNotNull (aArchivedInbound.getClosedDT ());
    assertEquals ("Inbound note", aArchivedInbound.getClosedNote ());

    // An archived transaction cannot be closed
    assertFalse (aOutboundMgr.close (sOutboundID, null).isSuccess ());
    assertFalse (aInboundMgr.close (sInboundID, null).isSuccess ());
  }

  @Test
  public void testArchiveUnclosedFailedTransactionsAfterCutoff ()
  {
    final IOutboundTransactionManager aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IInboundTransactionManager aInboundMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final OffsetDateTime aFutureCutoff = _now ().plusMinutes (1);

    final String sOutboundID = _createOutboundTx ();
    aOutboundMgr.updateStatus (sOutboundID, EOutboundStatus.REJECTED);
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sOutboundID, aFutureCutoff, _noMlsHold ()).isSuccess ());
    assertNull (aOutboundMgr.getByIDIncludingArchive (sOutboundID).getClosedDT ());

    final String sInboundID = _createInboundTx ();
    aInboundMgr.updateStatusAndRetry (sInboundID, EInboundStatus.PERMANENTLY_FAILED, 3, null, "error");
    assertTrue (aArchivalMgr.archiveInboundTransaction (sInboundID, false, aFutureCutoff).isSuccess ());
    assertNull (aInboundMgr.getByID (sInboundID));
  }

  @Test
  public void testArchiveInboundTransactionKeepsVerificationResult ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sTxID = _createInboundTx ();
    assertNotNull (sTxID);
    final String sSbdhInstanceID = aTxMgr.getByID (sTxID).getSbdhInstanceID ();

    final String sDetails = "[{\"level\":\"error\",\"type\":\"business_rule\",\"code\":\"PEPPOL-EN16931-R001\",\"description\":\"Missing ID\"}]";
    assertTrue (aTxMgr.updateVerificationResult (sTxID, EVerificationResult.REJECTED, sDetails).isSuccess ());
    final String sOutboundTxID = _uniqueID ();
    assertTrue (aTxMgr.updateMlsCorrelatedOutboundTransactionID (sTxID, sOutboundTxID).isSuccess ());
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);

    // Archival copies rows with "INSERT INTO ..._archive SELECT * FROM ...", so a column order
    // mismatch between the two tables would surface here
    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());
    assertNull (aTxMgr.getByID (sTxID));

    final IInboundTransaction aArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhInstanceID);
    assertNotNull (aArchived);
    assertEquals (EVerificationResult.REJECTED, aArchived.getVerificationResult ());
    assertEquals (sDetails, aArchived.getVerificationDetails ());
    assertEquals (sOutboundTxID, aArchived.getMlsCorrelatedOutboundTransactionID ());
  }

  @Test
  public void testOutboundGetBySbdhInstanceIDIncludingArchive ()
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sSbdhID = _uniqueID ();
    final String sTxID = aTxMgr.create (ETransactionType.BUSINESS_DOCUMENT,
                                        "iso6523-actorid-upis::9915:sender",
                                        "iso6523-actorid-upis::9915:receiver",
                                        "busdox-docid-qns::urn:test:invoice",
                                        "cenbii-procid-ubl::urn:test:process",
                                        sSbdhID,
                                        ESourceType.PAYLOAD_ONLY,
                                        "/tmp/test-archive-lookup.sbd",
                                        128L,
                                        "hashArchiveLookup",
                                        "AT",
                                        _now (),
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        "archive-custom-1",
                                        "archive-custom-2",
                                        "archive-custom-3",
                                        null,
                                        null);
    assertNotNull (sTxID);

    // Active table only: both methods find the transaction
    assertNotNull (aTxMgr.getBySbdhInstanceID (sSbdhID));
    final IOutboundTransaction aTxActive = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aTxActive);
    assertEquals (sTxID, aTxActive.getID ());

    // Archive the transaction
    aTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());

    // Active-only lookup returns null; including-archive returns the archived row
    assertNull (aTxMgr.getBySbdhInstanceID (sSbdhID));
    final IOutboundTransaction aTxArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aTxArchived);
    assertEquals (sTxID, aTxArchived.getID ());
    assertEquals (sSbdhID, aTxArchived.getSbdhInstanceID ());
    // Custom fields must be mirrored into the archive table (issue #64)
    assertEquals ("archive-custom-1", aTxArchived.getCustom1 ());
    assertEquals ("archive-custom-2", aTxArchived.getCustom2 ());
    assertEquals ("archive-custom-3", aTxArchived.getCustom3 ());
  }

  @Test
  public void testOutboundMlsTypeAndRequestedAS4MessageID ()
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundSendingAttemptManager aAttemptMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sRequestedAS4MessageID = UUID.randomUUID ().toString () + "@backend.example.org";
    assertFalse (aTxMgr.containsRequestedAS4MessageIDIncludingArchive (sRequestedAS4MessageID));
    assertFalse (aAttemptMgr.containsAS4MessageIDIncludingArchive (sRequestedAS4MessageID));

    final String sTxID = aTxMgr.newTransactionBuilder ()
                               .transactionType (ETransactionType.BUSINESS_DOCUMENT)
                               .senderID ("iso6523-actorid-upis::9915:sender")
                               .receiverID ("iso6523-actorid-upis::9915:receiver")
                               .docTypeID ("busdox-docid-qns::urn:test:invoice")
                               .processID ("cenbii-procid-ubl::urn:test:process")
                               .sbdhInstanceID (_uniqueID ())
                               .sourceType (ESourceType.PAYLOAD_ONLY)
                               .documentPath ("/tmp/test-overrides.sbd")
                               .documentSize (256L)
                               .documentHash ("hashOverrides")
                               .c1CountryCode ("DE")
                               .creationDT (_now ())
                               .mlsType (EPeppolMLSType.FAILURE_ONLY)
                               .requestedAS4MessageID (sRequestedAS4MessageID)
                               .create ();
    assertNotNull (sTxID);

    IOutboundTransaction aTx = aTxMgr.getByID (sTxID);
    assertNotNull (aTx);
    assertEquals (EPeppolMLSType.FAILURE_ONLY, aTx.getMlsType ());
    assertEquals (sRequestedAS4MessageID, aTx.getRequestedAS4MessageID ());
    assertTrue (aTxMgr.containsRequestedAS4MessageIDIncludingArchive (sRequestedAS4MessageID));
    assertFalse (aAttemptMgr.containsAS4MessageIDIncludingArchive (sRequestedAS4MessageID));

    // The requested AS4 message ID is used for sending
    assertNotNull (aAttemptMgr.createSuccess (sTxID, sRequestedAS4MessageID, _now (), "receipt-overrides", null));
    assertTrue (aAttemptMgr.containsAS4MessageIDIncludingArchive (sRequestedAS4MessageID));
    // The receipt message ID must be persisted on the successful attempt
    final ICommonsList <IOutboundSendingAttempt> aAttempts = aAttemptMgr.getByTransactionID (sTxID);
    assertEquals (1, aAttempts.size ());
    assertEquals (EAttemptStatus.SUCCESS, aAttempts.getFirstOrNull ().getAttemptStatus ());
    assertEquals ("receipt-overrides", aAttempts.getFirstOrNull ().getReceiptMessageID ());

    // Archive the transaction - both values and both lookups must survive
    aTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aArchivalMgr.archiveOutboundTransaction (sTxID, _now (), _noMlsHold ()).isSuccess ());
    assertNull (aTxMgr.getByID (sTxID));

    aTx = aTxMgr.getByIDIncludingArchive (sTxID);
    assertNotNull (aTx);
    assertEquals (EPeppolMLSType.FAILURE_ONLY, aTx.getMlsType ());
    assertEquals (sRequestedAS4MessageID, aTx.getRequestedAS4MessageID ());
    assertTrue (aTxMgr.containsRequestedAS4MessageIDIncludingArchive (sRequestedAS4MessageID));
    assertTrue (aAttemptMgr.containsAS4MessageIDIncludingArchive (sRequestedAS4MessageID));
  }

  @Test
  public void testOutboundWithoutOverrides ()
  {
    final IOutboundTransaction aTx = APJdbcMetaManager.getOutboundTransactionMgr ().getByID (_createOutboundTx ());
    assertNotNull (aTx);
    // NULL means the configured MLS type and a random AS4 message ID
    assertNull (aTx.getMlsType ());
    assertNull (aTx.getRequestedAS4MessageID ());
  }

  @Test
  public void testInboundBuilder ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final String sAS4MessageID = UUID.randomUUID ().toString () + "@sender.example.org";
    final String sTxID = aTxMgr.newTransactionBuilder ()
                               .incomingID (_uniqueID ())
                               .c2SeatID ("PDE000001")
                               .c3SeatID ("PAT000001")
                               .signingCertCN ("CN=PDE000001")
                               .senderID ("iso6523-actorid-upis::9915:sender")
                               .receiverID ("iso6523-actorid-upis::9915:receiver")
                               .docTypeID ("busdox-docid-qns::urn:test:invoice")
                               .processID ("cenbii-procid-ubl::urn:test:process")
                               .documentPath ("/tmp/test-inbound-builder.sbd")
                               .documentSize (64L)
                               .documentHash ("hashInboundBuilder")
                               .as4MessageID (sAS4MessageID)
                               .as4Timestamp (_now ())
                               .sbdhInstanceID (_uniqueID ())
                               .c1CountryCode ("DE")
                               .mlsType (EPeppolMLSType.ALWAYS_SEND)
                               .create ();
    assertNotNull (sTxID);

    final IInboundTransaction aTx = aTxMgr.getByID (sTxID);
    assertNotNull (aTx);
    assertEquals (sAS4MessageID, aTx.getAS4MessageID ());
    assertEquals (EPeppolMLSType.ALWAYS_SEND, aTx.getMlsType ());
    assertFalse (aTx.isDuplicateAS4 ());
    assertFalse (aTx.isDuplicateSBDH ());
    assertNull (aTx.getMlsTo ());
  }

  @Test (expected = NullPointerException.class)
  public void testOutboundBuilderMissingMandatory ()
  {
    // No transaction type set
    APJdbcMetaManager.getOutboundTransactionMgr ()
                     .newTransactionBuilder ()
                     .senderID ("iso6523-actorid-upis::9915:sender")
                     .create ();
  }

  @Test
  public void testOutboundGetBySbdhInstanceIDIncludingArchiveNotFound ()
  {
    assertNull (APJdbcMetaManager.getOutboundTransactionMgr ()
                                 .getBySbdhInstanceIDIncludingArchive ("non-existent-sbdh-archive"));
  }

  @Test
  public void testInboundGetBySbdhInstanceIDIncludingArchive ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IInboundForwardingAttemptManager aAttemptMgr = APJdbcMetaManager.getInboundForwardingAttemptMgr ();
    final IArchivalManager aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();

    final String sSbdhID = _uniqueID ();
    final String sTxID = aTxMgr.create (_uniqueID (),
                                        "POP000001",
                                        "POP000002",
                                        "CN=TestCert",
                                        "iso6523-actorid-upis::9915:sender",
                                        "iso6523-actorid-upis::9915:receiver",
                                        "busdox-docid-qns::urn:test:invoice",
                                        "cenbii-procid-ubl::urn:test:process",
                                        "/tmp/test-archive-lookup-in.sbd",
                                        256L,
                                        "hashInArchiveLookup",
                                        _uniqueID (),
                                        _now (),
                                        sSbdhID,
                                        "DE",
                                        false,
                                        false,
                                        null,
                                        EPeppolMLSType.ALWAYS_SEND);
    assertNotNull (sTxID);

    // Active table only: both methods find the transaction
    assertNotNull (aTxMgr.getBySbdhInstanceID (sSbdhID));
    final IInboundTransaction aTxActive = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aTxActive);
    assertEquals (sTxID, aTxActive.getID ());

    // Archive the transaction
    aAttemptMgr.createSuccess (sTxID);
    aTxMgr.updateStatusCompleted (sTxID, EInboundStatus.FORWARDED);
    aTxMgr.updateReportingStatus (sTxID, EReportingStatus.REPORTED);
    assertTrue (aArchivalMgr.archiveInboundTransaction (sTxID, false, _now ()).isSuccess ());

    // Active-only lookup returns null; including-archive returns the archived row
    assertNull (aTxMgr.getBySbdhInstanceID (sSbdhID));
    final IInboundTransaction aTxArchived = aTxMgr.getBySbdhInstanceIDIncludingArchive (sSbdhID);
    assertNotNull (aTxArchived);
    assertEquals (sTxID, aTxArchived.getID ());
    assertEquals (sSbdhID, aTxArchived.getSbdhInstanceID ());
  }

  @Test
  public void testInboundGetBySbdhInstanceIDIncludingArchiveNotFound ()
  {
    assertNull (APJdbcMetaManager.getInboundTransactionMgr ()
                                 .getBySbdhInstanceIDIncludingArchive ("non-existent-sbdh-archive-in"));
  }

  // --- AS4DuplicateManagerJdbc ---

  @Test
  public void testAS4DuplicateRegisterAndCheck ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    final String sMessageID = _uniqueID ();
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (sMessageID, "profile-1", "pmode-1"));
    // Second call with same ID must return BREAK
    assertEquals (EContinue.BREAK, aMgr.registerAndCheck (sMessageID, "profile-1", "pmode-1"));

    final IAS4DuplicateItem aItem = aMgr.getItemOfMessageID (sMessageID);
    assertNotNull (aItem);
    assertEquals (sMessageID, aItem.getMessageID ());
    assertEquals ("profile-1", aItem.getProfileID ());
    assertEquals ("pmode-1", aItem.getPModeID ());
    assertNotNull (aItem.getDateTime ());
  }

  @Test
  public void testAS4DuplicateNullOrEmptyMessageID ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    // Null/empty must NOT be persisted and must always return CONTINUE
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (null, "p", "m"));
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck ("", "p", "m"));
    assertNull (aMgr.getItemOfMessageID (null));
    assertNull (aMgr.getItemOfMessageID (""));
  }

  @Test
  public void testAS4DuplicateNullProfileAndPMode ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    final String sMessageID = _uniqueID ();
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (sMessageID, null, null));

    final IAS4DuplicateItem aItem = aMgr.getItemOfMessageID (sMessageID);
    assertNotNull (aItem);
    assertNull (aItem.getProfileID ());
    assertNull (aItem.getPModeID ());
  }

  @Test
  public void testAS4DuplicateEvictAllItemsBefore ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    final String sMessageID = _uniqueID ();
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (sMessageID, null, null));
    assertNotNull (aMgr.getItemOfMessageID (sMessageID));

    // Evict everything strictly older than "far future" - must include our row
    final OffsetDateTime aFarFuture = _now ().plusDays (1);
    final ICommonsList <String> aEvicted = aMgr.evictAllItemsBefore (aFarFuture);
    assertTrue (aEvicted.contains (sMessageID));
    assertNull (aMgr.getItemOfMessageID (sMessageID));
  }

  @Test
  public void testAS4DuplicateEvictKeepsRecent ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    final String sMessageID = _uniqueID ();
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (sMessageID, null, null));

    // Evict items older than 1 day ago - the row we just inserted must survive
    final OffsetDateTime aFarPast = _now ().minusDays (1);
    final ICommonsList <String> aEvicted = aMgr.evictAllItemsBefore (aFarPast);
    assertFalse (aEvicted.contains (sMessageID));
    assertNotNull (aMgr.getItemOfMessageID (sMessageID));
  }

  @Test
  public void testAS4DuplicateClearCache ()
  {
    final IAS4DuplicateManager aMgr = APJdbcMetaManager.getAS4DuplicateMgr ();

    final String sMessageID = _uniqueID ();
    assertEquals (EContinue.CONTINUE, aMgr.registerAndCheck (sMessageID, null, null));
    assertFalse (aMgr.isEmpty ());

    assertEquals (EChange.CHANGED, aMgr.clearCache ());
    assertTrue (aMgr.isEmpty ());
    // A second clear on an empty table must be UNCHANGED
    assertEquals (EChange.UNCHANGED, aMgr.clearCache ());
  }

  @Test
  public void testClaimLifecycle () throws Exception
  {
    final IClaimManager aMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimType = _uniqueID ();
    final String sClaimKey = "2026-11";
    final Duration aLease = Duration.ofHours (1);

    final ClaimResult aClaim = aMgr.tryClaim (sClaimType, sClaimKey, aLease, false);
    assertTrue (aClaim.isSuccess ());
    assertNotNull (aClaim.getClaimToken ());

    // A second instance must not get an active claim - not even when forced
    assertTrue (_onOtherConnection ( () -> aMgr.tryClaim (sClaimType, sClaimKey, aLease, false)).isInProgress ());
    assertTrue (_onOtherConnection ( () -> aMgr.tryClaim (sClaimType, sClaimKey, aLease, true)).isInProgress ());

    // Another key of the same type is independent
    assertTrue (aMgr.tryClaim (sClaimType, "2026-12", aLease, false).isSuccess ());

    assertTrue (aMgr.markDone (sClaimType, sClaimKey, aClaim.getClaimToken ()).isSuccess ());
    // Finishing twice does not work
    assertFalse (aMgr.markDone (sClaimType, sClaimKey, aClaim.getClaimToken ()).isSuccess ());

    assertTrue (aMgr.tryClaim (sClaimType, sClaimKey, aLease, false).isAlreadyDone ());

    // Forced claim of a done item
    final ClaimResult aForcedClaim = aMgr.tryClaim (sClaimType, sClaimKey, aLease, true);
    assertTrue (aForcedClaim.isSuccess ());
    assertFalse (aForcedClaim.getClaimToken ().equals (aClaim.getClaimToken ()));
    assertTrue (aMgr.tryClaim (sClaimType, sClaimKey, aLease, false).isInProgress ());
    // The old token must not finish the new claim
    assertFalse (aMgr.markFailed (sClaimType, sClaimKey, aClaim.getClaimToken ()).isSuccess ());
    assertTrue (aMgr.markDone (sClaimType, sClaimKey, aForcedClaim.getClaimToken ()).isSuccess ());
  }

  @Test
  public void testClaimFailedIsClaimedAgain ()
  {
    final IClaimManager aMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimType = _uniqueID ();
    final String sClaimKey = "2026-11";
    final Duration aLease = Duration.ofHours (1);

    final ClaimResult aClaim = aMgr.tryClaim (sClaimType, sClaimKey, aLease, false);
    assertTrue (aClaim.isSuccess ());
    assertTrue (aMgr.markFailed (sClaimType, sClaimKey, aClaim.getClaimToken ()).isSuccess ());

    final ClaimResult aSecondClaim = aMgr.tryClaim (sClaimType, sClaimKey, aLease, false);
    assertTrue (aSecondClaim.isSuccess ());
    assertTrue (aMgr.markDone (sClaimType, sClaimKey, aSecondClaim.getClaimToken ()).isSuccess ());
    assertTrue (aMgr.tryClaim (sClaimType, sClaimKey, aLease, false).isAlreadyDone ());
  }

  @Test
  public void testClaimExpiredLeaseIsTakenOver () throws Exception
  {
    final IClaimManager aMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimType = _uniqueID ();
    final String sClaimKey = "2026-11";

    // Like an instance that stopped during the run
    final ClaimResult aClaim = aMgr.tryClaim (sClaimType, sClaimKey, Duration.ofMillis (1), false);
    assertTrue (aClaim.isSuccess ());
    Thread.sleep (50);

    final ClaimResult aTakeOver = _onOtherConnection ( () -> aMgr.tryClaim (sClaimType,
                                                                               sClaimKey,
                                                                               Duration.ofHours (1),
                                                                               false));
    assertTrue (aTakeOver.isSuccess ());

    // The first run must not finish the claim it lost
    assertFalse (aMgr.markDone (sClaimType, sClaimKey, aClaim.getClaimToken ()).isSuccess ());
    assertTrue (aMgr.markDone (sClaimType, sClaimKey, aTakeOver.getClaimToken ()).isSuccess ());
  }

  @Test
  public void testClaimOnlyOneOfConcurrentRunsWins () throws Exception
  {
    final IClaimManager aMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimType = _uniqueID ();
    final String sClaimKey = "2026-11";
    final int nRuns = 8;

    // Like all instances firing the same scheduled job, or receiving the same document, at the same time
    final ExecutorService aES = Executors.newFixedThreadPool (nRuns);
    try
    {
      final CountDownLatch aStart = new CountDownLatch (1);
      final ICommonsList <Future <ClaimResult>> aFutures = new CommonsArrayList <> ();
      for (int i = 0; i < nRuns; ++i)
        aFutures.add (aES.submit ( () -> {
          aStart.await ();
          return aMgr.tryClaim (sClaimType, sClaimKey, Duration.ofHours (1), false);
        }));
      aStart.countDown ();

      int nWon = 0;
      for (final Future <ClaimResult> aFuture : aFutures)
      {
        final ClaimResult aResult = aFuture.get (30, TimeUnit.SECONDS);
        if (aResult.isSuccess ())
          nWon++;
        else
          assertTrue (aResult.toString (), aResult.isInProgress ());
      }
      assertEquals (1, nWon);
    }
    finally
    {
      aES.shutdownNow ();
    }
  }

  @Test
  public void testClaimDeleteAllClaimedBefore ()
  {
    final IClaimManager aMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimType = _uniqueID ();
    final String sOtherClaimType = _uniqueID ();
    final Duration aLease = Duration.ofHours (1);

    // Claims in every status are deleted
    final ClaimResult aDone = aMgr.tryClaim (sClaimType, "sbdh-1", aLease, false);
    assertTrue (aMgr.markDone (sClaimType, "sbdh-1", aDone.getClaimToken ()).isSuccess ());
    final ClaimResult aFailed = aMgr.tryClaim (sClaimType, "sbdh-2", aLease, false);
    assertTrue (aMgr.markFailed (sClaimType, "sbdh-2", aFailed.getClaimToken ()).isSuccess ());
    assertTrue (aMgr.tryClaim (sClaimType, "sbdh-3", aLease, false).isSuccess ());
    assertTrue (aMgr.tryClaim (sOtherClaimType, "sbdh-1", aLease, false).isSuccess ());

    // Nothing was claimed before that date time
    assertEquals (0, aMgr.deleteAllClaimedBefore (sClaimType, _now ().minusHours (1)));

    assertEquals (3, aMgr.deleteAllClaimedBefore (sClaimType, _now ().plusMinutes (1)));
    // The deleted item can be claimed again
    assertTrue (aMgr.tryClaim (sClaimType, "sbdh-1", aLease, false).isSuccess ());
    // Claims of other types are untouched
    assertTrue (aMgr.tryClaim (sOtherClaimType, "sbdh-1", aLease, false).isInProgress ());
  }
}
