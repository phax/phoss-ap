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

import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.apache.hc.core5.util.Timeout;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.WillNotClose;
import com.helger.annotation.style.VisibleForTesting;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.io.stream.CountingInputStream;
import com.helger.base.io.stream.HasInputStream;
import com.helger.base.io.stream.StreamHelper;
import com.helger.base.log.LogEscapeHelper;
import com.helger.base.string.StringHelper;
import com.helger.base.timing.StopWatch;
import com.helger.base.wrapper.Wrapper;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.io.file.FilenameHelper;
import com.helger.mime.CMimeType;
import com.helger.peppol.reporting.api.PeppolReportingItem;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.sbdh.PeppolSBDHDataReader;
import com.helger.peppol.security.PeppolTrustedCA;
import com.helger.peppol.servicedomain.EPeppolNetwork;
import com.helger.peppol.sml.ISMLInfo;
import com.helger.peppolid.IDocumentTypeIdentifier;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.IProcessIdentifier;
import com.helger.peppolid.factory.IIdentifierFactory;
import com.helger.peppolid.peppol.spis.SPIDHelper;
import com.helger.phase4.crypto.AS4CryptoFactoryConfiguration;
import com.helger.phase4.dynamicdiscovery.AS4EndpointDetailProviderConstant;
import com.helger.phase4.dynamicdiscovery.AS4EndpointDetailProviderPeppol;
import com.helger.phase4.dynamicdiscovery.Phase4SMPException;
import com.helger.phase4.logging.Phase4LogCustomizer;
import com.helger.phase4.messaging.http.HttpRetrySettings;
import com.helger.phase4.model.message.MessageHelperMethods;
import com.helger.phase4.peppol.Phase4PeppolSender;
import com.helger.phase4.peppol.Phase4PeppolSendingReport;
import com.helger.phase4.profile.peppol.Phase4PeppolHttpClientSettings;
import com.helger.phase4.sender.EAS4UserMessageSendResult;
import com.helger.phase4.util.Phase4Exception;
import com.helger.phoss.ap.api.CPhossAP;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IOutboundSendingAttemptManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EAttemptStatus;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.ESourceType;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.mgr.IDocumentPayloadManager;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.OutboundSubmitResult;
import com.helger.phoss.ap.api.model.VerificationIssue;
import com.helger.phoss.ap.api.model.VerificationOutcome;
import com.helger.phoss.ap.api.model.VerifierResult;
import com.helger.phoss.ap.api.otel.CPhossAPOtel;
import com.helger.phoss.ap.api.spi.IOutboundDocumentVerifierSPI;
import com.helger.phoss.ap.basic.APBasicConfig;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.CircuitBreakerManager;
import com.helger.phoss.ap.core.SMPClientManager;
import com.helger.phoss.ap.core.helper.BackoffCalculator;
import com.helger.phoss.ap.core.helper.CopyingInputStream;
import com.helger.phoss.ap.core.helper.HashHelper;
import com.helger.phoss.ap.core.reporting.APPeppolReportingHelper;
import com.helger.phoss.ap.db.APJdbcMetaManager;
import com.helger.security.certificate.TrustedCAChecker;
import com.helger.smpclient.peppol.SMPClientReadOnly;
import com.helger.smpclient.url.SMPDNSResolutionException;
import com.helger.smpclient.url.dns.PeppolNaptrURLProvider;
import com.helger.telemetry.ETelemetrySpanKind;
import com.helger.telemetry.ITelemetrySpan;
import com.helger.telemetry.Telemetry;

/**
 * Main class to handle outbound transactions.
 *
 * @author Philip Helger
 */
public final class OutboundOrchestrator
{
  /**
   * Classification of an SMP lookup outcome, used to decide the follow-up action (MLS fallback,
   * retry or permanent failure).
   */
  private enum ESmpLookupState
  {
    /** SMP lookup succeeded, endpoint details are available. */
    SUCCESS,
    /** The receiver participant or the requested service is not registered (not retry feasible). */
    NOT_REGISTERED,
    /** A transient error occurred, the same receiver should be retried later. */
    RETRY,
    /**
     * The SMP circuit breaker is open, so the SMP was not contacted at all. The transaction must be
     * retried without consuming a retry attempt.
     *
     * @since 0.13.0
     */
    CIRCUIT_OPEN
  }

  /**
   * Immutable result of a single SMP lookup attempt performed by {@link #_performSmpLookup}.
   */
  private static final record SmpLookupResult (@NonNull ESmpLookupState state,
                                               @Nullable X509Certificate receiverCert,
                                               @Nullable String receiverAPURL,
                                               @Nullable String receiverTechnicalContact,
                                               @Nullable String errorMessage,
                                               @Nullable Duration remainingDelay)
  {
    @NonNull
    static SmpLookupResult success (@Nullable final X509Certificate aReceiverCert,
                                    @Nullable final String sReceiverAPURL,
                                    @Nullable final String sReceiverTechnicalContact)
    {
      return new SmpLookupResult (ESmpLookupState.SUCCESS,
                                  aReceiverCert,
                                  sReceiverAPURL,
                                  sReceiverTechnicalContact,
                                  null,
                                  null);
    }

    /**
     * @param sErrorMessage
     *        DNS lookup error
     * @return SMP lookup error with a Participant not being registered in the Peppol Network
     */
    @NonNull
    static SmpLookupResult notRegistered (@NonNull final String sErrorMessage)
    {
      return new SmpLookupResult (ESmpLookupState.NOT_REGISTERED, null, null, null, sErrorMessage, null);
    }

    @NonNull
    static SmpLookupResult retry (@NonNull final String sErrorMessage)
    {
      return new SmpLookupResult (ESmpLookupState.RETRY, null, null, null, sErrorMessage, null);
    }

    @NonNull
    static SmpLookupResult circuitOpen (@NonNull final String sErrorMessage, @NonNull final Duration aRemainingDelay)
    {
      return new SmpLookupResult (ESmpLookupState.CIRCUIT_OPEN, null, null, null, sErrorMessage, aRemainingDelay);
    }
  }

  private static final Logger LOGGER = LoggerFactory.getLogger (OutboundOrchestrator.class);

  /** The maximum number of exception causes contained in an error message. */
  private static final int MAX_ERROR_CAUSE_DEPTH = 10;

  /**
   * The maximum length of an AS4 message ID requested by the submitter, because of the size of the
   * database columns.
   *
   * @since 0.15.0
   */
  public static final int REQUESTED_AS4_MESSAGE_ID_MAX_LENGTH = 255;

  /** Private constructor to prevent instantiation of this utility class. */
  private OutboundOrchestrator ()
  {}

  /**
   * Run all registered outbound document verifiers. A verifier that does not pass wins immediately
   * and its outcome is returned as-is, so the caller can tell a genuine rejection from a verifier
   * that could not make a verdict at all. Unlike the inbound direction there is no fail mode: an
   * unavailable verifier keeps the document from being sent.
   *
   * @param sDocumentPath
   *        The path of the stored document. May not be <code>null</code>.
   * @param aDocTypeID
   *        The document type identifier. May not be <code>null</code>.
   * @param aProcessID
   *        The process identifier. May not be <code>null</code>.
   * @return The aggregated result, naming the decisive verifier on a non-passed outcome. A passed
   *         outcome carries the accumulated warnings of all verifiers. Never <code>null</code>.
   */
  @NonNull
  private static VerifierResult _runOutboundVerifiers (@NonNull final String sDocumentPath,
                                                       @NonNull final IDocumentTypeIdentifier aDocTypeID,
                                                       @NonNull final IProcessIdentifier aProcessID)
  {
    final ICommonsList <VerificationIssue> aWarnings = new CommonsArrayList <> ();
    for (final IOutboundDocumentVerifierSPI aVerifier : APCoreMetaManager.getAllOutboundVerifiers ())
    {
      try
      {
        final VerificationOutcome aOutcome = aVerifier.verifyOutboundDocument (sDocumentPath, aDocTypeID, aProcessID);
        if (!aOutcome.isPassed ())
        {
          // First failure stops the others
          return new VerifierResult (aVerifier.getID (), aVerifier.getVerifierName (), aOutcome);
        }

        // Keep the warnings of an accepting verifier - they are reported back on success
        aWarnings.addAll (aOutcome.getAllIssues ());
      }
      catch (final Exception ex)
      {
        LOGGER.error ("Error running outbound document verifier '" +
                      aVerifier.getID () +
                      "' (" +
                      aVerifier.getVerifierName () +
                      ")",
                      ex);
      }
    }
    return VerifierResult.passed (VerificationOutcome.passed (aWarnings));
  }

  /**
   * Check the syntax of an AS4 message ID requested by the submitter.
   *
   * @param sAS4MessageID
   *        The requested AS4 message ID. May not be <code>null</code>.
   * @return The error message if the syntax is invalid, <code>null</code> if it is valid.
   */
  @Nullable
  @VisibleForTesting
  static String getAS4MessageIDSyntaxError (@NonNull final String sAS4MessageID)
  {
    if (sAS4MessageID.length () > REQUESTED_AS4_MESSAGE_ID_MAX_LENGTH)
      return "The AS4 message ID must not be longer than " + REQUESTED_AS4_MESSAGE_ID_MAX_LENGTH + " characters";
    if (!MessageHelperMethods.isValidMessageID (sAS4MessageID))
      return "The AS4 message ID '" +
             sAS4MessageID +
             "' is not a valid ebMS message ID - it must be an RFC 2822 msg-id like 'local@domain'";
    return null;
  }

  /**
   * Check an AS4 message ID requested by the submitter of an outbound document. It must be a valid
   * ebMS message ID of at most {@link #REQUESTED_AS4_MESSAGE_ID_MAX_LENGTH} characters, and it must
   * neither be requested by another outbound transaction nor be used by a sending attempt - both
   * including the archive.
   *
   * @param sAS4MessageID
   *        The requested AS4 message ID. May not be <code>null</code>.
   * @return The error message if the AS4 message ID cannot be used, <code>null</code> if it can be
   *         used.
   * @since 0.15.0
   */
  @Nullable
  public static String getRequestedAS4MessageIDError (@NonNull final String sAS4MessageID)
  {
    ValueEnforcer.notNull (sAS4MessageID, "AS4MessageID");

    final String sSyntaxError = getAS4MessageIDSyntaxError (sAS4MessageID);
    if (sSyntaxError != null)
      return sSyntaxError;

    if (APJdbcMetaManager.getOutboundTransactionMgr ().containsRequestedAS4MessageIDIncludingArchive (sAS4MessageID))
      return "The AS4 message ID '" + sAS4MessageID + "' was already requested by another outbound transaction";

    if (APJdbcMetaManager.getOutboundSendingAttemptMgr ().containsAS4MessageIDIncludingArchive (sAS4MessageID))
      return "The AS4 message ID '" + sAS4MessageID + "' was already used for sending";

    return null;
  }

  /**
   * Submit a raw (payload-only) document for outbound sending. The document is stored to disk,
   * optionally verified, and a new outbound transaction is created in
   * {@link EOutboundStatus#PENDING} state.
   *
   * @param sLogPrefix
   *        Log message prefix for traceability. May not be <code>null</code>.
   * @param aSenderID
   *        The Peppol sender participant identifier. May not be <code>null</code>.
   * @param aReceiverID
   *        The Peppol receiver participant identifier. May not be <code>null</code>.
   * @param aDocTypeID
   *        The Peppol document type identifier. May not be <code>null</code>.
   * @param aProcessID
   *        The Peppol process identifier. May not be <code>null</code>.
   * @param sSbdhInstanceID
   *        The SBDH instance identifier to use. May not be <code>null</code>.
   * @param sC1CountryCode
   *        The C1 country code of the sender. May not be <code>null</code>.
   * @param aDocumentIS
   *        The input stream of the raw document payload. Will not be closed by this method. May not
   *        be <code>null</code>.
   * @param sMlsTo
   *        Optional MLS "To" address. May be <code>null</code>.
   * @param sSbdhStandard
   *        Optional SBDH standard identifier. May be <code>null</code>.
   * @param sSbdhTypeVersion
   *        Optional SBDH type version. May be <code>null</code>.
   * @param sSbdhType
   *        Optional SBDH type. May be <code>null</code>.
   * @param sPayloadMimeType
   *        Optional payload MIME type (e.g. "application/pdf"). May be <code>null</code> for XML
   *        payloads.
   * @param sCustom1
   *        First optional custom field (max 255 characters). May be <code>null</code>.
   * @param sCustom2
   *        Second optional custom field (max 255 characters). May be <code>null</code>.
   * @param sCustom3
   *        Third optional custom field (max 255 characters). May be <code>null</code>.
   * @param eMlsType
   *        Optional MLS_TYPE for this transaction. May be <code>null</code> to use the configured
   *        default at sending time.
   * @param sRequestedAS4MessageID
   *        Optional AS4 message ID to use for the first sending attempt. May be <code>null</code> to
   *        use a random one. It must have been checked with
   *        {@link #getRequestedAS4MessageIDError(String)} before.
   * @return The result of the submission, never <code>null</code>. On a verification rejection it
   *         carries the individual findings and <b>no</b> outbound transaction is created, because
   *         the document is never sent.
   * @since 0.12.0 - returns {@link OutboundSubmitResult} instead of a nullable
   *        {@link IOutboundTransaction}, which could not tell a verification rejection from an
   *        internal error
   */
  @NonNull
  public static OutboundSubmitResult submitRawDocument (@NonNull final String sLogPrefix,
                                                        @NonNull final IParticipantIdentifier aSenderID,
                                                        @NonNull final IParticipantIdentifier aReceiverID,
                                                        @NonNull final IDocumentTypeIdentifier aDocTypeID,
                                                        @NonNull final IProcessIdentifier aProcessID,
                                                        @NonNull final String sSbdhInstanceID,
                                                        @NonNull final String sC1CountryCode,
                                                        @NonNull @WillNotClose final InputStream aDocumentIS,
                                                        @Nullable final String sMlsTo,
                                                        @Nullable final String sSbdhStandard,
                                                        @Nullable final String sSbdhTypeVersion,
                                                        @Nullable final String sSbdhType,
                                                        @Nullable final String sPayloadMimeType,
                                                        @Nullable final String sCustom1,
                                                        @Nullable final String sCustom2,
                                                        @Nullable final String sCustom3,
                                                        @Nullable final EPeppolMLSType eMlsType,
                                                        @Nullable final String sRequestedAS4MessageID)
  {
    LOGGER.info (sLogPrefix + "Submitting raw document with SBDH Instance ID '" + sSbdhInstanceID + "'");

    final IAPTimestampManager aTimestampMgr = APBasicMetaManager.getTimestampMgr ();
    final IOutboundTransactionManager aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IDocumentPayloadManager aDocPayloadMgr = APBasicMetaManager.getDocPayloadMgr ();

    final String sStorageBasePath = APBasicConfig.getStorageOutboundPath ();
    final OffsetDateTime aCreationDT = aTimestampMgr.getCurrentDateTimeUTC ();
    final Wrapper <String> aTempPathHolder = Wrapper.empty ();

    long nDocumentBytes = -1;
    final MessageDigest aMD = HashHelper.createMessageDigest ();
    // 1. Count size
    // 2. Create message digest
    // 3. Copy to a temporary file
    // 4. Parse the SBDH
    try (final CountingInputStream aCountingIS = new CountingInputStream (aDocumentIS);
         final DigestInputStream aDigestIS = new DigestInputStream (aCountingIS, aMD);
         final OutputStream aFileOS = aDocPayloadMgr.openDocumentStreamForWrite (sStorageBasePath,
                                                                                 aCreationDT,
                                                                                 sSbdhInstanceID,
                                                                                 ".out",
                                                                                 aTempPathHolder::set))
    {
      if (StreamHelper.copyByteStream ()
                      .from (aDigestIS)
                      .closeFrom (false)
                      .to (aFileOS)
                      .closeTo (false)
                      .build ()
                      .isFailure ())
      {
        LOGGER.error (sLogPrefix + "Failed to store incoming document to disk");

        // No need to keep the temporary file
        StreamHelper.close (aFileOS);
        if (aTempPathHolder.isSet ())
          aDocPayloadMgr.deleteDocument (aTempPathHolder.get ());
        return OutboundSubmitResult.failure ("Failed to store the document to disk");
      }
      nDocumentBytes = aCountingIS.getBytesRead ();
    }
    catch (final Exception ex)
    {
      LOGGER.error (sLogPrefix + "Failed to process document to submit", ex);

      // No need to keep the temporary file
      if (aTempPathHolder.isSet ())
        aDocPayloadMgr.deleteDocument (aTempPathHolder.get ());

      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        aHandler.onUnexpectedException ("OutboundOrchestrator.submitRawDocument",
                                        "Failed to process document to submit",
                                        ex);
      return OutboundSubmitResult.failure ("Failed to process the document to submit: " + ex.getMessage ());
    }

    final String sDocumentHash = HashHelper.getDigestHex (aMD);
    final String sDocumentPath = aTempPathHolder.get ();

    // Optional verification
    VerifierResult aVerifierResult = null;
    if (APCoreConfig.isVerificationOutboundEnabled ())
    {
      try (final ITelemetrySpan aVerifySpan = Telemetry.startSpan (CPhossAPOtel.SPAN_VERIFICATION,
                                                                   ETelemetrySpanKind.INTERNAL)
                                                       .setAttribute (CPhossAPOtel.ATTR_IS_OUTBOUND, true)
                                                       .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                                      sSbdhInstanceID))
      {
        aVerifierResult = _runOutboundVerifiers (sDocumentPath, aDocTypeID, aProcessID);
        if (!aVerifierResult.outcome ().isPassed ())
        {
          // Attribute the rejection to the verifier that caused it
          if (aVerifierResult.hasVerifierID ())
            aVerifySpan.setAttribute (CPhossAPOtel.ATTR_VERIFIER_ID, aVerifierResult.verifierID ());
          aVerifySpan.setStatusError ("Outbound verification failed");
          LOGGER.warn (sLogPrefix +
                       "The outbound document verifier '" +
                       aVerifierResult.verifierName () +
                       "' did not accept the document with SBDH ID '" +
                       sSbdhInstanceID +
                       "': " +
                       aVerifierResult.outcome ().getMessage ());
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onOutboundVerificationRejection (sSbdhInstanceID, aVerifierResult);
          return OutboundSubmitResult.verificationRejected (aVerifierResult);
        }

        // All verifiers accepted
        for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
          aHandler.onOutboundVerificationAccepted (sSbdhInstanceID);
      }
    }

    // Create transaction in pending state
    final String sTransactionID = aOutboundMgr.newTransactionBuilder ()
                                              .transactionType (ETransactionType.BUSINESS_DOCUMENT)
                                              .senderID (aSenderID.getURIEncoded ())
                                              .receiverID (aReceiverID.getURIEncoded ())
                                              .docTypeID (aDocTypeID.getURIEncoded ())
                                              .processID (aProcessID.getURIEncoded ())
                                              .sbdhInstanceID (sSbdhInstanceID)
                                              .sourceType (ESourceType.PAYLOAD_ONLY)
                                              .documentPath (sDocumentPath)
                                              .documentSize (nDocumentBytes)
                                              .documentHash (sDocumentHash)
                                              .c1CountryCode (sC1CountryCode)
                                              .creationDT (aCreationDT)
                                              .mlsTo (sMlsTo)
                                              .sbdhStandard (sSbdhStandard)
                                              .sbdhTypeVersion (sSbdhTypeVersion)
                                              .sbdhType (sSbdhType)
                                              .payloadMimeType (sPayloadMimeType)
                                              .custom1 (sCustom1)
                                              .custom2 (sCustom2)
                                              .custom3 (sCustom3)
                                              .mlsType (eMlsType)
                                              .requestedAS4MessageID (sRequestedAS4MessageID)
                                              .create ();
    for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
      aHandler.onOutboundDocumentAccepted (sTransactionID,
                                           aSenderID.getURIEncoded (),
                                           aReceiverID.getURIEncoded (),
                                           aDocTypeID.getURIEncoded (),
                                           aProcessID.getURIEncoded (),
                                           sSbdhInstanceID);
    final IOutboundTransaction aTx = aOutboundMgr.getByID (sTransactionID);
    if (aTx == null)
    {
      LOGGER.error (sLogPrefix + "Failed to read back the just created outbound transaction '" + sTransactionID + "'");
      return OutboundSubmitResult.failure ("Failed to store the outbound transaction");
    }
    return OutboundSubmitResult.success (aTx, aVerifierResult);
  }

  /**
   * Submit a pre-built Standard Business Document (SBD) for outbound sending. The SBD is parsed to
   * extract Peppol metadata, stored to disk, and a new outbound transaction is created in
   * {@link EOutboundStatus#PENDING} state.
   *
   * @param sLogPrefix
   *        Log message prefix for traceability. May not be <code>null</code>.
   * @param aSbdIS
   *        The input stream containing the complete pre-built SBD. May not be <code>null</code>.
   * @param sMlsTo
   *        Optional MLS "To" address. May be <code>null</code>.
   * @param sCustom1
   *        First optional custom field (max 255 characters). May be <code>null</code>.
   * @param sCustom2
   *        Second optional custom field (max 255 characters). May be <code>null</code>.
   * @param sCustom3
   *        Third optional custom field (max 255 characters). May be <code>null</code>.
   * @param sRequestedAS4MessageID
   *        Optional AS4 message ID to use for the first sending attempt. May be <code>null</code> to
   *        use a random one. It must have been checked with
   *        {@link #getRequestedAS4MessageIDError(String)} before.
   * @return The result of the submission, never <code>null</code>. On a verification rejection it
   *         carries the individual findings and <b>no</b> outbound transaction is created, because
   *         the document is never sent.
   * @since 0.12.0 - returns {@link OutboundSubmitResult} instead of a nullable
   *        {@link IOutboundTransaction}, which could not tell a verification rejection from an
   *        internal error
   */
  @NonNull
  public static OutboundSubmitResult submitPrebuiltSBD (@NonNull final String sLogPrefix,
                                                        @NonNull final InputStream aSbdIS,
                                                        @Nullable final String sMlsTo,
                                                        @Nullable final String sCustom1,
                                                        @Nullable final String sCustom2,
                                                        @Nullable final String sCustom3,
                                                        @Nullable final String sRequestedAS4MessageID)
  {
    LOGGER.info (sLogPrefix + "Submitting pre-built SBD");

    final IAPTimestampManager aTimestampMgr = APBasicMetaManager.getTimestampMgr ();
    final IIdentifierFactory aIF = APBasicMetaManager.getIdentifierFactory ();
    final IDocumentPayloadManager aDocPayloadMgr = APBasicMetaManager.getDocPayloadMgr ();

    final String sStorageBasePath = APBasicConfig.getStorageOutboundPath ();
    final OffsetDateTime aCreationDT = aTimestampMgr.getCurrentDateTimeUTC ();
    final Wrapper <String> aTempPathHolder = Wrapper.empty ();

    final PeppolSBDHData aSbdData;
    long nSbdByteCount = -1;
    final MessageDigest aMD = HashHelper.createMessageDigest ();
    // 1. Count size
    // 2. Create message digest
    // 3. Copy SBDH to a temporary file - the final name can only be deduced after reading the SBDH
    // as it contains the InstanceIdentifier
    // 4. Parse the SBDH
    try (final CountingInputStream aCountingIS = new CountingInputStream (aSbdIS);
         final DigestInputStream aDigestIS = new DigestInputStream (aCountingIS, aMD);
         final OutputStream aFileOS = aDocPayloadMgr.openTemporaryDocumentStreamForWrite (sStorageBasePath,
                                                                                          aCreationDT,
                                                                                          aTempPathHolder::set);
         final CopyingInputStream aCopyIS = new CopyingInputStream (aDigestIS, aFileOS))
    {
      aSbdData = new PeppolSBDHDataReader (aIF).extractData (aCopyIS);
      nSbdByteCount = aCountingIS.getBytesRead ();
    }
    catch (final Exception ex)
    {
      LOGGER.error (sLogPrefix + "Failed to parse provided SBDH", ex);

      // No need to keep the temporary file
      if (aTempPathHolder.isSet ())
        aDocPayloadMgr.deleteDocument (aTempPathHolder.get ());

      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        aHandler.onUnexpectedException ("OutboundOrchestrator.submitPrebuiltSBD", "Failed to parse provided SBDH", ex);
      return OutboundSubmitResult.failure ("Failed to parse the provided SBDH: " + ex.getMessage ());
    }

    // Get Document hash in the correct version
    final String sDocumentHash = HashHelper.getDigestHex (aMD);

    final String sSbdhInstanceID = aSbdData.getInstanceIdentifier ();

    // Identifiers are single line values. Control characters like line breaks could forge log
    // entries (CWE-117)
    if (LogEscapeHelper.containsCharToEscape (sSbdhInstanceID))
    {
      LOGGER.error (sLogPrefix +
                    "The SBDH Instance ID '" +
                    LogEscapeHelper.getEscaped (sSbdhInstanceID) +
                    "' contains control characters - rejecting the SBD");

      // No need to keep the temporary file
      aDocPayloadMgr.deleteDocument (aTempPathHolder.get ());
      return OutboundSubmitResult.failure ("The SBDH Instance Identifier must not contain control characters like line breaks");
    }

    LOGGER.info (sLogPrefix + "Found SBDH Instance ID '" + sSbdhInstanceID + "'");

    final String sDocumentPath;
    {
      // Rename temp file to final name
      final String sTempFile = aTempPathHolder.get ();
      final String sTargetDir = FilenameHelper.getPath (sTempFile);
      sDocumentPath = aDocPayloadMgr.renameFile (sTempFile, sTargetDir, sSbdhInstanceID, ".sbd");
    }

    // Optional verification
    VerifierResult aVerifierResult = null;
    if (APCoreConfig.isVerificationOutboundEnabled ())
    {
      final IDocumentTypeIdentifier aDocTypeID = aSbdData.getDocumentTypeAsIdentifier ();
      final IProcessIdentifier aProcessID = aSbdData.getProcessAsIdentifier ();
      try (final ITelemetrySpan aVerifySpan = Telemetry.startSpan (CPhossAPOtel.SPAN_VERIFICATION,
                                                                   ETelemetrySpanKind.INTERNAL)
                                                       .setAttribute (CPhossAPOtel.ATTR_IS_OUTBOUND, true)
                                                       .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                                      sSbdhInstanceID))
      {
        aVerifierResult = _runOutboundVerifiers (sDocumentPath, aDocTypeID, aProcessID);
        if (!aVerifierResult.outcome ().isPassed ())
        {
          // Attribute the rejection to the verifier that caused it
          if (aVerifierResult.hasVerifierID ())
            aVerifySpan.setAttribute (CPhossAPOtel.ATTR_VERIFIER_ID, aVerifierResult.verifierID ());
          aVerifySpan.setStatusError ("Outbound verification failed");
          LOGGER.warn (sLogPrefix +
                       "The outbound document verifier '" +
                       aVerifierResult.verifierName () +
                       "' did not accept the document with SBDH ID '" +
                       sSbdhInstanceID +
                       "': " +
                       aVerifierResult.outcome ().getMessage ());
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onOutboundVerificationRejection (sSbdhInstanceID, aVerifierResult);
          return OutboundSubmitResult.verificationRejected (aVerifierResult);
        }

        // All verifiers accepted
        for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
          aHandler.onOutboundVerificationAccepted (sSbdhInstanceID);
      }
    }

    final IOutboundTransactionManager aMgr = APJdbcMetaManager.getOutboundTransactionMgr ();

    // Create transaction in pending state. The pre-built SBD is sent as it is, so the MLS_TYPE of
    // its SBDH is only stored for information
    final String sTransactionID = aMgr.newTransactionBuilder ()
                                      .transactionType (ETransactionType.BUSINESS_DOCUMENT)
                                      .senderID (aSbdData.getSenderURIEncoded ())
                                      .receiverID (aSbdData.getReceiverURIEncoded ())
                                      .docTypeID (aSbdData.getDocumentTypeURIEncoded ())
                                      .processID (aSbdData.getProcessURIEncoded ())
                                      .sbdhInstanceID (sSbdhInstanceID)
                                      .sourceType (ESourceType.PREBUILT_SBD)
                                      .documentPath (sDocumentPath)
                                      .documentSize (nSbdByteCount)
                                      .documentHash (sDocumentHash)
                                      .c1CountryCode (aSbdData.getCountryC1 ())
                                      .creationDT (aCreationDT)
                                      .mlsTo (sMlsTo)
                                      .custom1 (sCustom1)
                                      .custom2 (sCustom2)
                                      .custom3 (sCustom3)
                                      .mlsType (aSbdData.getMLSType ())
                                      .requestedAS4MessageID (sRequestedAS4MessageID)
                                      .create ();
    for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
      aHandler.onOutboundDocumentAccepted (sTransactionID,
                                           aSbdData.getSenderURIEncoded (),
                                           aSbdData.getReceiverURIEncoded (),
                                           aSbdData.getDocumentTypeURIEncoded (),
                                           aSbdData.getProcessURIEncoded (),
                                           sSbdhInstanceID);
    final IOutboundTransaction aTx = aMgr.getByID (sTransactionID);
    if (aTx == null)
    {
      LOGGER.error (sLogPrefix + "Failed to read back the just created outbound transaction '" + sTransactionID + "'");
      return OutboundSubmitResult.failure ("Failed to store the outbound transaction");
    }
    return OutboundSubmitResult.success (aTx, aVerifierResult);
  }

  /**
   * Derive the default SPID MLS receiver from a given MLS receiver participant identifier. Since a
   * valid custom <code>MLS_TO</code> always shares the receiving C2's SPID Main ID (MLS SPOG
   * section 5.1), the default SPID receiver is <code>0242:&lt;Main ID&gt;</code>.
   *
   * @param aReceiverID
   *        The MLS receiver participant identifier. May not be <code>null</code>.
   * @param aIF
   *        The identifier factory. May not be <code>null</code>.
   * @return The derived default SPID receiver participant identifier, or <code>null</code> if the
   *         receiver does not use the SPIS scheme or has no valid Main ID.
   */
  @Nullable
  private static IParticipantIdentifier _deriveDefaultSpidReceiver (@NonNull final IParticipantIdentifier aReceiverID,
                                                                    @NonNull final IIdentifierFactory aIF)
  {
    final String sValue = aReceiverID.getValue ();
    final String sPrefix = SPIDHelper.SPIS_PARTICIPANT_ID_SCHEME + ":";
    if (sValue == null || !sValue.startsWith (sPrefix) || sValue.length () < sPrefix.length () + SPIDHelper.LEN_MAIN_ID)
      return null;

    final String sMainID = sValue.substring (sPrefix.length (), sPrefix.length () + SPIDHelper.LEN_MAIN_ID);
    return aIF.createParticipantIdentifierWithDefaultScheme (sPrefix + sMainID);
  }

  /**
   * @return The HTTP client settings for sending an AS4 message, with the configured proxy and
   *         timeouts. Never <code>null</code>.
   * @since 0.14.0
   */
  @NonNull
  @VisibleForTesting
  static Phase4PeppolHttpClientSettings createSendingHttpClientSettings ()
  {
    final Phase4PeppolHttpClientSettings aHCS = new Phase4PeppolHttpClientSettings ();
    APBasicConfig.applyHttpProxySettings (aHCS);
    aHCS.setConnectTimeout (Timeout.of (APCoreConfig.getPhase4SendTimeoutConnect ()));
    aHCS.setResponseTimeout (Timeout.of (APCoreConfig.getPhase4SendTimeoutResponse ()));
    return aHCS;
  }

  /**
   * @return The phase4 retry settings within one sending attempt. They replace the reception
   *         awareness of the PMode. Never <code>null</code>.
   * @since 0.14.0
   */
  @NonNull
  @VisibleForTesting
  static HttpRetrySettings createSendingHttpRetrySettings ()
  {
    return new HttpRetrySettings ().setMaxRetries (APCoreConfig.getPhase4SendHttpRetryMaxRetries ())
                                   .setDurationBeforeRetry (APCoreConfig.getPhase4SendHttpRetryInterval ());
  }

  /**
   * Create an error message from the provided exception that also contains the messages of all
   * causes. The outermost message alone often hides the real problem - e.g. for an SMP response
   * signed by an untrusted certificate the outermost message only says that the SMP endpoint could
   * not be resolved, while the reason is two causes deeper.
   *
   * @param aEx
   *        The exception to get the message from. May not be <code>null</code>.
   * @return The combined error message. Never <code>null</code>.
   * @since 0.13.1
   */
  @NonNull
  @VisibleForTesting
  static String getErrorMessageWithCauses (@NonNull final Throwable aEx)
  {
    final StringBuilder aSB = new StringBuilder ();
    aSB.append (aEx.getMessage () != null ? aEx.getMessage () : aEx.getClass ().getSimpleName ());

    // Limit the depth, to be safe against cyclic cause chains
    Throwable aCur = aEx;
    int nDepth = 0;
    while (aCur.getCause () != null && aCur.getCause () != aCur && nDepth < MAX_ERROR_CAUSE_DEPTH)
    {
      aCur = aCur.getCause ();
      aSB.append (nDepth == 0 ? ". Technical details: " : " - ").append (aCur.getClass ().getSimpleName ());
      if (aCur.getMessage () != null)
        aSB.append (": ").append (aCur.getMessage ());
      nDepth++;
    }
    return aSB.toString ();
  }

  /**
   * Perform a single SMP lookup (NAPTR resolution plus service metadata lookup) for the provided
   * receiver. All lookup related fields of the sending report are updated as a side effect. This
   * method does not update the transaction status or notify handlers - the caller decides the
   * follow-up action based on the returned {@link SmpLookupResult}.
   *
   * @param sRealLogPrefix
   *        Log message prefix. May not be <code>null</code>.
   * @param aReceiverID
   *        The receiver participant identifier to look up. May not be <code>null</code>.
   * @param aDocTypeID
   *        The document type identifier. May not be <code>null</code>.
   * @param aProcessID
   *        The process identifier. May not be <code>null</code>.
   * @param aSMLInfo
   *        The SML info for NAPTR resolution. May not be <code>null</code>.
   * @param aSendingReport
   *        The sending report to update with lookup results. May not be <code>null</code>.
   * @return The classified lookup result. Never <code>null</code>.
   */
  @NonNull
  private static SmpLookupResult _performSmpLookup (@NonNull final String sRealLogPrefix,
                                                    @NonNull final IParticipantIdentifier aReceiverID,
                                                    @NonNull final IDocumentTypeIdentifier aDocTypeID,
                                                    @NonNull final IProcessIdentifier aProcessID,
                                                    @NonNull final ISMLInfo aSMLInfo,
                                                    @NonNull final Phase4PeppolSendingReport aSendingReport)
  {
    boolean bSmpLookupSuccess = false;
    try (final ITelemetrySpan aSmpSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_SMP_LOOKUP, ETelemetrySpanKind.CLIENT)
                                                  .setAttribute (CPhossAPOtel.ATTR_RECEIVER_ID,
                                                                 aReceiverID.getURIEncoded ()))
    {
      // Nested try is needed
      try
      {
        // SMP lookup to find endpoint URL
        // Try to resolve SMP host - performs NAPTR lookup
        final StopWatch aLookupSW = StopWatch.createdStarted ();
        final SMPClientReadOnly aSMPClient;
        try
        {
          // Uses the shared SMP client cache and the shared HTTP connection pool
          aSMPClient = SMPClientManager.createSMPClient (PeppolNaptrURLProvider.INSTANCE, aReceiverID, aSMLInfo);

          // Remember the host URL from NAPTR lookup
          aSendingReport.setC3SMPURL (aSMPClient.getSMPHostURI ());
          aSmpSpan.setAttribute (CPhossAPOtel.ATTR_SMP_URL, aSMPClient.getSMPHostURI ());
        }
        catch (final SMPDNSResolutionException ex)
        {
          final String sMsg = "The participant ID '" +
                              aReceiverID.getURIEncoded () +
                              "' is not registered in the Peppol Network";
          aSendingReport.setLookupError (sMsg);
          aSendingReport.setLookupException (ex);

          // Remember duration
          aLookupSW.stop ();
          aSendingReport.setLookupDurationMillis (aLookupSW.getMillis ());

          return SmpLookupResult.notRegistered (sMsg + ". Technical details: " + ex.getMessage ());
        }

        // Perform SMP lookup with circuit breaker
        final String sCircuitBreakerKeySMP = "smp$" + aSMPClient.getSMPHostURI ();
        if (!CircuitBreakerManager.tryAcquirePermit (sCircuitBreakerKeySMP))
        {
          // Access to the SMP is temporarily blocked to avoid it get spammed with additional
          // queries with a high likelihood to fail
          aLookupSW.stop ();
          aSendingReport.setLookupError (CircuitBreakerManager.getRejectionMessage (sCircuitBreakerKeySMP,
                                                                                    "SMP access to '" +
                                                                                                           aSMPClient.getSMPHostURI () +
                                                                                                           "'"));
          aSendingReport.setLookupDurationMillis (aLookupSW.getMillis ());

          // The SMP was not contacted at all, so this must not consume a retry attempt
          return SmpLookupResult.circuitOpen (CircuitBreakerManager.getRejectionMessage (sCircuitBreakerKeySMP,
                                                                                         "SMP access to '" +
                                                                                                                aSMPClient.getSMPHostURI () +
                                                                                                                "'"),
                                              CircuitBreakerManager.getRemainingDelay (sCircuitBreakerKeySMP));
        }

        // The permit was acquired, so from here on exactly one result must be recorded on every
        // code path. A permit that is acquired but never recorded is never released again, and
        // after "circuit-breaker.half-open-max-attempts" leaks a half-open circuit breaker rejects
        // every further call until the application is restarted
        boolean bResultRecorded = false;
        try
        {
          final AS4EndpointDetailProviderPeppol aEndpointDetails = AS4EndpointDetailProviderPeppol.create (aSMPClient);
          try
          {
            // This performs the main SMP lookup. Throws an exception in case of error
            aEndpointDetails.init (aDocTypeID, aProcessID, aReceiverID);
            aLookupSW.stop ();
            final X509Certificate aReceiverCert = aEndpointDetails.getReceiverAPCertificate ();
            final String sReceiverAPURL = aEndpointDetails.getReceiverAPEndpointURL ();
            final String sReceiverTechnicalContact = aEndpointDetails.getReceiverTechnicalContact ();

            // Updated sending report
            aSendingReport.setC3Cert (aReceiverCert);
            aSendingReport.setC3EndpointURL (sReceiverAPURL);
            aSendingReport.setC3TechnicalContact (sReceiverTechnicalContact);
            aSendingReport.setLookupDurationMillis (aLookupSW.getMillis ());

            CircuitBreakerManager.recordSuccess (sCircuitBreakerKeySMP);
            bResultRecorded = true;

            bSmpLookupSuccess = true;
            return SmpLookupResult.success (aReceiverCert, sReceiverAPURL, sReceiverTechnicalContact);
          }
          catch (final Phase4Exception ex)
          {
            final ESmpLookupFailureKind eFailureKind = SmpLookupFailureClassifier.getFailureKind (ex);

            // A negative answer means the SMP responded just fine - only the receiver or the
            // service is not registered. Counting that as an SMP failure suspends a large SMP for
            // all of its participants after a few lookups for unregistered receivers
            if (eFailureKind.isNegativeAnswer ())
              CircuitBreakerManager.recordSuccess (sCircuitBreakerKeySMP);
            else
            {
              // The cause of a Phase4SMPException is the SMP client exception, which is the
              // interesting one for an operator
              CircuitBreakerManager.recordFailure (sCircuitBreakerKeySMP, ex.getCause () != null ? ex.getCause () : ex);
            }
            bResultRecorded = true;

            aLookupSW.stop ();
            if (ex instanceof Phase4SMPException)
            {
              aSendingReport.setLookupError (ex.getMessage ());
              aSendingReport.setLookupException ((Exception) ex.getCause ());
            }
            else
            {
              aSendingReport.setLookupError ("Error fetching Service Details from SMP");
              aSendingReport.setLookupException (ex);
            }
            aSendingReport.setLookupDurationMillis (aLookupSW.getMillis ());

            // The real reason (e.g. an untrusted SMP certificate) is usually in the causes
            final String sErrMsg = getErrorMessageWithCauses (ex);
            if (eFailureKind.isNegativeAnswer ())
            {
              // Independent of isRetryFeasible() - retrying an unregistered receiver against the
              // same SMP cannot succeed
              return SmpLookupResult.notRegistered (sErrMsg);
            }
            if (eFailureKind.isSmpUnavailable ())
            {
              // Independent of isRetryFeasible() - phase4 reports a connection failure, a timeout
              // and a HTTP 5xx as "retry not feasible", which would permanently fail a
              // transaction just because the SMP was unreachable for a moment
              return SmpLookupResult.retry (sErrMsg);
            }
            if (ex.isRetryFeasible ())
              return SmpLookupResult.retry (sErrMsg);
            return SmpLookupResult.notRegistered (sErrMsg);
          }
        }
        finally
        {
          // Unexpected RuntimeException - the permit must not be leaked
          if (!bResultRecorded)
            CircuitBreakerManager.recordFailure (sCircuitBreakerKeySMP);
        }
      }
      catch (final RuntimeException ex)
      {
        aSmpSpan.recordException (ex);
        throw ex;
      }
      finally
      {
        if (bSmpLookupSuccess)
          aSmpSpan.setStatusOk ();
        else
          aSmpSpan.setStatusError (null);
      }
    }
  }

  /**
   * Determine when a transaction that was rejected by a circuit breaker should be retried. Such a
   * retry does not consume a retry attempt, because nothing was tried at all - so a safety cap is
   * needed, otherwise a permanently unreachable SMP or AP defers a transaction forever.
   *
   * @param aNowUTC
   *        The current date and time in UTC. May not be <code>null</code>.
   * @param aCreatedDT
   *        The creation date and time of the transaction. May be <code>null</code>.
   * @param aRemainingDelay
   *        The remaining delay of the circuit breaker. May not be <code>null</code>.
   * @param aMinDelay
   *        The minimum delay to be used, even if the circuit breaker has no remaining delay left.
   *        May not be <code>null</code>.
   * @param aMaxDeferDuration
   *        The maximum age of a transaction for which the rejection is deferred. May not be
   *        <code>null</code>.
   * @return The date and time of the next retry, or <code>null</code> if the transaction was
   *         deferred for too long already and must be counted as a regular attempt from now on.
   * @since 0.13.0
   */
  @Nullable
  @VisibleForTesting
  static OffsetDateTime getCircuitBreakerNextRetryDT (@NonNull final OffsetDateTime aNowUTC,
                                                      @Nullable final OffsetDateTime aCreatedDT,
                                                      @NonNull final Duration aRemainingDelay,
                                                      @NonNull final Duration aMinDelay,
                                                      @NonNull final Duration aMaxDeferDuration)
  {
    // Safety cap, so that a permanently unreachable SMP or AP cannot defer a transaction forever
    if (aCreatedDT != null && Duration.between (aCreatedDT, aNowUTC).compareTo (aMaxDeferDuration) > 0)
      return null;

    // Retry as soon as the circuit breaker may grant a permit again, but not more often than the
    // retry scheduler runs anyway
    final Duration aEffectiveDelay = aRemainingDelay.compareTo (aMinDelay) > 0 ? aRemainingDelay : aMinDelay;
    return aNowUTC.plus (aEffectiveDelay);
  }

  /**
   * Determine if a transaction must fail permanently after a recoverable sending failure. That is
   * the case once the maximum number of attempts is reached. An MLS response is the exception: per
   * PNP Rule MLS-4 an MLS that could not be sent should be queued and retried, so it is retried
   * independent of the attempt count - but only up to a maximum age, so that a permanently
   * unreachable MLS receiver cannot keep it in the retry loop forever.
   *
   * @param eTransactionType
   *        The type of the transaction. May not be <code>null</code>.
   * @param nNewAttemptCount
   *        The attempt count including the failed attempt.
   * @param nMaxAttempts
   *        The maximum number of attempts.
   * @param aNowUTC
   *        The current date and time in UTC. May not be <code>null</code>.
   * @param aCreatedDT
   *        The creation date and time of the transaction. May be <code>null</code>, in which case
   *        an MLS response is retried without any limit.
   * @param aMlsMaxDuration
   *        The maximum age of an MLS response that is retried independent of the attempt count. May
   *        not be <code>null</code>.
   * @return <code>true</code> if the transaction must fail permanently, <code>false</code> if it
   *         is retried.
   * @since 0.15.0
   */
  @VisibleForTesting
  static boolean isRetryExhausted (@NonNull final ETransactionType eTransactionType,
                                   final int nNewAttemptCount,
                                   final int nMaxAttempts,
                                   @NonNull final OffsetDateTime aNowUTC,
                                   @Nullable final OffsetDateTime aCreatedDT,
                                   @NonNull final Duration aMlsMaxDuration)
  {
    if (nNewAttemptCount < nMaxAttempts)
      return false;

    if (eTransactionType != ETransactionType.MLS_RESPONSE)
      return true;

    // Safety cap, so that a permanently unreachable MLS receiver cannot retry an MLS forever
    return aCreatedDT != null && Duration.between (aCreatedDT, aNowUTC).compareTo (aMlsMaxDuration) > 0;
  }

  /**
   * Process a pending outbound transaction by performing SMP lookup and sending the document via
   * AS4/Peppol. This method handles dynamic discovery (NAPTR + SMP), certificate validation,
   * circuit breaker checks, and the actual AS4 transmission. On success, the transaction status is
   * updated to {@link EOutboundStatus#SENT}. On failure, the transaction is either marked as
   * {@link EOutboundStatus#FAILED} (with retry scheduling) or
   * {@link EOutboundStatus#PERMANENTLY_FAILED} depending on the error type and attempt count, and
   * for an MLS response its age.
   *
   * @param sLogPrefix
   *        Log message prefix for traceability. May not be <code>null</code>.
   * @param aTx
   *        The outbound transaction to process. Must be in pending state. May not be
   *        <code>null</code>.
   * @return The {@link Phase4PeppolSendingReport} containing the full details of the sending
   *         attempt including lookup results, AS4 message IDs, and timing information. Never
   *         <code>null</code>.
   */
  @NonNull
  public static Phase4PeppolSendingReport processPendingOutbound (@NonNull final String sLogPrefix,
                                                                  @NonNull final IOutboundTransaction aTx)
  {
    return processPendingOutbound (sLogPrefix, aTx, null);
  }

  /**
   * Process a pending outbound transaction by performing SMP lookup and sending the document via
   * AS4/Peppol. See {@link #processPendingOutbound(String, IOutboundTransaction)} for the general
   * behaviour. This variant additionally supports the MLS specific SMP lookup fallback (MLS SPOG
   * section 5.4): if the primary MLS receiver cannot be resolved via SMP, registered handlers are
   * notified and the lookup is retried against the default SPID receiver. If even the default SPID
   * receiver is not resolvable, the transaction is queued and retried (PNP Rule MLS-4) up to the
   * maximum age of an MLS (<code>mls.sending.retry-max-duration</code>).
   *
   * @param sLogPrefix
   *        Log message prefix for traceability. May not be <code>null</code>.
   * @param aTx
   *        The outbound transaction to process. Must be in pending state. May not be
   *        <code>null</code>.
   * @param aMlsFallback
   *        The optional MLS SMP lookup fallback description. If <code>null</code>, no MLS specific
   *        fallback handling is performed (regular document sending). May be <code>null</code>.
   * @return The {@link Phase4PeppolSendingReport} containing the full details of the sending
   *         attempt. Never <code>null</code>.
   * @since 0.11.0
   */
  @NonNull
  public static Phase4PeppolSendingReport processPendingOutbound (@NonNull final String sLogPrefix,
                                                                  @NonNull final IOutboundTransaction aTx,
                                                                  @Nullable final MlsSmpFallback aMlsFallback)
  {
    final IAPTimestampManager aTimestampMgr = APBasicMetaManager.getTimestampMgr ();
    final IIdentifierFactory aIF = APBasicMetaManager.getIdentifierFactory ();
    final IOutboundTransactionManager aOutboundTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundSendingAttemptManager aOutboundAttemptMgr = APJdbcMetaManager.getOutboundSendingAttemptMgr ();
    final IDocumentPayloadManager aDocPayloadMgr = APBasicMetaManager.getDocPayloadMgr ();
    final IInboundTransactionManager aInboundTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();

    final String sTxID = aTx.getID ();
    final EPeppolNetwork ePeppolStage = APCoreConfig.getPeppolStage ();
    final ISMLInfo aSMLInfo = ePeppolStage.getSMLInfo ();
    final String sC2SeatID = APCoreConfig.getPeppolOwnerSeatID ();
    final StopWatch aOverallSW = StopWatch.createdStarted ();

    final Phase4PeppolSendingReport aSendingReport = new Phase4PeppolSendingReport (aSMLInfo);

    final String sRealLogPrefix = sLogPrefix + "[" + sTxID + "] ";
    LOGGER.info (sRealLogPrefix + "Processing outbound transaction");
    Phase4LogCustomizer.setThreadLocalLogPrefix (sRealLogPrefix);

    try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_OUTBOUND_SEND, ETelemetrySpanKind.PRODUCER)
                                               .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID, sTxID)
                                               .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                              aTx.getSbdhInstanceID ())
                                               .setAttribute (CPhossAPOtel.ATTR_SENDER_ID, aTx.getSenderID ())
                                               .setAttribute (CPhossAPOtel.ATTR_RECEIVER_ID, aTx.getReceiverID ())
                                               .setAttribute (CPhossAPOtel.ATTR_DOCTYPE_ID, aTx.getDocTypeID ())
                                               .setAttribute (CPhossAPOtel.ATTR_PROCESS_ID, aTx.getProcessID ()))
    {
      // try-catch for overall duration only
      try
      {
        final int nNewAttemptCount = aTx.getAttemptCount () + 1;

        // The AS4 message ID requested by the submitter is only used for the first attempt. A retry
        // with the same AS4 message ID would be rejected by the receiver as a duplicate. It is
        // checked again, because it may have been used since it was submitted
        final String sRequestedAS4MessageID = aTx.getRequestedAS4MessageID ();
        final boolean bUseRequestedAS4MessageID = sRequestedAS4MessageID != null && aTx.getAttemptCount () == 0;
        String sRequestedAS4MessageIDError = null;
        if (bUseRequestedAS4MessageID)
        {
          sRequestedAS4MessageIDError = getAS4MessageIDSyntaxError (sRequestedAS4MessageID);
          if (sRequestedAS4MessageIDError == null &&
              aOutboundAttemptMgr.containsAS4MessageIDIncludingArchive (sRequestedAS4MessageID))
            sRequestedAS4MessageIDError = "The requested AS4 message ID '" +
                                          sRequestedAS4MessageID +
                                          "' was already used for sending";
        }
        // A rejected requested AS4 message ID must not be used for the failed sending attempt either
        final String sAS4MessageID;
        if (bUseRequestedAS4MessageID && sRequestedAS4MessageIDError == null)
          sAS4MessageID = sRequestedAS4MessageID;
        else
          sAS4MessageID = MessageHelperMethods.createRandomMessageID ();
        final OffsetDateTime aAS4Timestamp = aTimestampMgr.getCurrentDateTimeUTC ();

        // Records the failed attempt and schedules the next retry, without checking any limit. Only
        // called by "onFailed", which decides if the retry limit is reached
        final Consumer <String> onRetry = sErrMsg -> {
          aOutboundAttemptMgr.create (sTxID,
                                      sAS4MessageID,
                                      aAS4Timestamp,
                                      (String) null,
                                      (Integer) null,
                                      EAttemptStatus.FAILED,
                                      sErrMsg,
                                      aSendingReport.getAsJsonString ());
          final OffsetDateTime aNextRetry = BackoffCalculator.calculateNextRetry (nNewAttemptCount,
                                                                                  APCoreConfig.getRetrySendingInitialBackoff (),
                                                                                  APCoreConfig.getRetrySendingBackoffMultiplier (),
                                                                                  APCoreConfig.getRetrySendingMaxBackoff ());
          aOutboundTxMgr.updateStatusAndRetry (sTxID, EOutboundStatus.FAILED, nNewAttemptCount, aNextRetry, sErrMsg);
        };

        // Callback on permanent failure
        final Consumer <String> onPermanentFailure = sErrMsg -> {
          aOutboundAttemptMgr.create (sTxID,
                                      sAS4MessageID,
                                      aAS4Timestamp,
                                      (String) null,
                                      (Integer) null,
                                      EAttemptStatus.FAILED,
                                      sErrMsg,
                                      aSendingReport.getAsJsonString ());
          aOutboundTxMgr.updateStatusAndRetry (sTxID,
                                               EOutboundStatus.PERMANENTLY_FAILED,
                                               nNewAttemptCount,
                                               (OffsetDateTime) null,
                                               sErrMsg);

          // Notify
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onOutboundPermanentSendingFailure (aTx, sErrMsg);
        };

        // Callback on recoverable error - fails permanently once the maximum number of attempts is
        // reached, so that a permanent problem (e.g. an untrusted SMP certificate) cannot keep a
        // transaction in the retry loop forever. An MLS is retried beyond that up to a maximum age
        // (PNP Rule MLS-4)
        final Consumer <String> onFailed = sErrMsg -> {
          if (isRetryExhausted (aTx.getTransactionType (),
                                nNewAttemptCount,
                                APCoreConfig.getRetrySendingMaxAttempts (),
                                aTimestampMgr.getCurrentDateTimeUTC (),
                                aTx.getCreatedDT (),
                                APCoreConfig.getMlsSendingRetryMaxDuration ()))
            onPermanentFailure.accept (sErrMsg);
          else
            onRetry.accept (sErrMsg);
        };

        // Callback on a rejection by a circuit breaker. Nothing was tried at all, so this must not
        // consume a retry attempt - otherwise a transaction can end up permanently failed without
        // a single real attempt. No sending attempt row is created either, for the same reason;
        // the reason is visible in the transaction error details and in the sending report
        final BiConsumer <String, Duration> onCircuitOpen = (sErrMsg, aRemainingDelay) -> {
          final Duration aMaxDeferDuration = APCoreConfig.getCircuitBreakerDeferMaxDuration ();
          final OffsetDateTime aNextRetry = getCircuitBreakerNextRetryDT (aTimestampMgr.getCurrentDateTimeUTC (),
                                                                          aTx.getCreatedDT (),
                                                                          aRemainingDelay,
                                                                          APCoreConfig.getRetrySchedulerInterval (),
                                                                          aMaxDeferDuration);
          if (aNextRetry == null)
          {
            LOGGER.warn (sRealLogPrefix +
                         "Outbound transaction '" +
                         sTxID +
                         "' is older than " +
                         aMaxDeferDuration +
                         " and was deferred by a circuit breaker again - counting this as a regular attempt now");
            onFailed.accept (sErrMsg);
            return;
          }

          LOGGER.warn (sRealLogPrefix +
                       sErrMsg +
                       " - outbound transaction '" +
                       sTxID +
                       "' is retried at " +
                       aNextRetry +
                       " without consuming a retry attempt (attempt count stays at " +
                       aTx.getAttemptCount () +
                       ")");

          // The attempt count is left unchanged, because nothing was tried
          aOutboundTxMgr.updateStatusAndRetry (sTxID,
                                               EOutboundStatus.FAILED,
                                               aTx.getAttemptCount (),
                                               aNextRetry,
                                               sErrMsg);
        };

        if (sRequestedAS4MessageIDError != null)
        {
          LOGGER.error (sRealLogPrefix + sRequestedAS4MessageIDError);
          aSendingReport.setAS4SendingError (sRequestedAS4MessageIDError);
          onPermanentFailure.accept (sRequestedAS4MessageIDError);
          return aSendingReport;
        }

        // Add all information from the transaction into the sending report as soon as possible so
        // that users can leverage it
        aSendingReport.setSBDHInstanceIdentifier (aTx.getSbdhInstanceID ());
        aSendingReport.setCountryC1 (aTx.getC1CountryCode ());

        // Convert all identifiers to structured data - that should have been
        // verified before
        final IParticipantIdentifier aSenderID = aIF.parseParticipantIdentifier (aTx.getSenderID ());
        if (aSenderID == null)
          throw new IllegalStateException ("Failed to parse sender participant identifier '" +
                                           aTx.getSenderID () +
                                           "'");
        aSendingReport.setSenderID (aSenderID);

        final IParticipantIdentifier aReceiverID = aIF.parseParticipantIdentifier (aTx.getReceiverID ());
        if (aReceiverID == null)
          throw new IllegalStateException ("Failed to parse receiver participant identifier '" +
                                           aTx.getReceiverID () +
                                           "'");
        aSendingReport.setReceiverID (aReceiverID);

        // The effective receiver may switch to the default SPID if an MLS fallback applies (see
        // MLS SPOG section 5.4)
        IParticipantIdentifier aEffectiveReceiverID = aReceiverID;

        // Determine the effective MLS fallback. For MLS responses that are retried via the two-arg
        // overload (e.g. by the RetryScheduler) no explicit fallback is passed, so it is
        // reconstructed here: the default SPID always shares the MLS receiver's Main ID (MLS SPOG
        // section 5.1), so it can be derived from the receiver itself.
        MlsSmpFallback aEffectiveMlsFallback = aMlsFallback;
        if (aEffectiveMlsFallback == null && aTx.getTransactionType () == ETransactionType.MLS_RESPONSE)
        {
          final IParticipantIdentifier aDefaultSpid = _deriveDefaultSpidReceiver (aReceiverID, aIF);
          if (aDefaultSpid != null)
          {
            // Best-effort: resolve the referenced business document SBDH for notification purposes
            String sRefSbdhInstanceID = aTx.getSbdhInstanceID ();
            final String sInboundTxID = aTx.getMlsInboundTransactionID ();
            if (StringHelper.isNotEmpty (sInboundTxID))
            {
              final var aInboundTx = aInboundTxMgr.getByID (sInboundTxID);
              if (aInboundTx != null)
                sRefSbdhInstanceID = aInboundTx.getSbdhInstanceID ();
            }
            aEffectiveMlsFallback = new MlsSmpFallback (aDefaultSpid, sRefSbdhInstanceID);
          }
        }

        final IDocumentTypeIdentifier aDocTypeID = aIF.parseDocumentTypeIdentifier (aTx.getDocTypeID ());
        if (aDocTypeID == null)
          throw new IllegalStateException ("Failed to parse document type identifier '" + aTx.getDocTypeID () + "'");
        aSendingReport.setDocTypeID (aDocTypeID);

        final IProcessIdentifier aProcessID = aIF.parseProcessIdentifier (aTx.getProcessID ());
        if (aProcessID == null)
          throw new IllegalStateException ("Failed to parse process identifier '" + aTx.getProcessID () + "'");
        aSendingReport.setProcessID (aProcessID);

        // Avoid message is taken by another thread
        aOutboundTxMgr.updateStatus (sTxID, EOutboundStatus.SENDING);

        // Hoisted out of the SMP span scope so the AS4 send section can read them
        X509Certificate aReceiverCertOut = null;
        String sReceiverAPURLOut = null;
        String sReceiverTechnicalContactOut = null;

        // This guard checks, that this never happens in production
        if (APCoreConfig.isOutboundDevLoopbackEnabled ())
        {
          // Get our own, hard coded AP endpoint URL
          final String sAPURL = APCoreConfig.getPhase4EndpointAddress ();
          if (StringHelper.isEmpty (sAPURL))
          {
            final String sMsg = "Outbound dev loopback requires configuration property '" +
                                APConfigurationProperties.PHASE4_ENDPOINT_ADDRESS +
                                "' to be set";
            aSendingReport.setLookupError (sMsg);
            onPermanentFailure.accept (sMsg);
            return aSendingReport;
          }

          // Use the public certificate from our private key
          final KeyStore.PrivateKeyEntry aPKE = AS4CryptoFactoryConfiguration.getDefaultInstance ()
                                                                             .getPrivateKeyEntry ();
          if (aPKE == null || !(aPKE.getCertificate () instanceof final X509Certificate aOwnCert))
          {
            final String sMsg = "Outbound dev loopback could not load this AP's own certificate from the AS4 keystore";
            aSendingReport.setLookupError (sMsg);
            onPermanentFailure.accept (sMsg);
            return aSendingReport;
          }

          aReceiverCertOut = aOwnCert;
          sReceiverAPURLOut = sAPURL;

          aSendingReport.setC3Cert (aReceiverCertOut);
          aSendingReport.setC3EndpointURL (sReceiverAPURLOut);
          aSendingReport.setC3TechnicalContact ("Outbound dev loopback");
          aSendingReport.setLookupDurationMillis (0);

          LOGGER.warn (sRealLogPrefix +
                       "Outbound dev loopback is enabled; bypassing SMP lookup and sending receiver '" +
                       aTx.getReceiverID () +
                       "' to this AP endpoint '" +
                       sReceiverAPURLOut +
                       "'");
        }
        else
        {
          // Perform SMP lookup for the primary (effective) receiver
          SmpLookupResult aLookupResult = _performSmpLookup (sRealLogPrefix,
                                                             aEffectiveReceiverID,
                                                             aDocTypeID,
                                                             aProcessID,
                                                             aSMLInfo,
                                                             aSendingReport);

          // MLS SPOG section 5.4: if the custom MLS_TO receiver is not reachable, notify and fall
          // back to the default SPID receiver
          if (aLookupResult.state () == ESmpLookupState.NOT_REGISTERED &&
              aEffectiveMlsFallback != null &&
              !aEffectiveReceiverID.hasSameContent (aEffectiveMlsFallback.getFallbackReceiverID ()))
          {
            LOGGER.warn (sRealLogPrefix +
                         "The custom MLS receiver '" +
                         aEffectiveReceiverID.getURIEncoded () +
                         "' is not reachable via SMP - falling back to the default SPID receiver '" +
                         aEffectiveMlsFallback.getFallbackReceiverID ().getURIEncoded () +
                         "'");

            // Notify registered handlers about the special MLS_TO fallback
            for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
              aHandler.onSpecialMlsToNotReachable (sTxID,
                                                   aEffectiveMlsFallback.getReferencedSbdhInstanceID (),
                                                   aEffectiveReceiverID.getURIEncoded (),
                                                   aEffectiveMlsFallback.getFallbackReceiverID ().getURIEncoded ());

            // Retry the lookup against the default SPID receiver
            aEffectiveReceiverID = aEffectiveMlsFallback.getFallbackReceiverID ();
            aSendingReport.setReceiverID (aEffectiveReceiverID);
            aLookupResult = _performSmpLookup (sRealLogPrefix,
                                               aEffectiveReceiverID,
                                               aDocTypeID,
                                               aProcessID,
                                               aSMLInfo,
                                               aSendingReport);
          }

          if (aLookupResult.state () != ESmpLookupState.SUCCESS)
          {
            final String sErrMsg = aLookupResult.errorMessage ();
            if (aLookupResult.state () == ESmpLookupState.CIRCUIT_OPEN)
            {
              // The SMP was not contacted at all - queue and retry without consuming an attempt
              onCircuitOpen.accept (sErrMsg, aLookupResult.remainingDelay ());
            }
            else
              if (aLookupResult.state () == ESmpLookupState.RETRY)
              {
                // Transient error - queue and retry the same receiver, up to the retry limit
                onFailed.accept (sErrMsg);
              }
              else
                if (aEffectiveMlsFallback != null)
                {
                  // MLS SPOG section 5.4: the (default SPID) MLS receiver is not reachable - queue
                  // and retry per PNP Rule MLS-4, up to the maximum age of an MLS
                  onFailed.accept (sErrMsg);
                }
                else
                {
                  // Regular document: the participant or service is not registered - permanent
                  // failure
                  onPermanentFailure.accept (sErrMsg);
                }
            return aSendingReport;
          }

          aReceiverCertOut = aLookupResult.receiverCert ();
          sReceiverAPURLOut = aLookupResult.receiverAPURL ();
          sReceiverTechnicalContactOut = aLookupResult.receiverTechnicalContact ();
        }

        // Final aliases — the SMP scope hoisted these as nullable locals so they remain visible
        // here; at this point they are guaranteed non-null because every failure path inside the
        // SMP scope returns out of the method.
        final X509Certificate aReceiverCert = aReceiverCertOut;
        final String sReceiverAPURL = sReceiverAPURLOut;
        final String sReceiverTechnicalContact = sReceiverTechnicalContactOut;

        final StopWatch aSendingSW = StopWatch.createdStarted ();
        final String sCircuitBreakerKeyAP = "ap$" + sReceiverAPURL;
        if (CircuitBreakerManager.tryAcquirePermit (sCircuitBreakerKeyAP))
        {
          // The permit was acquired, so from here on exactly one result must be recorded on
          // every code path - see the comment in _performSmpLookup
          boolean bResultRecorded = false;
          try
          {
            // Only add it here to the sending report, otherwise the interpretation
            // of the report gets
            // more difficult
            aSendingReport.setSenderPartyID (sC2SeatID);
            aSendingReport.setAS4MessageID (sAS4MessageID);
            aSendingReport.setAS4SendingDT (aAS4Timestamp);

            // In Peppol the AS4 Conversation ID has no specific meaning, so no need to pass that in
            final String sAS4ConversationID = MessageHelperMethods.createRandomConversationID ();
            aSendingReport.setAS4ConversationID (sAS4ConversationID);

            final TrustedCAChecker aAPCAChecker = ePeppolStage.isProduction () ? PeppolTrustedCA.peppolProductionAP ()
                                                                               : PeppolTrustedCA.peppolTestAP ();

            PeppolReportingItem aReportingItem = null;
            // The C1 participant identifier is the End User of an outbound transaction
            // Important: the same entity must be counted only once
            final String sReportingEndUserID = APPeppolReportingHelper.getEffectiveEndUserID (aSenderID);
            try
            {
              // Actual sending using Phase4PeppolSender
              final Phase4PeppolHttpClientSettings aHCS = createSendingHttpClientSettings ();
              final HttpRetrySettings aHttpRetrySettings = createSendingHttpRetrySettings ();

              final EAS4UserMessageSendResult eResult;

              final Wrapper <Phase4Exception> aCaughtSendingEx = new Wrapper <> ();
              switch (aTx.getSourceType ())
              {
                case PAYLOAD_ONLY:
                {
                  final var aBuilder = Phase4PeppolSender.builder ()
                                                         .httpClientFactory (aHCS)
                                                         .httpRetrySettings (aHttpRetrySettings)
                                                         // AS4 input
                                                         .messageID (sAS4MessageID)
                                                         .conversationID (sAS4ConversationID)
                                                         .sendingDateTime (aAS4Timestamp)
                                                         // Peppol IDs
                                                         .senderParticipantID (aSenderID)
                                                         .receiverParticipantID (aEffectiveReceiverID)
                                                         .documentTypeID (aDocTypeID)
                                                         .processID (aProcessID)
                                                         .countryC1 (aTx.getC1CountryCode ())
                                                         .senderPartyID (sC2SeatID)
                                                         .sbdhInstanceIdentifier (aTx.getSbdhInstanceID ())
                                                         // Certificate stuff
                                                         .peppolAP_CAChecker (aAPCAChecker)
                                                         .endpointDetailProvider (new AS4EndpointDetailProviderConstant (aReceiverCert,
                                                                                                                         sReceiverAPURL,
                                                                                                                         sReceiverTechnicalContact))
                                                         .certificateConsumer ((aAPCertificate,
                                                                                aCheckDT,
                                                                                eCertCheckResult) -> {
                                                           // Take specifically the AP certificate
                                                           // verification
                                                           aSendingReport.setC3CertCheckDT (aCheckDT);
                                                           aSendingReport.setC3CertCheckResult (eCertCheckResult);
                                                         })
                                                         // Response stuff
                                                         .rawResponseConsumer (aSendingReport::setRawHttpResponse)
                                                         .signalMsgConsumer ((aSignalMsg, aMessageMetadata, aState) -> {
                                                           aSendingReport.setAS4ReceivedSignalMsg (aSignalMsg);
                                                         });

                  // Add the optional SBDH parameters required for e.g. PDF sending
                  if (StringHelper.isNotEmpty (aTx.getSbdhStandard ()))
                    aBuilder.sbdhStandard (aTx.getSbdhStandard ());
                  if (StringHelper.isNotEmpty (aTx.getSbdhTypeVersion ()))
                    aBuilder.sbdhTypeVersion (aTx.getSbdhTypeVersion ());
                  if (StringHelper.isNotEmpty (aTx.getSbdhType ()))
                    aBuilder.sbdhType (aTx.getSbdhType ());

                  // Don't apply MLS params on MLR and MLS itself
                  if (!CPhossAP.isMLR (aDocTypeID, aProcessID) && !CPhossAP.isMLS (aDocTypeID, aProcessID))
                  {
                    // MLS params
                    if (StringHelper.isNotEmpty (aTx.getMlsTo ()))
                    {
                      IParticipantIdentifier aMlsTo = aIF.parseParticipantIdentifier (aTx.getMlsTo ());
                      if (aMlsTo == null)
                        aMlsTo = aIF.createParticipantIdentifierWithDefaultScheme (aTx.getMlsTo ());
                      aBuilder.mlsTo (aMlsTo);
                    }
                    // A per-transaction MLS type overrides the configured one
                    final EPeppolMLSType eTxMlsType = aTx.getMlsType ();
                    aBuilder.mlsType (eTxMlsType != null ? eTxMlsType : APCoreConfig.getMlsType ());
                  }

                  // Set the main payload
                  final String sPayloadMimeType = aTx.getPayloadMimeType ();
                  if (CMimeType.APPLICATION_PDF.getAsStringWithoutParameters ().equals (sPayloadMimeType))
                  {
                    // Send PDF - must fit into a byte array due to XML constraints
                    final byte [] aPDFBytes = aDocPayloadMgr.readDocument (aTx.getDocumentPath ());
                    aBuilder.payloadBinaryContent (aPDFBytes, CMimeType.APPLICATION_PDF, null);
                  }
                  else
                  {
                    // Add support for other non-XML document types here (e.g. from
                    // SP2SP) if needed

                    // Default is XML
                    if (StringHelper.isNotEmpty (sPayloadMimeType))
                      LOGGER.warn (sRealLogPrefix +
                                   "Ignoring unsupported payload MIME type '" +
                                   sPayloadMimeType +
                                   "' for transaction '" +
                                   sTxID +
                                   "'");

                    // Provide as InputStream to be able to handle larger payloads
                    aBuilder.payload (HasInputStream.multiple (() -> aDocPayloadMgr.openDocumentStreamForRead (aTx.getDocumentPath ())));
                  }

                  eResult = Telemetry.withSpan (CPhossAPOtel.SPAN_OUTBOUND_AS4_SEND,
                                                ETelemetrySpanKind.CLIENT,
                                                aSendSpan -> {
                                                  aSendSpan.setAttribute (CPhossAPOtel.ATTR_RECEIVER_ID,
                                                                          aTx.getReceiverID ());
                                                  return aBuilder.sendMessageAndCheckForReceipt (aCaughtSendingEx::set);
                                                });
                  aSendingReport.setAS4SendingResult (eResult);
                  LOGGER.info (sRealLogPrefix + "Peppol SBDH-building client send result: " + eResult);

                  // Only create the Reporting item if sending actually succeeded. On failure
                  // createPeppolReportingItemAfterSending throws "A Peppol Reporting item can only
                  // be created AFTER sending", which would mask the real transport exception
                  // captured in aCaughtSendingEx and handled below.
                  if (eResult.isSuccess () && aCaughtSendingEx.isNotSet ())
                    aReportingItem = aBuilder.createPeppolReportingItemAfterSending (sReportingEndUserID);
                  break;
                }
                case PREBUILT_SBD:
                {
                  final PeppolSBDHData aSbdData;
                  final MessageDigest aMD = HashHelper.createMessageDigest ();
                  try (final ITelemetrySpan aSbdhSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_OUTBOUND_SBDH_READ,
                                                                             ETelemetrySpanKind.INTERNAL)
                                                                 .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID,
                                                                                sTxID))
                  {
                    boolean bSbdhReadSuccess = false;
                    try
                    {
                      try (final InputStream aFileIS = aDocPayloadMgr.openDocumentStreamForRead (aTx.getDocumentPath ());
                           final CountingInputStream aCountingIS = new CountingInputStream (aFileIS);
                           final DigestInputStream aDigestIS = new DigestInputStream (aCountingIS, aMD))
                      {
                        aSbdData = new PeppolSBDHDataReader (aIF).extractData (aDigestIS);
                        if (aSbdData == null)
                          throw new IllegalStateException ("Failed to read SBDH from file '" +
                                                           aTx.getDocumentPath () +
                                                           "'");

                        // Check if the read size matches the stored size
                        final long nReadByteCount = aCountingIS.getBytesRead ();
                        if (nReadByteCount != aTx.getDocumentSize ())
                          throw new IllegalStateException ("The size of the SBDH from file '" +
                                                           aTx.getDocumentPath () +
                                                           "' was stored to be " +
                                                           aTx.getDocumentSize () +
                                                           " but " +
                                                           nReadByteCount +
                                                           " bytes were read now");

                        // Check if the read digest matches the stored digest
                        final String sReadHash = HashHelper.getDigestHex (aMD);
                        if (!sReadHash.equals (aTx.getDocumentHash ()))
                          throw new IllegalStateException ("The hash of the SBDH from file '" +
                                                           aTx.getDocumentPath () +
                                                           "' was stored to be '" +
                                                           aTx.getDocumentHash () +
                                                           "' but the re-read document now creates the hash '" +
                                                           sReadHash +
                                                           "'");
                      }
                      bSbdhReadSuccess = true;
                    }
                    finally
                    {
                      if (!bSbdhReadSuccess)
                        aSbdhSpan.setStatusError (null);
                    }
                  }

                  final var aBuilder = Phase4PeppolSender.sbdhBuilder ()
                                                         .httpClientFactory (aHCS)
                                                         .httpRetrySettings (aHttpRetrySettings)
                                                         // AS4 input
                                                         .messageID (sAS4MessageID)
                                                         .conversationID (sAS4ConversationID)
                                                         .sendingDateTime (aAS4Timestamp)
                                                         // SBD
                                                         .payloadAndMetadata (aSbdData)
                                                         // Remaining IDs
                                                         .senderPartyID (sC2SeatID)
                                                         // Certificate stuff
                                                         .peppolAP_CAChecker (aAPCAChecker)
                                                         .endpointDetailProvider (new AS4EndpointDetailProviderConstant (aReceiverCert,
                                                                                                                         sReceiverAPURL,
                                                                                                                         sReceiverTechnicalContact))
                                                         .certificateConsumer ((aAPCertificate,
                                                                                aCheckDT,
                                                                                eCertCheckResult) -> {
                                                           // Determined by SMP lookup
                                                           aSendingReport.setC3CertCheckDT (aCheckDT);
                                                           aSendingReport.setC3CertCheckResult (eCertCheckResult);
                                                         })
                                                         // Response stuff
                                                         .rawResponseConsumer (aSendingReport::setRawHttpResponse)
                                                         .signalMsgConsumer ((aSignalMsg, aMessageMetadata, aState) -> {
                                                           aSendingReport.setAS4ReceivedSignalMsg (aSignalMsg);
                                                         });
                  eResult = Telemetry.withSpan (CPhossAPOtel.SPAN_OUTBOUND_AS4_SEND,
                                                ETelemetrySpanKind.CLIENT,
                                                aSendSpan -> {
                                                  aSendSpan.setAttribute (CPhossAPOtel.ATTR_RECEIVER_ID,
                                                                          aTx.getReceiverID ());
                                                  return aBuilder.sendMessageAndCheckForReceipt (aCaughtSendingEx::set);
                                                });
                  aSendingReport.setAS4SendingResult (eResult);
                  LOGGER.info (sRealLogPrefix + "Peppol Prebuilt-SBDH client send result: " + eResult);

                  // Only create the Reporting item if sending actually succeeded. On failure
                  // createPeppolReportingItemAfterSending throws "A Peppol Reporting item can only
                  // be created AFTER sending", which would mask the real transport exception
                  // captured in aCaughtSendingEx and handled below.
                  if (eResult.isSuccess () && aCaughtSendingEx.isNotSet ())
                    aReportingItem = aBuilder.createPeppolReportingItemAfterSending (sReportingEndUserID);
                  break;
                }
                default:
                  throw new IllegalStateException ("Unsupported source type " + aTx.getSourceType ());
              }

              aSendingSW.stop ();
              aSendingReport.setAS4SendingDurationMillis (aSendingSW.getMillis ());

              if (eResult.isFailure () || aCaughtSendingEx.isSet ())
              {
                // Maybe some exception occurred in phase4
                final Phase4Exception ex = aCaughtSendingEx.get ();

                LOGGER.error (sRealLogPrefix +
                              "Outbound transaction '" +
                              sTxID +
                              "' could not be sent with phase4. Result code is " +
                              eResult,
                              ex);

                aSendingReport.setAS4SendingError ("An error occurred during the phase4 transmission to '" +
                                                   sReceiverAPURL +
                                                   "'.");
                aSendingReport.setAS4SendingException (ex);
                aSendingReport.setSendingSuccess (false);
                aSendingReport.setOverallSuccess (false);

                // Call after any Sending Report modifications
                final String sErrorMsg = ex != null ? getErrorMessageWithCauses (ex)
                                                    : "Error in AS4 sending with result code " + eResult;
                onFailed.accept (sErrorMsg);
              }
              else
              {
                // On success
                LOGGER.info (sRealLogPrefix + "Outbound transaction '" + sTxID + "' sent successfully with phase4");

                // Sending result may be null
                aSendingReport.setSendingSuccess (true);

                // Store successful attempt
                final String sAS4ReceiptID = aSendingReport.getAS4ReceivedSignalMsg ()
                                                           .getMessageInfo ()
                                                           .getMessageId ();
                aOutboundAttemptMgr.createSuccess (sTxID,
                                                   sAS4MessageID,
                                                   aAS4Timestamp,
                                                   sAS4ReceiptID,
                                                   aSendingReport.getAsJsonString ());

                // Update in DB
                aOutboundTxMgr.updateStatusCompleted (sTxID, EOutboundStatus.SENT);

                // Lifecycle event: outbound sent
                {
                  final OffsetDateTime aCreatedDT = aTx.getCreatedDT ();
                  final Duration aSendingDuration = aCreatedDT != null ? Duration.between (aCreatedDT,
                                                                                           aTimestampMgr.getCurrentDateTimeUTC ())
                                                                       : null;
                  for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
                    aHandler.onOutboundDocumentSent (aTx, aSendingDuration, nNewAttemptCount);
                }

                // Store Reporting data on success only
                final boolean bReportingItemStored;
                if (aReportingItem != null)
                {
                  bReportingItemStored = APPeppolReportingHelper.createOutboundPeppolReportingItem (sTxID,
                                                                                                    aReportingItem)
                                                                .isSuccess ();
                  if (bReportingItemStored)
                    LOGGER.info (sRealLogPrefix + "Successfully stored for Peppol Reporting");
                  else
                    LOGGER.error (sRealLogPrefix + "Failed to store for Peppol Reporting");
                }
                else
                {
                  bReportingItemStored = false;
                  LOGGER.error (sRealLogPrefix +
                                "No Reporting Item could be created so cannot store for Peppol Reporting");
                }

                // Set as last activity
                aSendingReport.setOverallSuccess (bReportingItemStored);
              }
            }
            catch (final Exception ex)
            {
              // Unexpected exception - not a Phase4Exception
              LOGGER.error (sRealLogPrefix + "Outbound sending exception for transaction '" + sTxID + "'", ex);

              aSendingSW.stop ();
              aSendingReport.setAS4SendingError ("Failed to transmit outbound AS4 message to '" + sReceiverAPURL + "'");
              aSendingReport.setAS4SendingException (ex);
              aSendingReport.setAS4SendingDurationMillis (aSendingSW.getMillis ());
              aSendingReport.setSendingSuccess (false);
              aSendingReport.setOverallSuccess (false);

              // Call after any Sending Report modifications
              onFailed.accept (getErrorMessageWithCauses (ex));

              for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
                aHandler.onUnexpectedException ("OutboundOrchestrator.processPendingOutbound",
                                                "Outbound sending exception for transaction '" + sTxID + "'",
                                                ex);
            }

            // Update circuit breaker based on sending result only
            if (aSendingReport.isSendingSuccess ())
              CircuitBreakerManager.recordSuccess (sCircuitBreakerKeyAP);
            else
              CircuitBreakerManager.recordFailure (sCircuitBreakerKeyAP, aSendingReport.getAS4SendingException ());
            bResultRecorded = true;
          }
          finally
          {
            // Unexpected RuntimeException - the permit must not be leaked
            if (!bResultRecorded)
              CircuitBreakerManager.recordFailure (sCircuitBreakerKeyAP);
          }
        }
        else
        {
          // Circuit Breaker not acquired
          aSendingSW.stop ();
          final String sRejectionMsg = CircuitBreakerManager.getRejectionMessage (sCircuitBreakerKeyAP,
                                                                                  "AP access to '" +
                                                                                                        sReceiverAPURL +
                                                                                                        "'");
          aSendingReport.setAS4SendingError (sRejectionMsg);
          aSendingReport.setAS4SendingDurationMillis (aSendingSW.getMillis ());
          aSendingReport.setSendingSuccess (false);
          aSendingReport.setOverallSuccess (false);

          // Call after any Sending Report modifications. The AP was not contacted at all, so this
          // must not consume a retry attempt either
          onCircuitOpen.accept (sRejectionMsg, CircuitBreakerManager.getRemainingDelay (sCircuitBreakerKeyAP));
        }
      }
      catch (final RuntimeException ex)
      {
        // Catch-all so the span captures unexpected runtime errors that bypass the inner handlers
        aSpan.recordException (ex);
        aSendingReport.setOverallSuccess (false);
        throw ex;
      }
      finally
      {
        // Finalize overall stuff
        aOverallSW.stop ();
        aSendingReport.setOverallDurationMillis (aOverallSW.getMillis ());

        if (aSendingReport.isOverallSuccess ())
          aSpan.setStatusOk ();
        else
          aSpan.setStatusError (null);
      }
    }
    finally
    {
      // Don't forget to clean up
      Phase4LogCustomizer.clearThreadLocals ();
    }

    return aSendingReport;
  }
}
