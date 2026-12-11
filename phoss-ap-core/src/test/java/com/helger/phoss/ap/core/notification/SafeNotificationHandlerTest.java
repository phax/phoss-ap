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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.MlsOutcome;
import com.helger.phoss.ap.api.model.MlsOutcomeIssue;
import com.helger.phoss.ap.api.model.VerificationOutcome;
import com.helger.phoss.ap.api.model.VerifierResult;
import com.helger.phoss.ap.api.spi.IAPNotificationHandlerSPI;

/**
 * Test class for {@link SafeNotificationHandler}.
 *
 * @author Philip Helger
 */
public final class SafeNotificationHandlerTest
{
  /**
   * A counting notification handler that records how many times each method was called.
   */
  private static final class CountingHandler implements IAPNotificationHandlerSPI
  {
    final AtomicInteger m_aInboundVerificationRejectionCount = new AtomicInteger (0);
    final AtomicInteger m_aInboundVerificationDeferredCount = new AtomicInteger (0);
    final AtomicInteger m_aOutboundVerificationRejectionCount = new AtomicInteger (0);
    final AtomicInteger m_aInboundDuplicateRejectedCount = new AtomicInteger (0);
    final AtomicReference <String> m_aInboundDuplicateRejectedSenderProviderID = new AtomicReference <> ();
    final AtomicInteger m_aInboundReceiverNotServicedCount = new AtomicInteger (0);
    final AtomicInteger m_aInboundMLSCorrelationErrorCount = new AtomicInteger (0);
    final AtomicInteger m_aSpecialMlsToNotReachableCount = new AtomicInteger (0);
    final AtomicInteger m_aInboundForwardingErrorCount = new AtomicInteger (0);
    final AtomicInteger m_aInboundPermanentForwardingFailureCount = new AtomicInteger (0);
    final AtomicInteger m_aOutboundPermanentSendingFailureCount = new AtomicInteger (0);
    final AtomicInteger m_aOutboundMlsMissingCount = new AtomicInteger (0);
    final AtomicInteger m_aPeppolReportingTSRFailureCount = new AtomicInteger (0);
    final AtomicInteger m_aPeppolReportingEUSRFailureCount = new AtomicInteger (0);
    final AtomicInteger m_aUnexpectedExceptionCount = new AtomicInteger (0);

    public void onInboundVerificationRejection (@NonNull final String sTransactionID,
                                                @NonNull final String sSbdhInstanceID,
                                                @Nullable final String sErrorDetails,
                                                @NonNull final MlsOutcome aMlsOutcome)
    {
      m_aInboundVerificationRejectionCount.incrementAndGet ();
    }

    public void onInboundVerificationDeferred (@NonNull final String sTransactionID,
                                               @NonNull final String sSbdhInstanceID,
                                               @NonNull final String sVerifierName,
                                               @NonNull final OffsetDateTime aNextRetryDT,
                                               @Nullable final String sErrorDetails)
    {
      m_aInboundVerificationDeferredCount.incrementAndGet ();
    }

    public void onOutboundVerificationRejection (@NonNull final String sSbdhInstanceID,
                                                 @NonNull final VerifierResult aVerifierResult)
    {
      m_aOutboundVerificationRejectionCount.incrementAndGet ();
    }

    @Override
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
      m_aInboundDuplicateRejectedCount.incrementAndGet ();
      m_aInboundDuplicateRejectedSenderProviderID.set (sSenderProviderID);
    }

    public void onInboundReceiverNotServiced (@NonNull final String sSenderID,
                                              @NonNull final String sReceiverID,
                                              @NonNull final String sDocTypeID,
                                              @NonNull final String sProcessID,
                                              @NonNull final String sSbdhInstanceID)
    {
      m_aInboundReceiverNotServicedCount.incrementAndGet ();
    }

    public void onInboundMLSCorrelationError (@NonNull final String sTransactionID,
                                              @NonNull final String sReferencedSbdhInstanceID,
                                              @NonNull final EPeppolMLSResponseCode eMlsResponseCode)
    {
      m_aInboundMLSCorrelationErrorCount.incrementAndGet ();
    }

    public void onSpecialMlsToNotReachable (@NonNull final String sOutboundTransactionID,
                                            @NonNull final String sReferencedSbdhInstanceID,
                                            @NonNull final String sAttemptedMlsToParticipantID,
                                            @NonNull final String sFallbackDefaultSpidParticipantID)
    {
      m_aSpecialMlsToNotReachableCount.incrementAndGet ();
    }

    public void onInboundForwardingError (@NonNull final String sTransactionID, final boolean bIsRetry)
    {
      m_aInboundForwardingErrorCount.incrementAndGet ();
    }

    public void onInboundPermanentForwardingFailure (@NonNull final String sTransactionID,
                                                     @NonNull final String sSbdhInstanceID,
                                                     @Nullable final String sErrorDetails)
    {
      m_aInboundPermanentForwardingFailureCount.incrementAndGet ();
    }

    public void onOutboundPermanentSendingFailure (@NonNull final IOutboundTransaction aTransaction,
                                                   @Nullable final String sErrorDetails)
    {
      m_aOutboundPermanentSendingFailureCount.incrementAndGet ();
    }

    public void onOutboundMlsMissing (@NonNull final IOutboundTransaction aTransaction,
                                      @NonNull final Duration aTimeout)
    {
      m_aOutboundMlsMissingCount.incrementAndGet ();
    }

    public void onPeppolReportingTSRFailure (@NonNull final YearMonth aYearMonth)
    {
      m_aPeppolReportingTSRFailureCount.incrementAndGet ();
    }

    public void onPeppolReportingEUSRFailure (@NonNull final YearMonth aYearMonth)
    {
      m_aPeppolReportingEUSRFailureCount.incrementAndGet ();
    }

    public void onUnexpectedException (@NonNull final String sContext,
                                       @NonNull final String sMessage,
                                       @NonNull final Exception aException)
    {
      m_aUnexpectedExceptionCount.incrementAndGet ();
    }
  }

  @NonNull
  private static MlsOutcome _rejectionOutcome ()
  {
    return MlsOutcome.rejection ("Document verification failed",
                                 MlsOutcomeIssue.businessRuleViolation ("/Invoice", "BR-1 failed"));
  }

  /**
   * A handler that throws IllegalStateException from every method.
   */
  private static final class ThrowingHandler implements IAPNotificationHandlerSPI
  {
    public void onInboundVerificationRejection (@NonNull final String sTransactionID,
                                                @NonNull final String sSbdhInstanceID,
                                                @Nullable final String sErrorDetails,
                                                @NonNull final MlsOutcome aMlsOutcome)
    {
      throw new IllegalStateException ("test-onInboundVerificationRejection");
    }

    public void onInboundVerificationDeferred (@NonNull final String sTransactionID,
                                               @NonNull final String sSbdhInstanceID,
                                               @NonNull final String sVerifierName,
                                               @NonNull final OffsetDateTime aNextRetryDT,
                                               @Nullable final String sErrorDetails)
    {
      throw new IllegalStateException ("test-onInboundVerificationDeferred");
    }

    public void onOutboundVerificationRejection (@NonNull final String sSbdhInstanceID,
                                                 @NonNull final VerifierResult aVerifierResult)
    {
      throw new IllegalStateException ("test-onOutboundVerificationRejection");
    }

    @Override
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
      throw new IllegalStateException ("test-onInboundDuplicateRejected");
    }

    public void onInboundReceiverNotServiced (@NonNull final String sSenderID,
                                              @NonNull final String sReceiverID,
                                              @NonNull final String sDocTypeID,
                                              @NonNull final String sProcessID,
                                              @NonNull final String sSbdhInstanceID)
    {
      throw new IllegalStateException ("test-onInboundReceiverNotServiced");
    }

    public void onInboundMLSCorrelationError (@NonNull final String sTransactionID,
                                              @NonNull final String sReferencedSbdhInstanceID,
                                              @NonNull final EPeppolMLSResponseCode eMlsResponseCode)
    {
      throw new IllegalStateException ("test-onInboundMLSCorrelationError");
    }

    public void onSpecialMlsToNotReachable (@NonNull final String sOutboundTransactionID,
                                            @NonNull final String sReferencedSbdhInstanceID,
                                            @NonNull final String sAttemptedMlsToParticipantID,
                                            @NonNull final String sFallbackDefaultSpidParticipantID)
    {
      throw new IllegalStateException ("test-onSpecialMlsToNotReachable");
    }

    public void onInboundForwardingError (@NonNull final String sTransactionID, final boolean bIsRetry)
    {
      throw new IllegalStateException ("test-onInboundForwardingError");
    }

    public void onInboundPermanentForwardingFailure (@NonNull final String sTransactionID,
                                                     @NonNull final String sSbdhInstanceID,
                                                     @Nullable final String sErrorDetails)
    {
      throw new IllegalStateException ("test-onInboundPermanentForwardingFailure");
    }

    public void onOutboundPermanentSendingFailure (@NonNull final IOutboundTransaction aTransaction,
                                                   @Nullable final String sErrorDetails)
    {
      throw new IllegalStateException ("test-onOutboundPermanentSendingFailure");
    }

    public void onOutboundMlsMissing (@NonNull final IOutboundTransaction aTransaction,
                                      @NonNull final Duration aTimeout)
    {
      throw new IllegalStateException ("test-onOutboundMlsMissing");
    }

    public void onPeppolReportingTSRFailure (@NonNull final YearMonth aYearMonth)
    {
      throw new IllegalStateException ("test-onPeppolReportingTSRFailure");
    }

    public void onPeppolReportingEUSRFailure (@NonNull final YearMonth aYearMonth)
    {
      throw new IllegalStateException ("test-onPeppolReportingEUSRFailure");
    }

    public void onUnexpectedException (@NonNull final String sContext,
                                       @NonNull final String sMessage,
                                       @NonNull final Exception aException)
    {
      throw new IllegalStateException ("test-onUnexpectedException");
    }
  }

  @Test
  public void testDelegationToInnerHandler ()
  {
    final CountingHandler aInner = new CountingHandler ();
    final SafeNotificationHandler aSafe = new SafeNotificationHandler (aInner);

    aSafe.onInboundVerificationRejection ("tx-1", "sbdh-1", "error", _rejectionOutcome ());
    assertEquals (1, aInner.m_aInboundVerificationRejectionCount.get ());

    aSafe.onInboundVerificationDeferred ("tx-1", "sbdh-1", "Verifier", OffsetDateTime.now (), "unavailable");
    assertEquals (1, aInner.m_aInboundVerificationDeferredCount.get ());

    aSafe.onOutboundVerificationRejection ("sbdh-out",
                                           new VerifierResult ("id1", "V1", VerificationOutcome.rejected ("error")));
    assertEquals (1, aInner.m_aOutboundVerificationRejectionCount.get ());

    aSafe.onInboundDuplicateRejected ("sender",
                                      "receiver",
                                      "doctype",
                                      "process",
                                      "POP0000000001",
                                      "as4-1",
                                      "sbdh-dup",
                                      true,
                                      false,
                                      "duplicate");
    assertEquals (1, aInner.m_aInboundDuplicateRejectedCount.get ());
    assertEquals ("POP0000000001", aInner.m_aInboundDuplicateRejectedSenderProviderID.get ());

    aSafe.onInboundReceiverNotServiced ("sender", "receiver", "doctype", "process", "sbdh-2");
    assertEquals (1, aInner.m_aInboundReceiverNotServicedCount.get ());

    aSafe.onInboundMLSCorrelationError ("tx-2", "ref-sbdh", EPeppolMLSResponseCode.REJECTION);
    assertEquals (1, aInner.m_aInboundMLSCorrelationErrorCount.get ());

    aSafe.onSpecialMlsToNotReachable ("tx-mls", "ref-sbdh", "0242:987654-MLS", "0242:987654");
    assertEquals (1, aInner.m_aSpecialMlsToNotReachableCount.get ());

    aSafe.onInboundForwardingError ("tx-3", false);
    assertEquals (1, aInner.m_aInboundForwardingErrorCount.get ());

    aSafe.onInboundPermanentForwardingFailure ("tx-4", "sbdh-4", "permanent error");
    assertEquals (1, aInner.m_aInboundPermanentForwardingFailureCount.get ());

    aSafe.onOutboundPermanentSendingFailure (new MockOutboundTransaction ("tx-5", "sbdh-5"), null);
    assertEquals (1, aInner.m_aOutboundPermanentSendingFailureCount.get ());

    aSafe.onOutboundMlsMissing (new MockOutboundTransaction ("tx-6", "sbdh-6"), Duration.ofMinutes (25));
    assertEquals (1, aInner.m_aOutboundMlsMissingCount.get ());

    aSafe.onPeppolReportingTSRFailure (YearMonth.of (2026, 1));
    assertEquals (1, aInner.m_aPeppolReportingTSRFailureCount.get ());

    aSafe.onPeppolReportingEUSRFailure (YearMonth.of (2026, 2));
    assertEquals (1, aInner.m_aPeppolReportingEUSRFailureCount.get ());

    aSafe.onUnexpectedException ("context", "message", new Exception ("test"));
    assertEquals (1, aInner.m_aUnexpectedExceptionCount.get ());
  }

  @Test
  public void testExceptionsSuppressed ()
  {
    final SafeNotificationHandler aSafe = new SafeNotificationHandler (new ThrowingHandler ());

    // None of these should throw
    aSafe.onInboundVerificationRejection ("tx-1", "sbdh-1", "error", _rejectionOutcome ());
    aSafe.onInboundVerificationDeferred ("tx-1", "sbdh-1", "Verifier", OffsetDateTime.now (), "unavailable");
    aSafe.onOutboundVerificationRejection ("sbdh-out",
                                           new VerifierResult ("id1", "V1", VerificationOutcome.rejected ("error")));
    aSafe.onInboundDuplicateRejected ("sender",
                                      "receiver",
                                      "doctype",
                                      "process",
                                      null,
                                      null,
                                      "sbdh-dup",
                                      true,
                                      false,
                                      "duplicate");
    aSafe.onInboundReceiverNotServiced ("sender", "receiver", "doctype", "process", "sbdh-2");
    aSafe.onInboundMLSCorrelationError ("tx-2", "ref-sbdh", EPeppolMLSResponseCode.REJECTION);
    aSafe.onSpecialMlsToNotReachable ("tx-mls", "ref-sbdh", "0242:987654-MLS", "0242:987654");
    aSafe.onInboundForwardingError ("tx-3", true);
    aSafe.onInboundPermanentForwardingFailure ("tx-4", "sbdh-4", null);
    aSafe.onOutboundPermanentSendingFailure (new MockOutboundTransaction ("tx-5", "sbdh-5"), "details");
    aSafe.onOutboundMlsMissing (new MockOutboundTransaction ("tx-6", "sbdh-6"), Duration.ofMinutes (25));
    aSafe.onPeppolReportingTSRFailure (YearMonth.of (2026, 3));
    aSafe.onPeppolReportingEUSRFailure (YearMonth.of (2026, 3));
    aSafe.onUnexpectedException ("ctx", "msg", new Exception ("inner"));
  }

  @Test
  public void testToStringContainsInnerHandler ()
  {
    final CountingHandler aInner = new CountingHandler ();
    final SafeNotificationHandler aSafe = new SafeNotificationHandler (aInner);

    final String sStr = aSafe.toString ();
    assertNotNull (sStr);
    assertTrue (sStr.contains ("Handler"));
  }

  @Test
  public void testMultipleCallsAreCounted ()
  {
    final CountingHandler aInner = new CountingHandler ();
    final SafeNotificationHandler aSafe = new SafeNotificationHandler (aInner);

    for (int i = 0; i < 5; i++)
      aSafe.onInboundForwardingError ("tx-" + i, i > 0);
    assertEquals (5, aInner.m_aInboundForwardingErrorCount.get ());
  }

  @Test
  public void testNullableParametersAccepted ()
  {
    final CountingHandler aInner = new CountingHandler ();
    final SafeNotificationHandler aSafe = new SafeNotificationHandler (aInner);

    // These methods accept nullable error details
    aSafe.onInboundVerificationRejection ("tx-1", "sbdh-1", null, _rejectionOutcome ());
    assertEquals (1, aInner.m_aInboundVerificationRejectionCount.get ());

    aSafe.onInboundPermanentForwardingFailure ("tx-2", "sbdh-2", null);
    assertEquals (1, aInner.m_aInboundPermanentForwardingFailureCount.get ());

    aSafe.onOutboundPermanentSendingFailure (new MockOutboundTransaction ("tx-3", "sbdh-3"), null);
    assertEquals (1, aInner.m_aOutboundPermanentSendingFailureCount.get ());
  }
}
