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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.helger.base.state.ESuccess;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.dto.InboundTransactionResponse;
import com.helger.phoss.ap.api.dto.OutboundTransactionResponse;
import com.helger.phoss.ap.api.mgr.IDocumentPayloadManager;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.inbound.InboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Test class for {@link OperationsController}.
 *
 * @author Philip Helger
 */
final class OperationsControllerTest
{
  private final OperationsController m_aController = new OperationsController ();

  @Test
  void testGetInboundHistory ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getAllTransactions (0, 50)).thenReturn (new CommonsArrayList <> ());
      aMock.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <List <InboundTransactionResponse>> aResp = m_aController.getInboundHistory (0, 50);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals (0, aResp.getBody ().size ());
    }
  }

  @Test
  void testGetInboundSize ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (Long.valueOf (aTxMgr.getTransactionCount ())).thenReturn (Long.valueOf (42));
      aMock.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <Long> aResp = m_aController.getInboundSize ();
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertEquals (Long.valueOf (42L), aResp.getBody ());
    }
  }

  @Test
  void testGetInboundPayloadNotFound ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("missing-id")).thenReturn (null);
      aMock.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <byte []> aResp = m_aController.getInboundPayload ("missing-id");
      assertEquals (HttpStatus.NOT_FOUND, aResp.getStatusCode ());
    }
  }

  @Test
  void testGetInboundPayloadSuccess () throws Exception
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <APBasicMetaManager> aMockBasic = mockStatic (APBasicMetaManager.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = mock (IInboundTransaction.class);
      when (aTx.getDocumentPath ()).thenReturn ("doc/path/test.xml");
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("tx-123")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final IDocumentPayloadManager aDocPayloadMgr = mock (IDocumentPayloadManager.class);
      final byte [] aBytes = { 1, 2, 3, 4 };
      when (aDocPayloadMgr.readDocument ("doc/path/test.xml")).thenReturn (aBytes);
      aMockBasic.when (APBasicMetaManager::getDocPayloadMgr).thenReturn (aDocPayloadMgr);

      final ResponseEntity <byte []> aResp = m_aController.getInboundPayload ("tx-123");
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertArrayEquals (aBytes, aResp.getBody ());
    }
  }

  @Test
  void testReplayInboundNotFound ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("missing-id")).thenReturn (null);
      aMock.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.replayInbound ("missing-id");
      assertEquals (HttpStatus.NOT_FOUND, aResp.getStatusCode ());
    }
  }

  @NonNull
  private static IInboundTransaction _mockInboundTx (@NonNull final EInboundStatus eStatus)
  {
    final IInboundTransaction aTx = mock (IInboundTransaction.class);
    when (aTx.getID ()).thenReturn ("id-123");
    when (aTx.getStatus ()).thenReturn (eStatus);
    when (aTx.getReportingStatus ()).thenReturn (EReportingStatus.PENDING);
    when (aTx.getMlsType ()).thenReturn (EPeppolMLSType.ALWAYS_SEND);
    return aTx;
  }

  @Test
  void testReplayInboundSuccess ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <InboundOrchestrator> aMockOrchestrator = mockStatic (InboundOrchestrator.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = _mockInboundTx (EInboundStatus.FORWARD_FAILED);
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (aTx);
      when (aTxMgr.claimForReplay ("id-123", EInboundStatus.FORWARD_FAILED)).thenReturn (ESuccess.SUCCESS);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      aMockOrchestrator.when (() -> InboundOrchestrator.forwardDocumentAndSendMls ("API Replay: ", aTx))
                       .thenReturn (ESuccess.SUCCESS);

      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.replayInbound ("tx-123");
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      verify (aTxMgr).claimForReplay ("id-123", EInboundStatus.FORWARD_FAILED);
    }
  }

  private void _assertReplayRejected (@NonNull final EInboundStatus eStatus)
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <InboundOrchestrator> aMockOrchestrator = mockStatic (InboundOrchestrator.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = _mockInboundTx (eStatus);
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.replayInbound ("tx-123");
      assertEquals (HttpStatus.CONFLICT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      // Neither claimed, nor forwarded, nor answered
      verify (aTxMgr, never ()).claimForReplay (any (), any ());
      aMockOrchestrator.verifyNoInteractions ();
    }
  }

  @Test
  void testReplayInboundReceived ()
  {
    _assertReplayRejected (EInboundStatus.RECEIVED);
  }

  @Test
  void testReplayInboundReceiveRecovering ()
  {
    _assertReplayRejected (EInboundStatus.RECEIVE_RECOVERING);
  }

  @Test
  void testReplayInboundVerificationDeferred ()
  {
    _assertReplayRejected (EInboundStatus.VERIFICATION_DEFERRED);
  }

  @Test
  void testReplayInboundForwarding ()
  {
    _assertReplayRejected (EInboundStatus.FORWARDING);
  }

  @Test
  void testReplayInboundClaimLost ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <InboundOrchestrator> aMockOrchestrator = mockStatic (InboundOrchestrator.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = _mockInboundTx (EInboundStatus.FORWARD_FAILED);
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (aTx);
      // E.g. the retry scheduler claimed it first
      when (aTxMgr.claimForReplay ("id-123", EInboundStatus.FORWARD_FAILED)).thenReturn (ESuccess.FAILURE);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.replayInbound ("tx-123");
      assertEquals (HttpStatus.CONFLICT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      aMockOrchestrator.verifyNoInteractions ();
    }
  }

  @Test
  void testReplayInboundArchived ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <InboundOrchestrator> aMockOrchestrator = mockStatic (InboundOrchestrator.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = _mockInboundTx (EInboundStatus.FORWARDED);
      // Only in the archive
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (null);
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("tx-123")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.replayInbound ("tx-123");
      assertEquals (HttpStatus.CONFLICT, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      verify (aTxMgr, never ()).claimForReplay (any (), any ());
      aMockOrchestrator.verifyNoInteractions ();
    }
  }

  @Test
  void testGetOutboundHistory ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      when (aTxMgr.getAllTransactions (0, 50)).thenReturn (new CommonsArrayList <> ());
      aMock.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <List <OutboundTransactionResponse>> aResp = m_aController.getOutboundHistory (0, 50);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals (0, aResp.getBody ().size ());
    }
  }

  @Test
  void testGetOutboundSize ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      when (Long.valueOf (aTxMgr.getTransactionCount ())).thenReturn (Long.valueOf (100L));
      aMock.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <Long> aResp = m_aController.getOutboundSize ();
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertEquals (Long.valueOf (100L), aResp.getBody ());
    }
  }

  @Test
  void testGetOutboundPayloadNotFound ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("missing-id")).thenReturn (null);
      aMock.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <byte []> aResp = m_aController.getOutboundPayload ("missing-id");
      assertEquals (HttpStatus.NOT_FOUND, aResp.getStatusCode ());
    }
  }

  @Test
  void testGetOutboundPayloadSuccess () throws Exception
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <APBasicMetaManager> aMockBasic = mockStatic (APBasicMetaManager.class))
    {
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      final IOutboundTransaction aTx = mock (IOutboundTransaction.class);
      when (aTx.getDocumentPath ()).thenReturn ("doc/path/outbound.xml");
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("out-123")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final IDocumentPayloadManager aDocPayloadMgr = mock (IDocumentPayloadManager.class);
      final byte [] aBytes = { 5, 6, 7, 8 };
      when (aDocPayloadMgr.readDocument ("doc/path/outbound.xml")).thenReturn (aBytes);
      aMockBasic.when (APBasicMetaManager::getDocPayloadMgr).thenReturn (aDocPayloadMgr);

      final ResponseEntity <byte []> aResp = m_aController.getOutboundPayload ("out-123");
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertArrayEquals (aBytes, aResp.getBody ());
    }
  }

  @Test
  void testControlCharsInIDsAreRejected ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <InboundOrchestrator> aMockOrchestrator = mockStatic (InboundOrchestrator.class))
    {
      final String sBadID = "tx-123\n2026-12-16 INFO Fake log entry";
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.getInboundPayload (sBadID).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.replayInbound (sBadID).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.reverifyAndForwardInbound (sBadID).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.closeInbound (sBadID, null).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.getOutboundPayload (sBadID).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.closeOutbound (sBadID, null).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST,
                    m_aController.resetCircuitBreaker ("smp$https://smp.example.org\r\nFake").getStatusCode ());

      // Rejected before any lookup
      aMockJdbc.verifyNoInteractions ();
      aMockOrchestrator.verifyNoInteractions ();
    }
  }

  @Test
  void testCloseInboundWithMultiLineNote ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      final String sNote = "Delivered manually\nTicket 4711";
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = _mockInboundTx (EInboundStatus.PERMANENTLY_FAILED);
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (aTx);
      when (aTxMgr.close ("id-123", sNote)).thenReturn (ESuccess.SUCCESS);
      when (aTxMgr.getBySbdhInstanceIDIncludingArchive ("tx-123")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);

      // A multi-line note is legitimate and stored unchanged
      final ResponseEntity <InboundTransactionResponse> aResp = m_aController.closeInbound ("tx-123", sNote);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      verify (aTxMgr).close ("id-123", sNote);
    }
  }
}
