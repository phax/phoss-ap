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
package com.helger.phoss.ap.api;

import java.time.Duration;
import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;

import com.helger.annotation.Nonempty;
import com.helger.annotation.Nonnegative;
import com.helger.base.state.ESuccess;
import com.helger.phoss.ap.api.model.ClaimResult;

/**
 * Manager for claims. A claim makes sure that a piece of work, that must be done only once, is done
 * by only one instance of a multi-instance setup. A claim is identified by the claim type (the kind
 * of work, e.g. the Peppol Reporting) and the claim key (the item within that type, e.g. the
 * reporting period or the SBDH Instance Identifier of a received document). The winner of a claim is
 * identified by a random claim token.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public interface IClaimManager
{
  /**
   * Try to claim an item. The claim is won if
   * <ul>
   * <li>there is no claim for the item yet, or</li>
   * <li>the previous run failed, or</li>
   * <li>the lease of the previous claim expired (e.g. the instance stopped during the run), or</li>
   * <li>the item is already done and <code>bClaimIfDone</code> is <code>true</code>.</li>
   * </ul>
   * A claim with an active lease is never taken over.
   *
   * @param sClaimType
   *        The claim type. May neither be <code>null</code> nor empty.
   * @param sClaimKey
   *        The claim key within the claim type. May neither be <code>null</code> nor empty.
   * @param aLeaseDuration
   *        The duration of the lease of a won claim. After that time, another run may take over the
   *        claim. Must be positive.
   * @param bClaimIfDone
   *        <code>true</code> to claim the item again even if it is already done.
   * @return The claim result. Never <code>null</code>.
   */
  @NonNull
  ClaimResult tryClaim (@NonNull @Nonempty String sClaimType,
                        @NonNull @Nonempty String sClaimKey,
                        @NonNull Duration aLeaseDuration,
                        boolean bClaimIfDone);

  /**
   * Mark a won claim as successfully finished.
   *
   * @param sClaimType
   *        The claim type. May neither be <code>null</code> nor empty.
   * @param sClaimKey
   *        The claim key within the claim type. May neither be <code>null</code> nor empty.
   * @param sClaimToken
   *        The token of the won claim. May neither be <code>null</code> nor empty.
   * @return {@link ESuccess#SUCCESS} if the claim was updated, {@link ESuccess#FAILURE} if the claim
   *         was taken over by another run in the meantime or the update failed.
   */
  @NonNull
  ESuccess markDone (@NonNull @Nonempty String sClaimType,
                     @NonNull @Nonempty String sClaimKey,
                     @NonNull @Nonempty String sClaimToken);

  /**
   * Mark a won claim as failed, so that it can be claimed again.
   *
   * @param sClaimType
   *        The claim type. May neither be <code>null</code> nor empty.
   * @param sClaimKey
   *        The claim key within the claim type. May neither be <code>null</code> nor empty.
   * @param sClaimToken
   *        The token of the won claim. May neither be <code>null</code> nor empty.
   * @return {@link ESuccess#SUCCESS} if the claim was updated, {@link ESuccess#FAILURE} if the claim
   *         was taken over by another run in the meantime or the update failed.
   */
  @NonNull
  ESuccess markFailed (@NonNull @Nonempty String sClaimType,
                       @NonNull @Nonempty String sClaimKey,
                       @NonNull @Nonempty String sClaimToken);

  /**
   * Delete all claims of one claim type that were claimed before the provided date time,
   * independent of their status. A claim that is still running after that long has an expired
   * lease anyway.
   *
   * @param sClaimType
   *        The claim type. May neither be <code>null</code> nor empty.
   * @param aClaimedBefore
   *        Claims with a claim date time before this date time are deleted. May not be
   *        <code>null</code>.
   * @return The number of deleted claims. Always &ge; 0.
   */
  @Nonnegative
  long deleteAllClaimedBefore (@NonNull @Nonempty String sClaimType, @NonNull OffsetDateTime aClaimedBefore);
}
