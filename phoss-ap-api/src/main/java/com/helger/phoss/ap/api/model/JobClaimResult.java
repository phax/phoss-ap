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
package com.helger.phoss.ap.api.model;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.annotation.Nonempty;
import com.helger.annotation.concurrent.Immutable;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.state.ISuccessIndicator;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.phoss.ap.api.codelist.EJobClaimStatus;

/**
 * Immutable result of trying to claim a job for a period. Exactly one of the following applies:
 * <ul>
 * <li>the claim was won - {@link #isSuccess()} and {@link #getClaimToken()} is set</li>
 * <li>the job is already done for the period - {@link #isAlreadyDone()}</li>
 * <li>another run holds an active claim - {@link #isInProgress()}</li>
 * <li>the claim could not be determined because of a technical error - {@link #isError()}</li>
 * </ul>
 *
 * @author Philip Helger
 * @since 0.15.0
 */
@Immutable
public final class JobClaimResult implements ISuccessIndicator
{
  private static final JobClaimResult ALREADY_DONE = new JobClaimResult (null, EJobClaimStatus.DONE);
  private static final JobClaimResult IN_PROGRESS = new JobClaimResult (null, EJobClaimStatus.CLAIMED);
  private static final JobClaimResult ERROR = new JobClaimResult (null, null);

  private final String m_sClaimToken;
  private final EJobClaimStatus m_eBlockingStatus;

  private JobClaimResult (@Nullable final String sClaimToken, @Nullable final EJobClaimStatus eBlockingStatus)
  {
    m_sClaimToken = sClaimToken;
    m_eBlockingStatus = eBlockingStatus;
  }

  /**
   * @return <code>true</code> if the claim was won by the caller. In that case
   *         {@link #getClaimToken()} is set.
   */
  public boolean isSuccess ()
  {
    return m_sClaimToken != null;
  }

  /**
   * @return <code>true</code> if the job is already done for the period and was therefore not
   *         claimed.
   */
  public boolean isAlreadyDone ()
  {
    return m_sClaimToken == null && m_eBlockingStatus == EJobClaimStatus.DONE;
  }

  /**
   * @return <code>true</code> if another run holds an active claim for the period.
   */
  public boolean isInProgress ()
  {
    return m_sClaimToken == null && m_eBlockingStatus == EJobClaimStatus.CLAIMED;
  }

  /**
   * @return <code>true</code> if the claim could not be determined because of a technical error
   *         (e.g. the database is not reachable).
   */
  public boolean isError ()
  {
    return m_sClaimToken == null && m_eBlockingStatus == null;
  }

  /**
   * @return The token of the won claim, that must be used to finish the claim. Only set if
   *         {@link #isSuccess()} is <code>true</code>.
   */
  @Nullable
  public String getClaimToken ()
  {
    return m_sClaimToken;
  }

  /** {@inheritDoc} */
  @Override
  public String toString ()
  {
    return new ToStringGenerator (null).appendIfNotNull ("ClaimToken", m_sClaimToken)
                                       .appendIfNotNull ("BlockingStatus", m_eBlockingStatus)
                                       .getToString ();
  }

  /**
   * Create a result stating that the claim was won.
   *
   * @param sClaimToken
   *        The token of the claim. May neither be <code>null</code> nor empty.
   * @return Never <code>null</code>.
   */
  @NonNull
  public static JobClaimResult claimed (@NonNull @Nonempty final String sClaimToken)
  {
    ValueEnforcer.notEmpty (sClaimToken, "ClaimToken");
    return new JobClaimResult (sClaimToken, null);
  }

  /**
   * @return A result stating that the job is already done for the period. Never <code>null</code>.
   */
  @NonNull
  public static JobClaimResult alreadyDone ()
  {
    return ALREADY_DONE;
  }

  /**
   * @return A result stating that another run holds an active claim for the period. Never
   *         <code>null</code>.
   */
  @NonNull
  public static JobClaimResult inProgress ()
  {
    return IN_PROGRESS;
  }

  /**
   * @return A result stating that the claim could not be determined because of a technical error.
   *         Never <code>null</code>.
   */
  @NonNull
  public static JobClaimResult error ()
  {
    return ERROR;
  }
}
