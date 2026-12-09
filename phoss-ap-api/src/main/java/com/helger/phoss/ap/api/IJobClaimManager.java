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

import org.jspecify.annotations.NonNull;

import com.helger.annotation.Nonempty;
import com.helger.base.state.ESuccess;
import com.helger.phoss.ap.api.model.JobClaimResult;

/**
 * Manager for job claims. A job claim makes sure that a job, that must run only once per period
 * (e.g. the monthly Peppol Reporting), is executed by only one instance of a multi-instance setup.
 * A claim is identified by the job key and the period key, and the winner of a claim is identified
 * by a random claim token.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public interface IJobClaimManager
{
  /**
   * Try to claim a job for a period. The claim is won if
   * <ul>
   * <li>there is no claim for the job and period yet, or</li>
   * <li>the previous run failed, or</li>
   * <li>the lease of the previous claim expired (e.g. the instance stopped during the run), or</li>
   * <li>the job is already done for the period and <code>bClaimIfDone</code> is
   * <code>true</code>.</li>
   * </ul>
   * A claim with an active lease is never taken over.
   *
   * @param sJobKey
   *        The job key. May neither be <code>null</code> nor empty.
   * @param sPeriodKey
   *        The period key. May neither be <code>null</code> nor empty.
   * @param aLeaseDuration
   *        The duration of the lease of a won claim. After that time, another run may take over the
   *        claim. Must be positive.
   * @param bClaimIfDone
   *        <code>true</code> to claim the job again even if it is already done for the period.
   * @return The claim result. Never <code>null</code>.
   */
  @NonNull
  JobClaimResult tryClaim (@NonNull @Nonempty String sJobKey,
                           @NonNull @Nonempty String sPeriodKey,
                           @NonNull Duration aLeaseDuration,
                           boolean bClaimIfDone);

  /**
   * Mark a won claim as successfully finished.
   *
   * @param sJobKey
   *        The job key. May neither be <code>null</code> nor empty.
   * @param sPeriodKey
   *        The period key. May neither be <code>null</code> nor empty.
   * @param sClaimToken
   *        The token of the won claim. May neither be <code>null</code> nor empty.
   * @return {@link ESuccess#SUCCESS} if the claim was updated, {@link ESuccess#FAILURE} if the claim
   *         was taken over by another run in the meantime or the update failed.
   */
  @NonNull
  ESuccess markDone (@NonNull @Nonempty String sJobKey,
                     @NonNull @Nonempty String sPeriodKey,
                     @NonNull @Nonempty String sClaimToken);

  /**
   * Mark a won claim as failed, so that it can be claimed again.
   *
   * @param sJobKey
   *        The job key. May neither be <code>null</code> nor empty.
   * @param sPeriodKey
   *        The period key. May neither be <code>null</code> nor empty.
   * @param sClaimToken
   *        The token of the won claim. May neither be <code>null</code> nor empty.
   * @return {@link ESuccess#SUCCESS} if the claim was updated, {@link ESuccess#FAILURE} if the claim
   *         was taken over by another run in the meantime or the update failed.
   */
  @NonNull
  ESuccess markFailed (@NonNull @Nonempty String sJobKey,
                       @NonNull @Nonempty String sPeriodKey,
                       @NonNull @Nonempty String sClaimToken);
}
