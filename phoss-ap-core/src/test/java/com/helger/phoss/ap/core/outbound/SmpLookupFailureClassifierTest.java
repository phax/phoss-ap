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
package com.helger.phoss.ap.core.outbound;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import org.apache.hc.client5.http.HttpResponseException;
import org.junit.Test;

import com.helger.phase4.dynamicdiscovery.ESmpLookupErrorCode;
import com.helger.phase4.dynamicdiscovery.Phase4SMPException;
import com.helger.phase4.dynamicdiscovery.SMPRetryClassifier;
import com.helger.phase4.util.Phase4Exception;
import com.helger.smpclient.exception.SMPClientBadRequestException;
import com.helger.smpclient.exception.SMPClientBadResponseException;
import com.helger.smpclient.exception.SMPClientException;
import com.helger.smpclient.exception.SMPClientHttpException;
import com.helger.smpclient.exception.SMPClientNotFoundException;
import com.helger.smpclient.exception.SMPClientSMPUnavailableException;
import com.helger.smpclient.exception.SMPClientUnauthorizedException;

/**
 * Test class for class {@link SmpLookupFailureClassifier}.
 *
 * @author Philip Helger
 */
public final class SmpLookupFailureClassifierTest
{
  private static final String MSG = "Failed to resolve SMP endpoint (...)";

  private static ESmpLookupFailureKind _classify (final Phase4Exception aEx)
  {
    return SmpLookupFailureClassifier.getFailureKind (aEx);
  }

  private static Phase4SMPException _wrap (final SMPClientException aCause)
  {
    // This is exactly what the phase4 endpoint detail providers do
    return (Phase4SMPException) new Phase4SMPException (SMPRetryClassifier.getErrorCode (aCause), MSG, aCause)
                                                                                                              .setRetryFeasible (SMPRetryClassifier.isRetryFeasible (aCause));
  }

  @Test
  public void testNoServiceMetadataIsANegativeAnswer ()
  {
    final Phase4SMPException aEx = (Phase4SMPException) new Phase4SMPException (ESmpLookupErrorCode.NO_SERVICE_METADATA,
                                                                                MSG).setRetryFeasible (false);
    assertEquals (ESmpLookupFailureKind.NEGATIVE_ANSWER, _classify (aEx));
    assertTrue (_classify (aEx).isNegativeAnswer ());
    assertFalse (_classify (aEx).isSmpUnavailable ());
  }

  @Test
  public void testNoMatchingEndpointIsANegativeAnswer ()
  {
    assertEquals (ESmpLookupFailureKind.NEGATIVE_ANSWER,
                  _classify (new Phase4SMPException (ESmpLookupErrorCode.NO_MATCHING_ENDPOINT, MSG)));
  }

  @Test
  public void testHttp404IsANegativeAnswer ()
  {
    // As created by AbstractGenericSMPClient.getConvertedException for an HTTP 404
    assertEquals (ESmpLookupFailureKind.NEGATIVE_ANSWER,
                  _classify (_wrap (new SMPClientNotFoundException (new HttpResponseException (404, "Not Found")))));
  }

  @Test
  public void testMessageIsIrrelevant ()
  {
    // The message texts of phase4 before and after 4.9.0 - only the error code counts
    assertEquals (ESmpLookupFailureKind.OTHER,
                  _classify (new Phase4SMPException (ESmpLookupErrorCode.OTHER, MSG + " [static] - server error")));
    assertEquals (ESmpLookupFailureKind.OTHER,
                  _classify (new Phase4SMPException (ESmpLookupErrorCode.OTHER,
                                                     MSG + " [static] - no ServiceMetadata found")));
    assertEquals (ESmpLookupFailureKind.NEGATIVE_ANSWER,
                  _classify (new Phase4SMPException (ESmpLookupErrorCode.NO_SERVICE_METADATA, "anything")));
  }

  @Test
  public void testAllErrorCodesAreMapped ()
  {
    for (final ESmpLookupErrorCode e : ESmpLookupErrorCode.values ())
    {
      final ESmpLookupFailureKind eKind = _classify (new Phase4SMPException (e, MSG));
      assertTrue (e.name (), e.isNegativeAnswer () == eKind.isNegativeAnswer ());
      assertTrue (e.name (), (e == ESmpLookupErrorCode.SMP_UNAVAILABLE) == eKind.isSmpUnavailable ());
    }
  }

  @Test
  public void testConnectTimeoutIsSmpUnavailable ()
  {
    // org.apache.hc.client5.http.ConnectTimeoutException extends SocketTimeoutException
    final SMPClientException aCause = new SMPClientSMPUnavailableException (new SocketTimeoutException ("connect timed out"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testReadTimeoutIsSmpUnavailable ()
  {
    final SMPClientException aCause = new SMPClientSMPUnavailableException (new SocketTimeoutException ("Read timed out"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testConnectionRefusedIsSmpUnavailable ()
  {
    // org.apache.hc.client5.http.HttpHostConnectException extends ConnectException
    final SMPClientException aCause = new SMPClientSMPUnavailableException (new ConnectException ("Connection refused"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testUnknownHostIsSmpUnavailable ()
  {
    final SMPClientException aCause = new SMPClientSMPUnavailableException (new UnknownHostException ("smp.example.org"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testHttp5xxIsSmpUnavailable ()
  {
    final SMPClientException aCause = new SMPClientHttpException (503,
                                                                  "Error thrown with HTTP status code 503",
                                                                  new HttpResponseException (503,
                                                                                             "Service Unavailable"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testInvalidXmlOrSignatureIsSmpUnavailable ()
  {
    final SMPClientException aCause = new SMPClientBadResponseException ("Failed to parse the SMP response",
                                                                         new IOException ("Malformed XML"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testGenericIoProblemIsSmpUnavailable ()
  {
    // The generic fallback of AbstractGenericSMPClient.getConvertedException
    final SMPClientException aCause = new SMPClientException ("Unknown error thrown by SMP server (broken pipe)",
                                                              new IOException ("broken pipe"));
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, _classify (_wrap (aCause)));
  }

  @Test
  public void testHttp4xxIsOther ()
  {
    final SMPClientException aBadRequest = new SMPClientBadRequestException (new HttpResponseException (400,
                                                                                                        "Bad Request"));
    assertEquals (ESmpLookupFailureKind.OTHER, _classify (_wrap (aBadRequest)));

    final SMPClientException aUnauthorized = new SMPClientUnauthorizedException (new HttpResponseException (403,
                                                                                                            "Forbidden"));
    assertEquals (ESmpLookupFailureKind.OTHER, _classify (_wrap (aUnauthorized)));
  }

  @Test
  public void testUnrelatedPhase4ExceptionIsOther ()
  {
    // E.g. from AS4EndpointDetailProviderPeppol.getReceiverAPCertificate
    assertEquals (ESmpLookupFailureKind.OTHER,
                  _classify (new Phase4Exception ("Failed to extract AP certificate from SMP endpoint: null")));
    // E.g. identifier or certificate mismatch
    assertEquals (ESmpLookupFailureKind.OTHER,
                  _classify (_wrap (new SMPClientException ("The SMP response contained the participant identifier ..."))));
  }
}
