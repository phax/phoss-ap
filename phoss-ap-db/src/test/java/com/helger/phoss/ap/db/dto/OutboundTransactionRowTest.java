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
package com.helger.phoss.ap.db.dto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.junit.Rule;
import org.junit.Test;

import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.phoss.ap.api.codelist.EMlsReceptionStatus;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.ESourceType;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.db.testhelper.DBResultRowHelper;
import com.helger.scope.mock.ScopeTestRule;

/**
 * Test class for {@link OutboundTransactionRow}.
 *
 * @author Philip Helger
 */
public final class OutboundTransactionRowTest
{
  @Rule
  public final ScopeTestRule m_aRule = new ScopeTestRule ();

  @NonNull
  private static DBResultRow _createValidRow ()
  {
    final OffsetDateTime aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();

    // 35 columns, matching OutboundTransactionRow constructor order
    // 0 id
    // 1 transactionType
    // 2 senderID
    // 3 receiverID
    // 4 docTypeID
    // 5 processID
    // 6 sbdhInstanceID
    // 7 sourceType
    // 8 documentPath
    // 9 documentSize
    // 10 documentHash
    // 11 c1CountryCode
    // 12 status
    // 13 attemptCount
    // 14 createdDT
    // 15 completedDT (nullable)
    // 16 reportingStatus
    // 17 nextRetryDT (nullable)
    // 18 errorDetails (nullable)
    // 19 mlsTo (nullable)
    // 20 mlsStatus (nullable)
    // 21 mlsReceivedDT (nullable)
    // 22 mlsID (nullable)
    // 23 mlsInboundTransactionID (nullable)
    // 24 sbdhStandard (nullable)
    // 25 sbdhTypeVersion (nullable)
    // 26 sbdhType (nullable)
    // 27 payloadMimeType (nullable)
    // 28 custom1 (nullable)
    // 29 custom2 (nullable)
    // 30 custom3 (nullable)
    // 31 mlsType (nullable)
    // 32 requestedAS4MessageID (nullable)
    // 33 closedDT (nullable)
    // 34 closedNote (nullable)
    return DBResultRowHelper.createRow ("tx-001",
                                        ETransactionType.BUSINESS_DOCUMENT.getID (),
                                        "iso6523-actorid-upis::sender",
                                        "iso6523-actorid-upis::recv",
                                        "busdox-docid-qns::inv",
                                        "cenbii-procid-ubl::proc",
                                        "sbdh-001",
                                        ESourceType.PAYLOAD_ONLY.getID (),
                                        "/tmp/test-outbound.sbd",
                                        Long.valueOf (3L),
                                        // 10
                                        "abc123hash",
                                        "DE",
                                        EOutboundStatus.PENDING.getID (),
                                        Integer.valueOf (0),
                                        aNow,
                                        null,
                                        EReportingStatus.PENDING.getID (),
                                        null,
                                        null,
                                        null,
                                        // 20
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        // 28 custom1, 29 custom2, 30 custom3
                                        null,
                                        null,
                                        null,
                                        // 31 mlsType, 32 requestedAS4MessageID
                                        null,
                                        null,
                                        // 33 closedDT, 34 closedNote
                                        null,
                                        null);
  }

  @Test
  public void testAllMandatoryFieldsMappedCorrectly ()
  {
    final DBResultRow aRow = _createValidRow ();
    final OutboundTransactionRow aTx = new OutboundTransactionRow (aRow);

    assertEquals ("tx-001", aTx.getID ());
    assertEquals (ETransactionType.BUSINESS_DOCUMENT, aTx.getTransactionType ());
    assertEquals ("iso6523-actorid-upis::sender", aTx.getSenderID ());
    assertEquals ("iso6523-actorid-upis::recv", aTx.getReceiverID ());
    assertEquals ("busdox-docid-qns::inv", aTx.getDocTypeID ());
    assertEquals ("cenbii-procid-ubl::proc", aTx.getProcessID ());
    assertEquals ("sbdh-001", aTx.getSbdhInstanceID ());
    assertEquals (ESourceType.PAYLOAD_ONLY, aTx.getSourceType ());
    assertEquals ("/tmp/test-outbound.sbd", aTx.getDocumentPath ());
    assertEquals (3L, aTx.getDocumentSize ());
    assertEquals ("abc123hash", aTx.getDocumentHash ());
    assertEquals ("DE", aTx.getC1CountryCode ());
    assertEquals (EOutboundStatus.PENDING, aTx.getStatus ());
    assertEquals (0, aTx.getAttemptCount ());
    assertNotNull (aTx.getCreatedDT ());
    assertEquals (EReportingStatus.PENDING, aTx.getReportingStatus ());
    assertNull (aTx.getSbdhStandard ());
    assertNull (aTx.getSbdhTypeVersion ());
    assertNull (aTx.getSbdhType ());
    assertNull (aTx.getPayloadMimeType ());
    assertNull (aTx.getCustom1 ());
    assertNull (aTx.getCustom2 ());
    assertNull (aTx.getCustom3 ());
  }

  @Test
  public void testNullableFieldsReturnNull ()
  {
    final OutboundTransactionRow aTx = new OutboundTransactionRow (_createValidRow ());
    assertNull (aTx.getCompletedDT ());
    assertNull (aTx.getNextRetryDT ());
    assertNull (aTx.getErrorDetails ());
    assertNull (aTx.getMlsTo ());
    assertNull (aTx.getMlsStatus ());
    assertNull (aTx.getMlsReceivedDT ());
    assertNull (aTx.getMlsID ());
    assertNull (aTx.getMlsInboundTransactionID ());
    assertNull (aTx.getMlsType ());
    assertNull (aTx.getRequestedAS4MessageID ());
    assertNull (aTx.getClosedDT ());
    assertNull (aTx.getClosedNote ());
  }

  @Test
  public void testAllFieldsPopulated ()
  {
    final OffsetDateTime aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();
    final OffsetDateTime aCompleted = aNow.plusMinutes (5);
    final OffsetDateTime aMlsReceived = aNow.plusMinutes (10);

    final DBResultRow aRow = DBResultRowHelper.createRow ("tx-full",
                                                          ETransactionType.MLS_RESPONSE.getID (),
                                                          "sender-full",
                                                          "receiver-full",
                                                          "doctype-full",
                                                          "process-full",
                                                          "sbdh-full",
                                                          ESourceType.PREBUILT_SBD.getID (),
                                                          "/tmp/test-full.sbd",
                                                          Long.valueOf (2L),
                                                          "hash-full",
                                                          "AT",
                                                          EOutboundStatus.SENT.getID (),
                                                          Integer.valueOf (2),
                                                          aNow,
                                                          aCompleted,
                                                          EReportingStatus.REPORTED.getID (),
                                                          aNow.plusMinutes (1),
                                                          "some error",
                                                          "mls-to-value",
                                                          "received_ap",
                                                          aMlsReceived,
                                                          "mls-id-123",
                                                          "mls-inbound-tx-456",
                                                          "sbdh-std",
                                                          "sbdh-type-ver",
                                                          "sbdh-type",
                                                          "application/xml",
                                                          "custom-1",
                                                          "custom-2",
                                                          "custom-3",
                                                          EPeppolMLSType.ALWAYS_SEND.getID (),
                                                          "id@backend.example.org",
                                                          aNow.plusMinutes (20),
                                                          "closed-note");
    final OutboundTransactionRow aTx = new OutboundTransactionRow (aRow);

    assertEquals ("tx-full", aTx.getID ());
    assertEquals (ETransactionType.MLS_RESPONSE, aTx.getTransactionType ());
    assertEquals (ESourceType.PREBUILT_SBD, aTx.getSourceType ());
    assertEquals (EOutboundStatus.SENT, aTx.getStatus ());
    assertEquals (EReportingStatus.REPORTED, aTx.getReportingStatus ());
    assertEquals (2, aTx.getAttemptCount ());
    assertNotNull (aTx.getCompletedDT ());
    assertNotNull (aTx.getNextRetryDT ());
    assertEquals ("some error", aTx.getErrorDetails ());
    assertEquals ("mls-to-value", aTx.getMlsTo ());
    assertEquals (EMlsReceptionStatus.RECEIVED_AP, aTx.getMlsStatus ());
    assertNotNull (aTx.getMlsReceivedDT ());
    assertEquals ("mls-id-123", aTx.getMlsID ());
    assertEquals ("mls-inbound-tx-456", aTx.getMlsInboundTransactionID ());
    assertEquals ("sbdh-std", aTx.getSbdhStandard ());
    assertEquals ("sbdh-type-ver", aTx.getSbdhTypeVersion ());
    assertEquals ("sbdh-type", aTx.getSbdhType ());
    assertEquals ("application/xml", aTx.getPayloadMimeType ());
    assertEquals ("custom-1", aTx.getCustom1 ());
    assertEquals ("custom-2", aTx.getCustom2 ());
    assertEquals ("custom-3", aTx.getCustom3 ());
    assertEquals (EPeppolMLSType.ALWAYS_SEND, aTx.getMlsType ());
    assertEquals ("id@backend.example.org", aTx.getRequestedAS4MessageID ());
    assertNotNull (aTx.getClosedDT ());
    assertEquals ("closed-note", aTx.getClosedNote ());
  }
}
