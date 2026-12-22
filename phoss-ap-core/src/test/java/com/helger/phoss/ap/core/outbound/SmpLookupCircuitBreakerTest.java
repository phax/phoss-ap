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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.OffsetDateTime;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.helger.config.ConfigFactory;
import com.helger.config.fallback.ConfigWithFallback;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.phase4.dynamicdiscovery.ESmpLookupErrorCode;
import com.helger.phase4.dynamicdiscovery.Phase4SMPException;
import com.helger.phase4.util.Phase4Exception;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.datetime.helper.PDTFactory;
import com.helger.phoss.ap.core.CircuitBreakerManager;
import com.helger.smpclient.exception.SMPClientSMPUnavailableException;

/**
 * Test the interaction of {@link SmpLookupFailureClassifier} and {@link CircuitBreakerManager} the
 * way {@code OutboundOrchestrator._performSmpLookup} uses them.
 *
 * @author Philip Helger
 */
public final class SmpLookupCircuitBreakerTest
{
  private static final String KEY = "smp$https://unittest.example.org";
  private static final int FAILURE_THRESHOLD = 5;

  private static final String MSG_NOT_REGISTERED = "Failed to resolve SMP endpoint (iso6523-actorid-upis::9915:test, " +
                                                   "busdox-docid-qns::doctype, cenbii-procid-ubl::process, " +
                                                   "peppol-transport-as4-v2_0) [static] - no ServiceMetadata found";

  private IConfigWithFallback m_aOldConfig;

  /**
   * Record the outcome of a single SMP lookup on the circuit breaker, exactly as
   * {@code OutboundOrchestrator._performSmpLookup} does.
   */
  private static void _recordLookupFailure (final Phase4Exception aEx)
  {
    if (SmpLookupFailureClassifier.getFailureKind (aEx).isNegativeAnswer ())
      CircuitBreakerManager.recordSuccess (KEY);
    else
      CircuitBreakerManager.recordFailure (KEY);
  }

  @Before
  public void before ()
  {
    m_aOldConfig = APConfigProvider.getConfig ();
    System.setProperty (APConfigurationProperties.CIRCUIT_BREAKER_FAILURE_THRESHOLD,
                        Integer.toString (FAILURE_THRESHOLD));
    System.setProperty (APConfigurationProperties.CIRCUIT_BREAKER_OPEN_DURATION, "1m");
    APConfigProvider.setConfig (new ConfigWithFallback (ConfigFactory.createDefaultValueProvider ()));
    CircuitBreakerManager.removeAll ();
  }

  @After
  public void after ()
  {
    CircuitBreakerManager.removeAll ();
    System.clearProperty (APConfigurationProperties.CIRCUIT_BREAKER_FAILURE_THRESHOLD);
    System.clearProperty (APConfigurationProperties.CIRCUIT_BREAKER_OPEN_DURATION);
    APConfigProvider.setConfig (m_aOldConfig);
  }

  @Test
  public void testManyNotRegisteredLookupsDoNotOpenTheCircuitBreaker ()
  {
    final Phase4SMPException aEx = (Phase4SMPException) new Phase4SMPException (ESmpLookupErrorCode.NO_SERVICE_METADATA,
                                                                                MSG_NOT_REGISTERED).setRetryFeasible (false);

    // Way more than the failure threshold
    for (int i = 0; i < FAILURE_THRESHOLD * 4; ++i)
    {
      assertTrue ("Permit " + i + " was not granted", CircuitBreakerManager.tryAcquirePermit (KEY));
      _recordLookupFailure (aEx);
    }

    // The SMP answered every single time, so it is still fully usable
    assertTrue (CircuitBreakerManager.tryAcquirePermit (KEY));
    CircuitBreakerManager.recordSuccess (KEY);
  }

  @Test
  public void testNotRegisteredLookupsDoNotConsumeRetryAttempts ()
  {
    // A negative answer is never retried against the same SMP, independent of what phase4 reports
    // as "retry feasible"
    final Phase4SMPException aEx = (Phase4SMPException) new Phase4SMPException (ESmpLookupErrorCode.NO_SERVICE_METADATA,
                                                                                MSG_NOT_REGISTERED).setRetryFeasible (false);
    assertFalse ("phase4 reports a negative answer as retry not feasible", aEx.isRetryFeasible ());
    assertTrue (SmpLookupFailureClassifier.getFailureKind (aEx).isNegativeAnswer ());
    assertFalse (SmpLookupFailureClassifier.getFailureKind (aEx).isSmpUnavailable ());
  }

  @Test
  public void testRejectedLookupKeepsTheAttemptCountAndWaitsForTheRemainingDelay ()
  {
    final Phase4SMPException aEx = (Phase4SMPException) new Phase4SMPException (ESmpLookupErrorCode.SMP_UNAVAILABLE,
                                                                                "Failed to resolve SMP endpoint (x)",
                                                                                new SMPClientSMPUnavailableException (new SocketTimeoutException ("Read timed out"))).setRetryFeasible (false);
    for (int i = 0; i < FAILURE_THRESHOLD; ++i)
    {
      assertTrue (CircuitBreakerManager.tryAcquirePermit (KEY));
      _recordLookupFailure (aEx);
    }

    // The next lookup is rejected - the SMP is not contacted at all
    assertFalse (CircuitBreakerManager.tryAcquirePermit (KEY));

    final Duration aRemainingDelay = CircuitBreakerManager.getRemainingDelay (KEY);
    assertTrue ("An open circuit breaker must have a remaining delay", aRemainingDelay.toMillis () > 0);

    // This is what OutboundOrchestrator does with the rejection - note that the attempt count is
    // not part of the calculation at all, because it is passed through unchanged
    final OffsetDateTime aNow = PDTFactory.getCurrentOffsetDateTimeUTC ();
    final OffsetDateTime aNextRetry = OutboundOrchestrator.getCircuitBreakerNextRetryDT (aNow,
                                                                                         aNow.minusMinutes (5),
                                                                                         aRemainingDelay,
                                                                                         Duration.ofMinutes (1),
                                                                                         Duration.ofHours (12));
    assertNotNull (aNextRetry);
    assertTrue ("The next retry must not be before the circuit breaker may grant a permit again",
                !aNextRetry.isBefore (aNow.plus (aRemainingDelay)));
  }

  @Test
  public void testSmpUnavailableLookupsStillOpenTheCircuitBreaker ()
  {
    final Phase4SMPException aEx = (Phase4SMPException) new Phase4SMPException (ESmpLookupErrorCode.SMP_UNAVAILABLE,
                                                                                "Failed to resolve SMP endpoint (x)",
                                                                                new SMPClientSMPUnavailableException (new SocketTimeoutException ("Read timed out"))).setRetryFeasible (false);
    assertEquals (ESmpLookupFailureKind.SMP_UNAVAILABLE, SmpLookupFailureClassifier.getFailureKind (aEx));

    for (int i = 0; i < FAILURE_THRESHOLD; ++i)
    {
      assertTrue ("Permit " + i + " was not granted", CircuitBreakerManager.tryAcquirePermit (KEY));
      _recordLookupFailure (aEx);
    }

    // Now the SMP is suspended
    assertFalse (CircuitBreakerManager.tryAcquirePermit (KEY));
  }
}
