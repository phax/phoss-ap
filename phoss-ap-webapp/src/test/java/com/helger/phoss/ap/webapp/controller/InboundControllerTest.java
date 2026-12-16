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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.helger.base.state.ESuccess;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.dto.ReportResponse;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.core.reporting.APPeppolReportingHelper;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Test class for {@link InboundController}.
 *
 * @author Philip Helger
 */
final class InboundControllerTest
{
  private final InboundController m_aController = new InboundController ();

  @Test
  void testReportInboundInvalidInput ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      ResponseEntity <ReportResponse> aResp = m_aController.reportInbound ("tx-123\n2026-12-16 INFO Fake log entry",
                                                                           "AT");
      assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("invalid", aResp.getBody ().getStatus ());

      for (final String sCountryCode : new String [] { "", "A", "AUT", "A\n", "A-" })
      {
        aResp = m_aController.reportInbound ("tx-123", sCountryCode);
        assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
        assertNotNull (aResp.getBody ());
        assertEquals ("invalid", aResp.getBody ().getStatus ());
      }

      assertEquals (HttpStatus.BAD_REQUEST, m_aController.getStatus ("tx\r\nFake", true).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST,
                    m_aController.getMissingC4CountryCodeForTransaction ("tx\nFake").getStatusCode ());

      // Rejected before any lookup
      aMock.verifyNoInteractions ();
    }
  }

  @Test
  void testReportInboundUpperCasesCountryCode ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class);
         final MockedStatic <APPeppolReportingHelper> aMockReporting = mockStatic (APPeppolReportingHelper.class))
    {
      final IInboundTransactionManager aTxMgr = mock (IInboundTransactionManager.class);
      final IInboundTransaction aTx = mock (IInboundTransaction.class);
      when (aTx.getID ()).thenReturn ("id-123");
      when (aTxMgr.getBySbdhInstanceID ("tx-123")).thenReturn (aTx);
      when (aTxMgr.updateC4CountryCode ("id-123", "AT")).thenReturn (ESuccess.SUCCESS);
      aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (aTxMgr);
      aMockReporting.when ( () -> APPeppolReportingHelper.createInboundPeppolReportingItem ("id-123"))
                    .thenReturn (ESuccess.SUCCESS);

      final ResponseEntity <ReportResponse> aResp = m_aController.reportInbound ("tx-123", "at");
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      verify (aTxMgr).updateC4CountryCode ("id-123", "AT");
    }
  }
}
