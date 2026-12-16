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
package com.helger.phoss.ap.webapp.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.peppol.doctype.EPredefinedDocumentTypeIdentifier;
import com.helger.peppolid.peppol.process.EPredefinedProcessIdentifier;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EMlsReceptionStatus;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.dto.MlsSendIssue;
import com.helger.phoss.ap.api.dto.MlsSendRequest;
import com.helger.phoss.ap.api.dto.OutboundTransactionResponse;
import com.helger.phoss.ap.api.dto.ReportResponse;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.mls.MlsCreationResult;
import com.helger.phoss.ap.core.mls.MlsHandler;
import com.helger.phoss.ap.core.outbound.MlsSmpFallback;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Test class for {@link MlsController}.
 *
 * @author Philip Helger
 */
final class MlsControllerTest
{
  private static final String SBDH_ID = "550e8400-e29b-41d4-a716-446655440000";

  private final MlsController m_aController = new MlsController ();

  private static MlsSendRequest _request (final String sResponseCode)
  {
    final MlsSendRequest ret = new MlsSendRequest ();
    ret.setSbdhInstanceID (SBDH_ID);
    ret.setResponseCode (sResponseCode);
    return ret;
  }

  private static IInboundTransaction _businessDocumentTx ()
  {
    final IInboundTransaction ret = mock (IInboundTransaction.class);
    when (ret.getID ()).thenReturn ("tx-123");
    when (ret.getSbdhInstanceID ()).thenReturn (SBDH_ID);
    when (ret.getDocTypeID ()).thenReturn ("busdox-docid-qns::urn:test:invoice");
    when (ret.getProcessID ()).thenReturn ("cenbii-procid-ubl::urn:test:process");
    when (ret.getMlsType ()).thenReturn (EPeppolMLSType.ALWAYS_SEND);
    when (ret.getStatus ()).thenReturn (EInboundStatus.FORWARDED);
    return ret;
  }

  private static IOutboundTransaction _sentOutboundTx ()
  {
    final IOutboundTransaction ret = mock (IOutboundTransaction.class);
    when (ret.getID ()).thenReturn ("out-123");
    when (ret.getSbdhInstanceID ()).thenReturn (SBDH_ID);
    when (ret.getTransactionType ()).thenReturn (ETransactionType.BUSINESS_DOCUMENT);
    when (ret.getStatus ()).thenReturn (EOutboundStatus.SENT);
    when (ret.getReportingStatus ()).thenReturn (EReportingStatus.PENDING);
    when (ret.getMlsStatus ()).thenReturn (EMlsReceptionStatus.PENDING);
    return ret;
  }

  @Test
  void testGetMissingOutboundMls ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      aMockConfig.when (APCoreConfig::getMlsType).thenReturn (EPeppolMLSType.FAILURE_ONLY);

      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);
      // Created outside of the stubbing of the manager - Mockito does not allow nested stubbing
      final IOutboundTransaction aTx = _sentOutboundTx ();
      when (aTxMgr.getAllWaitingForMls (isNull (), eq (EPeppolMLSType.FAILURE_ONLY))).thenReturn (new CommonsArrayList <> (aTx));

      // Without "overdue" all waiting transactions are returned, independent of the timeout
      final ResponseEntity <List <OutboundTransactionResponse>> aResp = m_aController.getMissingOutboundMls (false);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals (1, aResp.getBody ().size ());
      assertEquals ("out-123", aResp.getBody ().get (0).getID ());
      assertEquals (EMlsReceptionStatus.PENDING.getID (), aResp.getBody ().get (0).getMlsStatus ());
    }
  }

  @Test
  void testGetMissingOutboundMlsOverdue ()
  {
    final OffsetDateTime aNow = OffsetDateTime.of (2026, 12, 11, 10, 0, 0, 0, ZoneOffset.UTC);
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <APBasicMetaManager> aMockBasic = mockStatic (APBasicMetaManager.class))
    {
      aMockConfig.when (APCoreConfig::getMlsType).thenReturn (EPeppolMLSType.ALWAYS_SEND);
      aMockConfig.when (APCoreConfig::getMlsReceptionTimeout).thenReturn (Duration.ofMinutes (25));

      final IAPTimestampManager aTimestampMgr = mock (IAPTimestampManager.class);
      when (aTimestampMgr.getCurrentDateTimeUTC ()).thenReturn (aNow);
      aMockBasic.when (APBasicMetaManager::getTimestampMgr).thenReturn (aTimestampMgr);

      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);
      when (aTxMgr.getAllWaitingForMls (any (), any ())).thenReturn (new CommonsArrayList <> ());

      final ResponseEntity <List <OutboundTransactionResponse>> aResp = m_aController.getMissingOutboundMls (true);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals (0, aResp.getBody ().size ());
      verify (aTxMgr).getAllWaitingForMls (aNow.minusMinutes (25), EPeppolMLSType.ALWAYS_SEND);

      // With the check disabled, "overdue" has no effect
      aMockConfig.when (APCoreConfig::getMlsReceptionTimeout).thenReturn (Duration.ZERO);
      m_aController.getMissingOutboundMls (true);
      verify (aTxMgr).getAllWaitingForMls (null, EPeppolMLSType.ALWAYS_SEND);
    }
  }

  @Test
  void testSendMlsGloballyDisabled ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.FALSE);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.SERVICE_UNAVAILABLE, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("disabled", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsWithoutSbdhInstanceID ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final MlsSendRequest aRequest = _request ("AP");
      aRequest.setSbdhInstanceID (null);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (aRequest);
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsWithControlCharsInSbdhInstanceID ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final MlsSendRequest aRequest = _request ("AP");
      aRequest.setSbdhInstanceID ("tx-123\n2026-12-16 INFO Fake log entry");

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (aRequest);
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());
      aMockJdbc.verifyNoInteractions ();
    }
  }

  @Test
  void testSendMlsWithUnknownResponseCode ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("XX"));
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsRejectionWithoutIssues ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("RE"));
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsWithUnknownStatusReasonCode ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final MlsSendIssue aIssue = new MlsSendIssue ();
      aIssue.setStatusReasonCode ("XX");
      aIssue.setErrorField ("NA");
      aIssue.setDescription ("Whatever");

      final MlsSendRequest aRequest = _request ("RE");
      aRequest.setIssues (List.of (aIssue));

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (aRequest);
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsUnknownTransaction ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (null);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.NOT_FOUND, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("not-found", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsForInboundMls ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransaction aTx = _businessDocumentTx ();
      when (aTx.getDocTypeID ()).thenReturn (EPredefinedDocumentTypeIdentifier.PEPPOL_MLS_1_0.getURIEncoded ());
      when (aTx.getProcessID ()).thenReturn (EPredefinedProcessIdentifier.urn_peppol_edec_mls.getURIEncoded ());

      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.UNPROCESSABLE_CONTENT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("not-eligible", aResp.getBody ().getStatus ());
    }
  }

  @Test
  void testSendMlsTwice ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransaction aTx = _businessDocumentTx ();
      when (aTx.getMlsResponseCode ()).thenReturn (EPeppolMLSResponseCode.ACCEPTANCE);

      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.CONFLICT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("conflict", aResp.getBody ().getStatus ());

      // Nothing was created and nothing was sent
      aMockHandler.verify (() -> MlsHandler.createInboundResultMls (any (), any ()), never ());
    }
  }

  @Test
  void testSendMlsSuccess ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransaction aTx = _businessDocumentTx ();
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final IOutboundTransaction aMlsTx = mock (IOutboundTransaction.class);
      when (aMlsTx.getID ()).thenReturn ("mls-tx-456");
      when (aMlsTx.getSbdhInstanceID ()).thenReturn ("mls-sbdh-789");
      final MlsSmpFallback aFallback = new MlsSmpFallback (mock (IParticipantIdentifier.class), SBDH_ID);
      final MlsCreationResult aCreationResult = MlsCreationResult.created (EPeppolMLSResponseCode.ACCEPTANCE,
                                                                           aMlsTx,
                                                                           aFallback);
      aMockHandler.when (() -> MlsHandler.createInboundResultMls (any (), any ())).thenReturn (aCreationResult);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("sent", aResp.getBody ().getStatus ());
      assertEquals ("tx-123", aResp.getBody ().getTransactionID ());
      assertEquals ("mls-tx-456", aResp.getBody ().getMlsOutboundTransactionID ());
      assertEquals ("mls-sbdh-789", aResp.getBody ().getMlsSbdhInstanceID ());

      // The AS4 transmission happens in the background
      aMockHandler.verify (() -> MlsHandler.sendCreatedMlsAsync (aCreationResult), times (1));
    }
  }

  @Test
  void testSendMlsRecordedOnly ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransaction aTx = _businessDocumentTx ();
      when (aTx.getMlsType ()).thenReturn (EPeppolMLSType.FAILURE_ONLY);

      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final MlsCreationResult aCreationResult = MlsCreationResult.suppressed (EPeppolMLSResponseCode.ACCEPTANCE);
      aMockHandler.when (() -> MlsHandler.createInboundResultMls (any (), any ())).thenReturn (aCreationResult);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("recorded", aResp.getBody ().getStatus ());
      assertNull (aResp.getBody ().getMlsOutboundTransactionID ());
      assertNull (aResp.getBody ().getMlsSbdhInstanceID ());

      aMockHandler.verify (() -> MlsHandler.sendCreatedMlsAsync (any ()), never ());
    }
  }

  @Test
  void testSendMlsCreationFailed ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      final IInboundTransaction aTx = _businessDocumentTx ();
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      aMockHandler.when (() -> MlsHandler.createInboundResultMls (any (), any ()))
                  .thenReturn (MlsCreationResult.failure (EPeppolMLSResponseCode.ACCEPTANCE));

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.INTERNAL_SERVER_ERROR, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("failed", aResp.getBody ().getStatus ());

      aMockHandler.verify (() -> MlsHandler.sendCreatedMlsAsync (any ()), never ());
    }
  }

  @Test
  void testSendMlsNotForwarded ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      // The document never reached the Receiver Backend, so it cannot report an outcome for it
      final IInboundTransaction aTx = _businessDocumentTx ();
      when (aTx.getStatus ()).thenReturn (EInboundStatus.FORWARD_FAILED);

      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.UNPROCESSABLE_CONTENT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("not-eligible", aResp.getBody ().getStatus ());

      aMockHandler.verify (() -> MlsHandler.createInboundResultMls (any (), any ()), never ());
    }
  }

  @Test
  void testSendMlsAlreadyDeterminedInTheMeantime ()
  {
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class);
         final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <MlsHandler> aMockHandler = mockStatic (MlsHandler.class))
    {
      aMockConfig.when (APCoreConfig::isMlsSendingEnabled).thenReturn (Boolean.TRUE);

      // The transaction still looks unanswered, but the MLS claim was lost - e.g. to the watchdog
      final IInboundTransaction aTx = _businessDocumentTx ();
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceID (SBDH_ID)).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      aMockHandler.when (() -> MlsHandler.createInboundResultMls (any (), any ()))
                  .thenReturn (MlsCreationResult.alreadyDetermined (EPeppolMLSResponseCode.ACCEPTANCE));

      final ResponseEntity <ReportResponse> aResp = m_aController.sendMls (_request ("AP"));
      assertEquals (HttpStatus.CONFLICT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("conflict", aResp.getBody ().getStatus ());

      aMockHandler.verify (() -> MlsHandler.sendCreatedMlsAsync (any ()), never ());
    }
  }
}
