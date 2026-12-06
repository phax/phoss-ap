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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.OffsetDateTime;

import org.junit.Test;

import com.helger.datetime.helper.PDTFactory;
import com.helger.phoss.ap.api.codelist.ETransactionType;

/**
 * Test class for
 * {@link OutboundOrchestrator#isRetryExhausted(ETransactionType, int, int, OffsetDateTime, OffsetDateTime, Duration)}.
 *
 * @author Philip Helger
 */
public final class OutboundOrchestratorRetryExhaustedTest
{
  private static final int MAX_ATTEMPTS = 3;
  private static final Duration MLS_MAX_DURATION = Duration.ofHours (24);

  private static final OffsetDateTime NOW = PDTFactory.getCurrentOffsetDateTimeUTC ();

  private static boolean _isRetryExhausted (final ETransactionType eTransactionType,
                                            final int nNewAttemptCount,
                                            final OffsetDateTime aCreatedDT)
  {
    return OutboundOrchestrator.isRetryExhausted (eTransactionType,
                                                  nNewAttemptCount,
                                                  MAX_ATTEMPTS,
                                                  NOW,
                                                  aCreatedDT,
                                                  MLS_MAX_DURATION);
  }

  @Test
  public void testBusinessDocumentIsLimitedByTheAttemptCount ()
  {
    assertFalse (_isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT, MAX_ATTEMPTS - 1, NOW.minusMinutes (5)));
    assertTrue (_isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT, MAX_ATTEMPTS, NOW.minusMinutes (10)));
    assertTrue (_isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT, MAX_ATTEMPTS + 1, NOW.minusMinutes (20)));

    // The age does not matter for a business document
    final OffsetDateTime aOld = NOW.minus (MLS_MAX_DURATION).minusHours (1);
    assertFalse (_isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT, MAX_ATTEMPTS - 1, aOld));
    assertTrue (_isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT, MAX_ATTEMPTS, aOld));
  }

  @Test
  public void testMlsResponseIsNotLimitedByTheAttemptCount ()
  {
    // PNP Rule MLS-4: an MLS that could not be sent should be queued and retried
    assertFalse ("An MLS must be retried after the maximum number of attempts was reached",
                 _isRetryExhausted (ETransactionType.MLS_RESPONSE, MAX_ATTEMPTS, NOW.minusMinutes (10)));
    assertFalse (_isRetryExhausted (ETransactionType.MLS_RESPONSE, MAX_ATTEMPTS * 5, NOW.minusHours (12)));
  }

  @Test
  public void testSingleAttempt ()
  {
    // With a single attempt, the first recoverable failure ends a business document, but not an
    // MLS
    assertTrue (OutboundOrchestrator.isRetryExhausted (ETransactionType.BUSINESS_DOCUMENT,
                                                       1,
                                                       1,
                                                       NOW,
                                                       NOW,
                                                       MLS_MAX_DURATION));
    assertFalse (OutboundOrchestrator.isRetryExhausted (ETransactionType.MLS_RESPONSE,
                                                        1,
                                                        1,
                                                        NOW,
                                                        NOW,
                                                        MLS_MAX_DURATION));
  }

  @Test
  public void testMlsResponseWithManyAttemptsAroundTheMaximumAge ()
  {
    // An MLS receiver that stays unreachable fails on every attempt, so the attempt count grows
    // with every hourly retry
    assertFalse (_isRetryExhausted (ETransactionType.MLS_RESPONSE, 25, NOW.minus (MLS_MAX_DURATION).plusHours (1)));
    assertTrue (_isRetryExhausted (ETransactionType.MLS_RESPONSE, 30, NOW.minus (MLS_MAX_DURATION).minusHours (1)));
  }

  @Test
  public void testAnMlsResponseWithUnknownCreationDateIsRetried ()
  {
    assertFalse (_isRetryExhausted (ETransactionType.MLS_RESPONSE, MAX_ATTEMPTS, null));
  }

  @Test
  public void testAnOldMlsResponseIsLimitedByTheAttemptCount ()
  {
    // Exactly at the limit it is still retried
    assertFalse (_isRetryExhausted (ETransactionType.MLS_RESPONSE, MAX_ATTEMPTS, NOW.minus (MLS_MAX_DURATION)));

    // One second later the regular attempt counting takes over again
    assertTrue (_isRetryExhausted (ETransactionType.MLS_RESPONSE,
                                   MAX_ATTEMPTS,
                                   NOW.minus (MLS_MAX_DURATION).minusSeconds (1)));

    // An old MLS still gets the regular number of attempts
    assertFalse (_isRetryExhausted (ETransactionType.MLS_RESPONSE,
                                    MAX_ATTEMPTS - 1,
                                    NOW.minus (MLS_MAX_DURATION).minusHours (1)));
  }
}
