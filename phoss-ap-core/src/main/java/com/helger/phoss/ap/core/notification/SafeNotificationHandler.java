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
package com.helger.phoss.ap.core.notification;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.YearMonth;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.MlsOutcome;
import com.helger.phoss.ap.api.model.VerifierResult;
import com.helger.phoss.ap.api.spi.IAPNotificationHandlerSPI;

/**
 * This is a wrapper class around another {@link IAPNotificationHandlerSPI} implementation that
 * wraps all exceptions and logs them accordingly. <br>
 * Note: this class is manually instantiated to wrap SPI loaded instances.
 *
 * @author Philip Helger
 */
public final class SafeNotificationHandler implements IAPNotificationHandlerSPI
{
  private static final Logger LOGGER = LoggerFactory.getLogger (SafeNotificationHandler.class);

  private final IAPNotificationHandlerSPI m_aHdl;

  /**
   * Constructor wrapping an existing notification handler with exception safety.
   *
   * @param aHdl
   *        The notification handler to wrap. May not be <code>null</code>.
   */
  public SafeNotificationHandler (@NonNull final IAPNotificationHandlerSPI aHdl)
  {
    ValueEnforcer.notNull (aHdl, "Handler");
    m_aHdl = aHdl;
  }

  /** {@inheritDoc} */
  public void onInboundVerificationRejection (@NonNull final String sTransactionID,
                                              @NonNull final String sSbdhInstanceID,
                                              @Nullable final String sErrorDetails,
                                              @NonNull final MlsOutcome aMlsOutcome)
  {
    try
    {
      m_aHdl.onInboundVerificationRejection (sTransactionID, sSbdhInstanceID, sErrorDetails, aMlsOutcome);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundVerificationRejection on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundVerificationDeferred (@NonNull final String sTransactionID,
                                             @NonNull final String sSbdhInstanceID,
                                             @NonNull final String sVerifierName,
                                             @NonNull final OffsetDateTime aNextRetryDT,
                                             @Nullable final String sErrorDetails)
  {
    try
    {
      m_aHdl.onInboundVerificationDeferred (sTransactionID,
                                            sSbdhInstanceID,
                                            sVerifierName,
                                            aNextRetryDT,
                                            sErrorDetails);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundVerificationDeferred on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onOutboundVerificationRejection (@NonNull final String sSbdhInstanceID,
                                               @NonNull final VerifierResult aVerifierResult)
  {
    try
    {
      m_aHdl.onOutboundVerificationRejection (sSbdhInstanceID, aVerifierResult);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onOutboundVerificationRejection on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundDuplicateRejected (@NonNull final String sSenderID,
                                          @NonNull final String sReceiverID,
                                          @NonNull final String sDocTypeID,
                                          @NonNull final String sProcessID,
                                          @Nullable final String sSenderProviderID,
                                          @Nullable final String sAS4MessageID,
                                          @NonNull final String sSbdhInstanceID,
                                          final boolean bIsDuplicateAS4,
                                          final boolean bIsDuplicateSBDH,
                                          @NonNull final String sErrorDetails)
  {
    try
    {
      m_aHdl.onInboundDuplicateRejected (sSenderID,
                                         sReceiverID,
                                         sDocTypeID,
                                         sProcessID,
                                         sSenderProviderID,
                                         sAS4MessageID,
                                         sSbdhInstanceID,
                                         bIsDuplicateAS4,
                                         bIsDuplicateSBDH,
                                         sErrorDetails);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundDuplicateRejected on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundReceiverNotServiced (@NonNull final String sSenderID,
                                            @NonNull final String sReceiverID,
                                            @NonNull final String sDocTypeID,
                                            @NonNull final String sProcessID,
                                            @NonNull final String sSbdhInstanceID)
  {
    try
    {
      m_aHdl.onInboundReceiverNotServiced (sSenderID, sReceiverID, sDocTypeID, sProcessID, sSbdhInstanceID);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundReceiverNotServiced on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundMLSCorrelationError (@NonNull final String sTransactionID,
                                            @NonNull final String sReferencedSbdhInstanceID,
                                            @NonNull final EPeppolMLSResponseCode eMlsResponseCode)
  {
    try
    {
      m_aHdl.onInboundMLSCorrelationError (sTransactionID, sReferencedSbdhInstanceID, eMlsResponseCode);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundMLSCorrelationError on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onSpecialMlsToNotReachable (@NonNull final String sOutboundTransactionID,
                                          @NonNull final String sReferencedSbdhInstanceID,
                                          @NonNull final String sAttemptedMlsToParticipantID,
                                          @NonNull final String sFallbackDefaultSpidParticipantID)
  {
    try
    {
      m_aHdl.onSpecialMlsToNotReachable (sOutboundTransactionID,
                                         sReferencedSbdhInstanceID,
                                         sAttemptedMlsToParticipantID,
                                         sFallbackDefaultSpidParticipantID);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onSpecialMlsToNotReachable on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundForwardingError (@NonNull final String sTransactionID, final boolean bIsRetry)
  {
    try
    {
      m_aHdl.onInboundForwardingError (sTransactionID, bIsRetry);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onInboundForwardingError on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onInboundPermanentForwardingFailure (@NonNull final String sTransactionID,
                                                   @NonNull final String sSbdhInstanceID,
                                                   @Nullable final String sErrorDetails)
  {
    try
    {
      m_aHdl.onInboundPermanentForwardingFailure (sTransactionID, sSbdhInstanceID, sErrorDetails);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onPermanentForwardingFailure on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onOutboundPermanentSendingFailure (@NonNull final IOutboundTransaction aTransaction,
                                                 @Nullable final String sErrorDetails)
  {
    try
    {
      m_aHdl.onOutboundPermanentSendingFailure (aTransaction, sErrorDetails);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onPermanentSendingFailure on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onOutboundMlsMissing (@NonNull final IOutboundTransaction aTransaction, @NonNull final Duration aTimeout)
  {
    try
    {
      m_aHdl.onOutboundMlsMissing (aTransaction, aTimeout);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onOutboundMlsMissing on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onPeppolReportingTSRFailure (@NonNull final YearMonth aYearMonth)
  {
    try
    {
      m_aHdl.onPeppolReportingTSRFailure (aYearMonth);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onPeppolReportingTSRFailure on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onPeppolReportingEUSRFailure (@NonNull final YearMonth aYearMonth)
  {
    try
    {
      m_aHdl.onPeppolReportingEUSRFailure (aYearMonth);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onPeppolReportingEUSRFailure on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  public void onUnexpectedException (@NonNull final String sContext,
                                     @NonNull final String sMessage,
                                     @NonNull final Exception aException)
  {
    try
    {
      m_aHdl.onUnexpectedException (sContext, sMessage, aException);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Internal error invoking onUnexpectedException on " + m_aHdl, ex);
    }
  }

  /** {@inheritDoc} */
  @Override
  public String toString ()
  {
    return new ToStringGenerator (null).append ("Handler", m_aHdl).getToString ();
  }
}
