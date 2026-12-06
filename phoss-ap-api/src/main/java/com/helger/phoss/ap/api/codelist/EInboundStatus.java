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
package com.helger.phoss.ap.api.codelist;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.annotation.Nonempty;
import com.helger.base.id.IHasID;
import com.helger.base.lang.EnumHelper;

/**
 * Lifecycle status of an inbound transaction.
 *
 * @author Philip Helger
 */
public enum EInboundStatus implements IHasID <String>
{
  /** Received via AS4 and stored in DB, awaiting processing. */
  RECEIVED ("received"),
  /**
   * Failed optional verification &mdash; no forwarding attempt will be made.
   */
  REJECTED ("rejected"),
  /**
   * A document verifier was unavailable and the verification was deferred &mdash; scheduled for
   * re-verification.
   *
   * @since 0.12.0
   */
  VERIFICATION_DEFERRED ("verification_deferred"),
  /** Forwarding to Receiver Backend (C3) is currently in progress. */
  FORWARDING ("forwarding"),
  /** Successfully forwarded to Receiver Backend (C3). */
  FORWARDED ("forwarded"),
  /** Last forwarding attempt failed &mdash; scheduled for retry. */
  FORWARD_FAILED ("forward_failed"),
  /**
   * The transaction was found in {@link #FORWARDING} and may have been left behind by an instance
   * that stopped unexpectedly &mdash; it is forwarded again once the recovery grace period has
   * passed, unless the instance processing it finishes it before.
   *
   * @since 0.14.0
   */
  RECOVERING ("recovering"),
  /**
   * The transaction was found in {@link #RECEIVED} and may have been left behind by an instance that
   * stopped unexpectedly &mdash; its processing is resumed (verification, MLS correlation and
   * forwarding) once the received recovery grace period has passed, unless the instance processing
   * it finishes it before.
   *
   * @since 0.14.0
   */
  RECEIVE_RECOVERING ("receive_recovering"),
  /** Max retries exhausted &mdash; no further attempts. */
  PERMANENTLY_FAILED ("permanently_failed"),
  /**
   * Deliberately not forwarded to the Receiver Backend by the primary forwarder &mdash; a received
   * MLS that could not be correlated, while <code>forwarding.mls.skip-uncorrelated</code> is
   * enabled.
   *
   * @since 0.14.0
   */
  NOT_FORWARDED ("not_forwarded");

  private final String m_sID;

  EInboundStatus (@NonNull @Nonempty final String sID)
  {
    m_sID = sID;
  }

  /** {@inheritDoc} */
  @NonNull
  @Nonempty
  public String getID ()
  {
    return m_sID;
  }

  /**
   * @return <code>true</code> if this status represents a terminal state where no further
   *         processing will occur.
   */
  public boolean isFinalState ()
  {
    return this == REJECTED || this == FORWARDED || this == PERMANENTLY_FAILED || this == NOT_FORWARDED;
  }

  /**
   * @return <code>true</code> if this status represents a terminal state that was reached because
   *         the transaction failed ({@link #REJECTED} or {@link #PERMANENTLY_FAILED}). Such a
   *         transaction is archived after it was closed by an operator or after the configured
   *         delay.
   * @since 0.15.0
   */
  public boolean isFailedFinalState ()
  {
    return this == REJECTED || this == PERMANENTLY_FAILED;
  }

  /**
   * Find the enum constant matching the given ID.
   *
   * @param sID
   *        The ID to look up. May be <code>null</code>.
   * @return The matching enum constant, or <code>null</code> if not found.
   */
  @Nullable
  public static EInboundStatus getFromIDOrNull (@Nullable final String sID)
  {
    return EnumHelper.getFromIDOrNull (EInboundStatus.class, sID);
  }
}
