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

import org.jspecify.annotations.NonNull;

import com.helger.phase4.dynamicdiscovery.Phase4SMPException;
import com.helger.phase4.util.Phase4Exception;

/**
 * Classifies a {@link Phase4Exception} thrown by an SMP lookup, so that only failures of the SMP
 * infrastructure are counted by the SMP circuit breaker. A "not registered" answer is a valid
 * answer of a perfectly healthy SMP - counting it as a failure suspends a large SMP for all of its
 * participants after a handful of lookups for unregistered receivers.
 * <p>
 * The classification is solely based on {@link Phase4SMPException#getErrorCode()} and never on the
 * exception message, because phase4 may change the message in any release (see #158).
 * </p>
 *
 * @author Philip Helger
 * @since 0.13.0
 */
final class SmpLookupFailureClassifier
{
  private SmpLookupFailureClassifier ()
  {}

  /**
   * Classify the provided SMP lookup exception.
   *
   * @param aEx
   *        The exception thrown by the SMP lookup. May not be <code>null</code>.
   * @return The failure kind. Never <code>null</code>.
   */
  @NonNull
  public static ESmpLookupFailureKind getFailureKind (@NonNull final Phase4Exception aEx)
  {
    // Any other Phase4Exception, e.g. if the AP certificate cannot be extracted from the endpoint
    if (!(aEx instanceof final Phase4SMPException aSmpEx))
      return ESmpLookupFailureKind.OTHER;

    return switch (aSmpEx.getErrorCode ())
    {
      case NO_SERVICE_METADATA, NO_MATCHING_ENDPOINT -> ESmpLookupFailureKind.NEGATIVE_ANSWER;
      case SMP_UNAVAILABLE -> ESmpLookupFailureKind.SMP_UNAVAILABLE;
      case OTHER -> ESmpLookupFailureKind.OTHER;
    };
  }
}
