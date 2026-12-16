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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.helger.peppolid.IDocumentTypeIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.peppolid.factory.PeppolLaxIdentifierFactory;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.dto.OutboundTransactionResponse;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Test class for {@link OutboundController}.
 *
 * @author Philip Helger
 */
final class OutboundControllerTest
{
  /**
   * France Factur-X - the syntax specific ID "urn:peppol:doctype:pdf+xml" is not XML. The SBDH
   * values used below are the ones from "Peppol - France - Solution Architecture 1.3.0" section
   * 6.1.1 - note that the TypeVersion is "0" and not the "D22B" from the document type ID.
   */
  private static final String DOCTYPE_PDF = "busdox-docid-qns::urn:peppol:doctype:pdf+xml##urn:cen.eu:en16931:2017#conformant#urn:peppol:france:billing:Factur-X:1.0::D22B";
  /** Regular Peppol BIS Billing UBL Invoice - the syntax specific ID is XML */
  private static final String DOCTYPE_XML = "busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0::2.1";

  @NonNull
  private static IDocumentTypeIdentifier _docType (@Nullable final String s)
  {
    final IDocumentTypeIdentifier ret = PeppolIdentifierFactory.INSTANCE.parseDocumentTypeIdentifier (s);
    assertNotNull (ret);
    return ret;
  }

  private static void _assertBadRequest (@NonNull final ResponseEntity <String> aResponse,
                                         @NonNull final String sExpectedParamName)
  {
    assertNotNull (aResponse);
    assertEquals (HttpStatus.BAD_REQUEST, aResponse.getStatusCode ());
    final String sBody = aResponse.getBody ();
    assertNotNull (sBody);
    assertTrue (sBody.contains ("'" + sExpectedParamName + "'"), sBody);
  }

  @Test
  void testXMLDocTypeNeedsNoOverrides ()
  {
    assertNull (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_XML), null, null, null, null));
  }

  @Test
  void testXMLDocTypeWithPayloadMimeTypeIsAccepted ()
  {
    // Only logs a warning, but is not rejected
    assertNull (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_XML),
                                                                null,
                                                                null,
                                                                null,
                                                                "application/pdf"));
  }

  @Test
  void testNonXMLDocTypeWithoutAnyOverride ()
  {
    _assertBadRequest (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_PDF), null, null, null, null),
                       "payloadMimeType");
  }

  @Test
  void testNonXMLDocTypeWithoutSbdhStandard ()
  {
    _assertBadRequest (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_PDF),
                                                                       null,
                                                                       "0",
                                                                       "Invoice",
                                                                       "application/pdf"), "sbdhStandard");
  }

  @Test
  void testNonXMLDocTypeWithoutSbdhTypeVersion ()
  {
    _assertBadRequest (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_PDF),
                                                                       "urn:peppol:doctype:pdf+xml",
                                                                       null,
                                                                       "Invoice",
                                                                       "application/pdf"), "sbdhTypeVersion");
  }

  @Test
  void testNonXMLDocTypeWithoutSbdhType ()
  {
    _assertBadRequest (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_PDF),
                                                                       "urn:peppol:doctype:pdf+xml",
                                                                       "0",
                                                                       null,
                                                                       "application/pdf"), "sbdhType");
  }

  @Test
  void testNonXMLDocTypeComplete ()
  {
    assertNull (OutboundController.validateNonXMLPayloadParams (_docType (DOCTYPE_PDF),
                                                                "urn:peppol:doctype:pdf+xml",
                                                                "0",
                                                                "Invoice",
                                                                "application/pdf"));
  }

  @Test
  void testNonPeppolDocTypeLayoutIsIgnored ()
  {
    // Only reachable in "lax" identifier mode. No "##" present, so the parts cannot be
    // extracted - the check must silently pass instead of failing the submission
    final IDocumentTypeIdentifier aDocTypeID = PeppolLaxIdentifierFactory.INSTANCE.createDocumentTypeIdentifierWithDefaultScheme ("SomethingCompletelyDifferent");
    assertNotNull (aDocTypeID);
    assertNull (OutboundController.validateNonXMLPayloadParams (aDocTypeID, null, null, null, null));
  }

  @Test
  void testMlsType ()
  {
    assertNull (OutboundController.validateMlsType (null));
    assertNull (OutboundController.validateMlsType (""));
    assertNull (OutboundController.validateMlsType ("FAILURE_ONLY"));
    assertNull (OutboundController.validateMlsType ("ALWAYS_SEND"));
    _assertBadRequest (OutboundController.validateMlsType ("NEVER"), "mlsType");
  }

  @Test
  void testAS4MessageIDInvalidSyntax ()
  {
    // Absent means a random one is used
    assertNull (OutboundController.validateAS4MessageID (null));
    assertNull (OutboundController.validateAS4MessageID (""));

    // The syntax is checked before any database lookup
    final ResponseEntity <String> aResponse = OutboundController.validateAS4MessageID ("no-at-sign");
    assertNotNull (aResponse);
    assertEquals (HttpStatus.BAD_REQUEST, aResponse.getStatusCode ());
  }

  @NonNull
  private static IOutboundTransaction _mockMlsTx ()
  {
    final IOutboundTransaction ret = mock (IOutboundTransaction.class);
    when (ret.getID ()).thenReturn ("mls-tx-1");
    when (ret.getSbdhInstanceID ()).thenReturn ("mls-sbdh-1");
    when (ret.getTransactionType ()).thenReturn (ETransactionType.MLS_RESPONSE);
    when (ret.getStatus ()).thenReturn (EOutboundStatus.SENT);
    when (ret.getReportingStatus ()).thenReturn (EReportingStatus.EXCLUDED);
    return ret;
  }

  @Test
  void testGetStatusByID ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransaction aTx = _mockMlsTx ();
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      when (aTxMgr.getByID ("mls-tx-1")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <OutboundTransactionResponse> aResp = new OutboundController ().getStatusByID ("mls-tx-1",
                                                                                                          false);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("mls-tx-1", aResp.getBody ().getID ());
      assertEquals ("mls-sbdh-1", aResp.getBody ().getSbdhInstanceID ());
      assertEquals ("mls_response", aResp.getBody ().getTransactionType ());
      assertEquals ("sent", aResp.getBody ().getStatus ());

      // The archive is only searched on request
      verify (aTxMgr, never ()).getByIDIncludingArchive (any ());
    }
  }

  @Test
  void testGetStatusByIDIncludingArchive ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransaction aTx = _mockMlsTx ();
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      when (aTxMgr.getByIDIncludingArchive ("mls-tx-1")).thenReturn (aTx);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <OutboundTransactionResponse> aResp = new OutboundController ().getStatusByID ("mls-tx-1",
                                                                                                          true);
      assertEquals (HttpStatus.OK, aResp.getStatusCode ());
      assertNotNull (aResp.getBody ());
      assertEquals ("mls-tx-1", aResp.getBody ().getID ());

      verify (aTxMgr, never ()).getByID (any ());
    }
  }

  @Test
  void testGetStatusByIDNotFound ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMockJdbc = mockStatic (APJdbcMetaManager.class))
    {
      final IOutboundTransactionManager aTxMgr = mock (IOutboundTransactionManager.class);
      aMockJdbc.when (APJdbcMetaManager::getOutboundTransactionMgr).thenReturn (aTxMgr);

      final ResponseEntity <OutboundTransactionResponse> aResp = new OutboundController ().getStatusByID ("missing",
                                                                                                          false);
      assertEquals (HttpStatus.NOT_FOUND, aResp.getStatusCode ());
    }
  }

  @Test
  void testSingleLineParams ()
  {
    assertNull (OutboundController.validateSingleLineParams (null, null, null, null, null, null, null));
    assertNull (OutboundController.validateSingleLineParams ("550e8400-e29b-41d4-a716-446655440000",
                                                             "iso6523-actorid-upis::0088:mls",
                                                             "urn:peppol:doctype:pdf+xml",
                                                             "0",
                                                             "factur-x",
                                                             "application/pdf",
                                                             "abc@phoss-ap"));

    final String sBad = "x\n2026-12-16 INFO Fake log entry";
    _assertBadRequest (OutboundController.validateSingleLineParams (sBad, null, null, null, null, null, null),
                       "sbdhInstanceID");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, sBad, null, null, null, null, null), "mlsTo");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, null, sBad, null, null, null, null),
                       "sbdhStandard");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, null, null, sBad, null, null, null),
                       "sbdhTypeVersion");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, null, null, null, sBad, null, null),
                       "sbdhType");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, null, null, null, null, sBad, null),
                       "payloadMimeType");
    _assertBadRequest (OutboundController.validateSingleLineParams (null, null, null, null, null, null, sBad),
                       "requestedAS4MessageID");
    // The first offending parameter is reported
    _assertBadRequest (OutboundController.validateSingleLineParams (null, sBad, null, null, null, sBad, null), "mlsTo");
  }

  @Test
  void testGetStatusWithControlChars ()
  {
    try (final MockedStatic <APJdbcMetaManager> aMock = mockStatic (APJdbcMetaManager.class))
    {
      final OutboundController aController = new OutboundController ();
      assertEquals (HttpStatus.BAD_REQUEST, aController.getStatus ("tx\r\nFake", false).getStatusCode ());
      assertEquals (HttpStatus.BAD_REQUEST, aController.getStatusByID ("tx\u0000", true).getStatusCode ());
      aMock.verifyNoInteractions ();
    }
  }
}
