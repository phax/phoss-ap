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
package com.helger.phoss.ap.core.mls;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.concurrent.CompletableFuture;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.base.log.LogEscapeHelper;
import com.helger.base.state.ESuccess;
import com.helger.base.string.StringHelper;
import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.peppol.mls.PeppolMLSBuilder;
import com.helger.peppol.mls.PeppolMLSMarshaller;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.IIdentifierFactory;
import com.helger.peppolid.peppol.doctype.EPredefinedDocumentTypeIdentifier;
import com.helger.peppolid.peppol.process.EPredefinedProcessIdentifier;
import com.helger.peppolid.peppol.spis.SPIDHelper;
import com.helger.phase4.peppol.Phase4PeppolSendingReport;
import com.helger.photon.io.PhotonWorkerPool;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EMlsReceptionStatus;
import com.helger.phoss.ap.api.codelist.ESourceType;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.mgr.IDocumentForwarder;
import com.helger.phoss.ap.api.mgr.IDocumentPayloadManager;
import com.helger.phoss.ap.api.model.ForwardableDocument;
import com.helger.phoss.ap.api.model.ForwardingResult;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.MlsOutcome;
import com.helger.phoss.ap.api.otel.CPhossAPOtel;
import com.helger.phoss.ap.basic.APBasicConfig;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.helper.HashHelper;
import com.helger.phoss.ap.core.outbound.MlsSmpFallback;
import com.helger.phoss.ap.core.outbound.OutboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;
import com.helger.telemetry.ETelemetrySpanKind;
import com.helger.telemetry.ITelemetrySpan;
import com.helger.telemetry.Telemetry;

/**
 * Handler for Peppol Message Level Status (MLS) responses. Responsible for creating outbound MLS
 * response transactions for inbound documents and for correlating incoming MLS responses to
 * previously sent outbound transactions.
 *
 * @author Philip Helger
 */
public final class MlsHandler
{
  private static final Logger LOGGER = LoggerFactory.getLogger (MlsHandler.class);

  private MlsHandler ()
  {}

  /**
   * Dispatch a copy of a self-generated MLS to the configured MLS copy sink. This is a
   * fire-and-forget dispatch: it never influences the MLS sending to C2 and never touches the
   * inbound transaction status. Nothing happens at all if no sink is configured.
   *
   * @param aMlsTx
   *        The outbound transaction of the MLS. May not be <code>null</code>.
   * @param eResponseCode
   *        The MLS response code, for the log messages and the telemetry span. May not be
   *        <code>null</code>.
   * @since 0.12.0
   */
  private static void _forwardMlsCopy (@NonNull final IOutboundTransaction aMlsTx,
                                       @NonNull final EPeppolMLSResponseCode eResponseCode)
  {
    final IDocumentForwarder aForwarder = APCoreMetaManager.getMlsCopyForwarderOrNull ();
    if (aForwarder == null)
    {
      // Not configured - stay silent
      return;
    }

    // Resolve the received business document the MLS answers, so that the sink can link the copy
    IInboundTransaction aAnsweredInboundTx = null;
    final String sAnsweredInboundTxID = aMlsTx.getMlsInboundTransactionID ();
    if (StringHelper.isNotEmpty (sAnsweredInboundTxID))
    {
      aAnsweredInboundTx = APJdbcMetaManager.getInboundTransactionMgr ().getByID (sAnsweredInboundTxID);
      if (aAnsweredInboundTx == null)
        LOGGER.warn ("The inbound transaction '" +
                     sAnsweredInboundTxID +
                     "' answered by the MLS of outbound transaction '" +
                     aMlsTx.getID () +
                     "' could not be found");
    }

    final ForwardableDocument aDocument = ForwardableDocument.fromOutboundMlsCopy (aMlsTx, aAnsweredInboundTx);

    PhotonWorkerPool.getInstance ().run ("forward-mls-copy", () -> {
      try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_MLS_FORWARD_COPY,
                                                             ETelemetrySpanKind.PRODUCER)
                                                 .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID, aMlsTx.getID ())
                                                 .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                                aMlsTx.getSbdhInstanceID ())
                                                 .setAttribute (CPhossAPOtel.ATTR_MLS_RESPONSE_CODE,
                                                                eResponseCode.getID ()))
      {
        try
        {
          final ForwardingResult aResult = aForwarder.forwardDocument (aDocument);
          if (aResult.isSuccess ())
          {
            LOGGER.info ("Forwarded the copy of the MLS (" +
                         eResponseCode.getID () +
                         ") of outbound transaction '" +
                         aMlsTx.getID () +
                         "'");
            aSpan.setStatusOk ();
          }
          else
          {
            LOGGER.warn ("Failed to forward the copy of the MLS (" +
                         eResponseCode.getID () +
                         ") of outbound transaction '" +
                         aMlsTx.getID () +
                         "': " +
                         aResult.getErrorDetails ());
            aSpan.setStatusError (aResult.getErrorDetails ());
          }
        }
        catch (final Exception ex)
        {
          // Be resilient - this must never influence the MLS sending
          LOGGER.error ("Internal error forwarding the copy of the MLS of outbound transaction '" +
                        aMlsTx.getID () +
                        "'",
                        ex);
          aSpan.recordException (ex);
        }
      }
    });
  }

  /**
   * Create the outbound MLS response transaction for the outcome of an inbound document, if
   * required by the MLS strategy. The MLS is <b>not</b> sent by this method - the caller decides
   * when and on which thread that happens, e.g. via
   * {@link #sendCreatedMlsAsync(MlsCreationResult)}.
   *
   * @param aInboundTx
   *        The inbound transaction. Never <code>null</code>.
   * @param aOutcome
   *        The MLS outcome carrying the response code, optional response text, and optional issues
   *        for rejection responses. Never <code>null</code>.
   * @return The creation result, carrying the created outbound MLS transaction. Never
   *         <code>null</code>.
   * @since 0.13.0
   */
  @NonNull
  public static MlsCreationResult createInboundResultMls (@NonNull final IInboundTransaction aInboundTx,
                                                          @NonNull final MlsOutcome aOutcome)
  {
    // Global MLS kill switch
    if (!APCoreConfig.isMlsSendingEnabled ())
    {
      LOGGER.info ("MLS sending is globally disabled - skipping MLS for transaction '" + aInboundTx.getID () + "'");
      return MlsCreationResult.suppressed (aOutcome.getResponseCode ());
    }

    try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_MLS_SEND, ETelemetrySpanKind.PRODUCER)
                                               .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID, aInboundTx.getID ())
                                               .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                              aInboundTx.getSbdhInstanceID ())
                                               .setAttribute (CPhossAPOtel.ATTR_MLS_RESPONSE_CODE,
                                                              aOutcome.getResponseCode ().getID ()))
    {
      return _createInboundResultMls (aInboundTx, aOutcome);
    }
  }

  /**
   * Send an MLS that was previously created by
   * {@link #createInboundResultMls(IInboundTransaction, MlsOutcome)} asynchronously. Nothing
   * happens if the MLS was suppressed or its creation failed.
   *
   * @param aCreationResult
   *        The result of the MLS creation. May not be <code>null</code>.
   * @return The completion of the sending. Never <code>null</code>.
   * @since 0.13.0
   */
  @NonNull
  public static CompletableFuture <Void> sendCreatedMlsAsync (@NonNull final MlsCreationResult aCreationResult)
  {
    if (!aCreationResult.hasMlsTx ())
    {
      // Nothing to send - either suppressed by the MLS strategy or the creation failed
      return CompletableFuture.completedFuture (null);
    }

    return PhotonWorkerPool.getInstance ().run ("send-mls", () -> _sendCreatedMls (aCreationResult));
  }

  /**
   * Handle the outcome of an inbound document by creating an outbound MLS response transaction if
   * required by the MLS strategy, and by sending it right away. The sending happens synchronously
   * on the calling thread.
   *
   * @param aInboundTx
   *        The inbound transaction. Never <code>null</code>.
   * @param aOutcome
   *        The MLS outcome carrying the response code, optional response text, and optional issues
   *        for rejection responses. Never <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  public static ESuccess triggerSendingInboundResultMls (@NonNull final IInboundTransaction aInboundTx,
                                                         @NonNull final MlsOutcome aOutcome)
  {
    // Global MLS kill switch
    if (!APCoreConfig.isMlsSendingEnabled ())
    {
      LOGGER.info ("MLS sending is globally disabled - skipping MLS for transaction '" + aInboundTx.getID () + "'");
      return ESuccess.SUCCESS;
    }

    try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_MLS_SEND, ETelemetrySpanKind.PRODUCER)
                                               .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID, aInboundTx.getID ())
                                               .setAttribute (CPhossAPOtel.ATTR_SBDH_INSTANCE_ID,
                                                              aInboundTx.getSbdhInstanceID ())
                                               .setAttribute (CPhossAPOtel.ATTR_MLS_RESPONSE_CODE,
                                                              aOutcome.getResponseCode ().getID ()))
    {
      final MlsCreationResult aCreationResult = _createInboundResultMls (aInboundTx, aOutcome);
      if (aCreationResult.isFailure ())
        return ESuccess.FAILURE;

      if (aCreationResult.isAlreadyDetermined ())
      {
        // Somebody else answered C2 first - the desired end state holds, so this is no failure
        return ESuccess.SUCCESS;
      }

      if (!aCreationResult.hasMlsTx ())
      {
        // Deliberately not sent - the response code was recorded nevertheless
        return ESuccess.SUCCESS;
      }

      return _sendCreatedMls (aCreationResult);
    }
  }

  /**
   * Claim the single MLS slot of the inbound transaction and create the MLS if the claim was won.
   * This is the shared body of {@link #createInboundResultMls(IInboundTransaction, MlsOutcome)} and
   * {@link #triggerSendingInboundResultMls(IInboundTransaction, MlsOutcome)}, and expects the
   * global MLS kill switch to have been evaluated by the caller.
   * <p>
   * Every MLS of an inbound transaction is created here - the receive path, the retry scheduler,
   * the MLS watchdog, the operations endpoint and the MLS sending endpoint alike - so this is the
   * single place where "exactly one MLS per business document" can be enforced for all of them.
   * </p>
   *
   * @param aInboundTx
   *        The inbound transaction. Never <code>null</code>.
   * @param aOutcome
   *        The MLS outcome. Never <code>null</code>.
   * @return The creation result. Never <code>null</code>.
   */
  @NonNull
  private static MlsCreationResult _createInboundResultMls (@NonNull final IInboundTransaction aInboundTx,
                                                            @NonNull final MlsOutcome aOutcome)
  {
    final IInboundTransactionManager aInboundMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final EPeppolMLSResponseCode eResponseCode = aOutcome.getResponseCode ();

    // Peppol expects exactly one MLS per business document, so the slot is reserved before
    // anything is built. The claim is atomic, which is what a check of the current response code
    // could never be: the transaction at hand is a snapshot that was read before the forwarding,
    // and a Receiver Backend may have reported the outcome in the meantime
    if (aInboundMgr.claimMlsResponseCode (aInboundTx.getID (), eResponseCode).isFailure ())
    {
      LOGGER.info ("An MLS was already determined for the inbound transaction '" +
                   aInboundTx.getID () +
                   "' - not creating a second one for the response code '" +
                   eResponseCode.getID () +
                   "'");
      return MlsCreationResult.alreadyDetermined (eResponseCode);
    }

    MlsCreationResult ret;
    try
    {
      ret = _createClaimedInboundResultMls (aInboundTx, aOutcome);
    }
    catch (final RuntimeException ex)
    {
      // E.g. storing the MLS document or persisting the outbound transaction failed
      final String sMsg = "Failed to create the MLS for inbound transaction '" + aInboundTx.getID () + "'";
      LOGGER.error (sMsg, ex);

      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        aHandler.onUnexpectedException ("MlsHandler._createInboundResultMls", sMsg, ex);
      ret = MlsCreationResult.failure (eResponseCode);
    }

    if (ret.isFailure ())
    {
      // The claim must not outlive a failed creation - the transaction would look answered while
      // nothing was ever sent, and no later attempt could correct that
      if (aInboundMgr.releaseMlsResponseCodeClaim (aInboundTx.getID ()).isFailure ())
        LOGGER.error ("Failed to release the MLS claim of the inbound transaction '" + aInboundTx.getID () + "'");
    }
    return ret;
  }

  /**
   * Create the MLS document, store it and persist the outbound transaction for it. Expects the MLS
   * slot of the inbound transaction to have been claimed by the caller.
   *
   * @param aInboundTx
   *        The inbound transaction. Never <code>null</code>.
   * @param aOutcome
   *        The MLS outcome. Never <code>null</code>.
   * @return The creation result. Never <code>null</code>.
   */
  @NonNull
  private static MlsCreationResult _createClaimedInboundResultMls (@NonNull final IInboundTransaction aInboundTx,
                                                                   @NonNull final MlsOutcome aOutcome)
  {
    final IAPTimestampManager aTimestampMgr = APBasicMetaManager.getTimestampMgr ();
    final IIdentifierFactory aIF = APBasicMetaManager.getIdentifierFactory ();
    final IInboundTransactionManager aInboundMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IOutboundTransactionManager aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IDocumentPayloadManager aDocPayloadMgr = APBasicMetaManager.getDocPayloadMgr ();

    final EPeppolMLSResponseCode eResponseCode = aOutcome.getResponseCode ();
    final EPeppolMLSType eMlsType = aInboundTx.getMlsType ();

    // Determine if we should send MLS
    if (eMlsType == EPeppolMLSType.FAILURE_ONLY && eResponseCode.isSuccess ())
    {
      LOGGER.info ("MLS not required for transaction " +
                   aInboundTx.getID () +
                   " (FAILURE_ONLY, outcome=" +
                   eResponseCode.getID () +
                   ")");
      // The response code is already recorded by the claim - there is no MLS outbound transaction
      // to add to it
      return MlsCreationResult.suppressed (eResponseCode);
    }

    LOGGER.info ("Creating MLS response (" +
                 eResponseCode.getID () +
                 ") for inbound transaction '" +
                 aInboundTx.getID () +
                 "'");

    // Create MLS data structure from MlsOutcome
    final String sSenderPIDValue = SPIDHelper.SPIS_PARTICIPANT_ID_SCHEME + ":" + APCoreConfig.getPeppolOwnerSPID ();
    final IParticipantIdentifier aMLSSenderPID = aIF.createParticipantIdentifierWithDefaultScheme (sSenderPIDValue);
    if (aMLSSenderPID == null)
    {
      // Failed to build PID
      LOGGER.error ("Failed to create MLS sender participant ID with value '" + sSenderPIDValue + "'");
      return MlsCreationResult.failure (eResponseCode);
    }

    // The default SPID receiver is always derived from the sending C2's Seat ID (drop the 3-char
    // prefix). It is the fallback target if a custom MLS_TO is not reachable (MLS SPOG 5.4).
    final String sDefaultSpidValue = SPIDHelper.SPIS_PARTICIPANT_ID_SCHEME +
                                     ":" +
                                     SPIDHelper.getMainIDFromSeatID (aInboundTx.getC2SeatID ());
    final IParticipantIdentifier aDefaultSpidReceiverPID = aIF.createParticipantIdentifierWithDefaultScheme (sDefaultSpidValue);
    if (aDefaultSpidReceiverPID == null)
    {
      // Failed to build PID
      LOGGER.error ("Failed to create default SPID MLS receiver participant ID with value '" + sDefaultSpidValue + "'");
      return MlsCreationResult.failure (eResponseCode);
    }

    // If an MlsTo value is in the DB, it is previously checked and valid
    final IParticipantIdentifier aMLSReceiverPID;
    if (StringHelper.isNotEmpty (aInboundTx.getMlsTo ()))
    {
      // DB value contains meta-scheme, scheme and value
      aMLSReceiverPID = aIF.parseParticipantIdentifier (aInboundTx.getMlsTo ());
      if (aMLSReceiverPID == null)
      {
        // Failed to build PID
        LOGGER.error ("Failed to parse MLS receiver participant ID '" + aInboundTx.getMlsTo () + "'");
        return MlsCreationResult.failure (eResponseCode);
      }
    }
    else
    {
      aMLSReceiverPID = aDefaultSpidReceiverPID;
    }

    final PeppolMLSBuilder aBuilder = aOutcome.getAsMLSBuilder ();
    aBuilder.randomID ()
            .issueDateTimeNow ()
            .senderParticipantID (aMLSSenderPID)
            .receiverParticipantID (aMLSReceiverPID)
            .referenceId (aInboundTx.getSbdhInstanceID ());
    final var aMls = aBuilder.build ();
    if (aMls == null)
    {
      // Failed to build MLS
      LOGGER.error ("Failed to build MLS data structure - see log for details");
      return MlsCreationResult.failure (eResponseCode);
    }

    // Serialize ApplicationResponse to XML
    final byte [] aMlsBytes = new PeppolMLSMarshaller ().getAsBytes (aMls);
    if (aMlsBytes == null)
    {
      // Failed to serialize MLS
      LOGGER.error ("Failed to serialize MLS to bytes - see log for details");
      return MlsCreationResult.failure (eResponseCode);
    }

    LOGGER.info ("Sending MLS from '" +
                 aBuilder.senderParticipantID ().getURIEncoded () +
                 "' to '" +
                 aBuilder.receiverParticipantID ().getURIEncoded () +
                 "'");

    final String sMlsSbdhInstanceID = PeppolSBDHData.createRandomSBDHInstanceIdentifier ();
    final OffsetDateTime aCreationDT = aTimestampMgr.getCurrentDateTimeUTC ();

    // Create an outbound transaction for the MLS response

    // Store MLS document to disk
    final String sDocumentPath = aDocPayloadMgr.storeDocument (APBasicConfig.getStorageOutboundPath (),
                                                               aCreationDT,
                                                               sMlsSbdhInstanceID + ".mls",
                                                               aMlsBytes);

    // MLS can never have an MLS_TO
    final String sMlsTo = null;

    // Create outbound transaction. The SBDH parameters, the custom fields, the MLS type and a
    // requested AS4 message ID do not apply to system-generated MLS responses
    final String sMlsTxID = aOutboundMgr.newTransactionBuilder ()
                                        .transactionType (ETransactionType.MLS_RESPONSE)
                                        .senderID (aMLSSenderPID.getURIEncoded ())
                                        .receiverID (aMLSReceiverPID.getURIEncoded ())
                                        .docTypeID (EPredefinedDocumentTypeIdentifier.PEPPOL_MLS_1_0.getURIEncoded ())
                                        .processID (EPredefinedProcessIdentifier.urn_peppol_edec_mls.getURIEncoded ())
                                        .sbdhInstanceID (sMlsSbdhInstanceID)
                                        .sourceType (ESourceType.PAYLOAD_ONLY)
                                        .documentPath (sDocumentPath)
                                        .documentSize (aMlsBytes.length)
                                        .documentHash (HashHelper.sha256Hex (aMlsBytes))
                                        .c1CountryCode (APCoreConfig.getPeppolOwnerCountryCode ())
                                        .creationDT (aCreationDT)
                                        .mlsTo (sMlsTo)
                                        .mlsInboundTransactionID (aInboundTx.getID ())
                                        .create ();
    final var aMlsTx = aOutboundMgr.getByID (sMlsTxID);
    if (aMlsTx == null)
    {
      LOGGER.error ("Failed to submit outbound transaction");
      return MlsCreationResult.failure (eResponseCode);
    }

    // Update inbound with MLS fields
    if (aInboundMgr.updateMlsFields (aInboundTx.getID (), eResponseCode, sMlsTxID).isFailure ())
      LOGGER.error ("Failed to update MLS fields for inbound transaction '" + aInboundTx.getID () + "'");

    // Provide the default SPID as MLS fallback target in case the custom MLS_TO receiver is not
    // reachable via SMP (MLS SPOG section 5.4).
    final MlsSmpFallback aMlsFallback = new MlsSmpFallback (aDefaultSpidReceiverPID, aInboundTx.getSbdhInstanceID ());
    return MlsCreationResult.created (eResponseCode, aMlsTx, aMlsFallback);
  }

  /**
   * Send an already created MLS: claim it, hand out the optional copy and perform the AS4
   * transmission. Nothing is sent if the in-flight grace period after its creation is over or if it
   * is no longer pending - the retry scheduler sends it then.
   *
   * @param aCreationResult
   *        The result of the MLS creation, which must carry an outbound MLS transaction. May not be
   *        <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  private static ESuccess _sendCreatedMls (@NonNull final MlsCreationResult aCreationResult)
  {
    final IOutboundTransaction aMlsTx = aCreationResult.mlsTx ();
    final EPeppolMLSResponseCode eResponseCode = aCreationResult.responseCode ();
    final MlsSmpFallback aMlsFallback = aCreationResult.smpFallback ();
    if (aMlsTx == null || eResponseCode == null || aMlsFallback == null)
    {
      LOGGER.error ("The MLS creation result contains no outbound transaction that could be sent");
      return ESuccess.FAILURE;
    }

    // The retry scheduler claims an in-flight transaction only after the grace period, so a
    // sending that waited longer than that in the worker pool must leave the MLS to it. The claim
    // checks the creation date time atomically
    if (APJdbcMetaManager.getOutboundTransactionMgr ()
                         .claimForSending (aMlsTx.getID (), APCoreConfig.getRecoveryGracePeriodInFlight ())
                         .isFailure ())
    {
      LOGGER.info ("The MLS of outbound transaction '" +
                   aMlsTx.getID () +
                   "' is no longer pending or was created before the in-flight grace period - leaving it to the retry scheduler");
      return ESuccess.SUCCESS;
    }

    // Optionally hand C4 a copy of the MLS we are about to send - AP, AB and RE alike
    _forwardMlsCopy (aMlsTx, eResponseCode);

    // Perform actual sending
    final Phase4PeppolSendingReport aSendingReport = OutboundOrchestrator.processPendingOutbound ("[SubmitMLS] ",
                                                                                                  aMlsTx,
                                                                                                  aMlsFallback);
    return ESuccess.valueOf (aSendingReport.isOverallSuccess ());
  }

  /**
   * Correlate an incoming MLS to a previous outbound transaction. Only the first MLS received for an
   * outbound transaction is correlated, as only that one needs to be considered according to the
   * Peppol specifications. Every later MLS is ignored: the outbound transaction is not modified, the
   * inbound MLS is not linked to it and no lifecycle event is fired. If the same inbound MLS is
   * correlated again - when its processing is resumed after the receiving instance stopped
   * unexpectedly - the correlation is completed again and the lifecycle event is fired again.
   *
   * @param sLogPrefix
   *        Log prefix. Never <code>null</code>.
   * @param sSbdhInstanceID
   *        SBDH Instance ID. May not be <code>null</code>.
   * @param eResponseCode
   *        The MLS response code received. May not be <code>null</code>.
   * @param aMlsAS4ReceivedDT
   *        The MLS AS4 receiving date time for the SLR. May not be <code>null</code>.
   * @param sMlsID
   *        The MLS document ID received. May not be <code>null</code>.
   * @param sMlsInboundTransactionID
   *        The transaction ID of the inbound MLS transaction. May not be <code>null</code>.
   * @return {@link ESuccess#FAILURE} if the MLS could not be correlated, {@link ESuccess#SUCCESS}
   *         if it was correlated or if it was ignored because it is not the first MLS for the
   *         outbound transaction.
   */
  @NonNull
  public static ESuccess handleIncomingMls (@NonNull final String sLogPrefix,
                                            @NonNull final String sSbdhInstanceID,
                                            @NonNull final EPeppolMLSResponseCode eResponseCode,
                                            @NonNull final OffsetDateTime aMlsAS4ReceivedDT,
                                            @Nullable final String sMlsID,
                                            @NonNull final String sMlsInboundTransactionID)
  {
    LOGGER.info (sLogPrefix +
                 "Received MLS response (" +
                 eResponseCode.getID () +
                 ") for SBDH '" +
                 LogEscapeHelper.getEscaped (sSbdhInstanceID) +
                 "'");

    final IOutboundTransactionManager aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundTransaction aTx = aOutboundMgr.getBySbdhInstanceID (sSbdhInstanceID);
    if (aTx == null)
    {
      LOGGER.warn (sLogPrefix +
                   "No outbound transaction found for SBDH '" +
                   LogEscapeHelper.getEscaped (sSbdhInstanceID) +
                   "'");
      return ESuccess.FAILURE;
    }

    final EMlsReceptionStatus eMlsStatus = switch (eResponseCode)
    {
      case ACCEPTANCE -> EMlsReceptionStatus.RECEIVED_AP;
      case ACKNOWLEDGING -> EMlsReceptionStatus.RECEIVED_AB;
      case REJECTION -> EMlsReceptionStatus.RECEIVED_RE;
    };

    // Store in DB - only the first MLS wins
    if (aOutboundMgr.updateMlsStatus (aTx.getID (), eMlsStatus, aMlsAS4ReceivedDT, sMlsID, sMlsInboundTransactionID)
                    .isFailure ())
    {
      // Re-read, because another MLS may have won in the meantime
      final IOutboundTransaction aCurrentTx = aOutboundMgr.getByID (aTx.getID ());
      if (aCurrentTx != null && sMlsInboundTransactionID.equals (aCurrentTx.getMlsInboundTransactionID ()))
      {
        // This MLS itself won before - its processing is resumed after the receiving instance
        // stopped unexpectedly. The correlation is completed again, including the lifecycle event,
        // because it is unknown whether it was fired before
        LOGGER.info (sLogPrefix +
                     "The MLS response of inbound transaction '" +
                     sMlsInboundTransactionID +
                     "' was already stored for outbound transaction '" +
                     aTx.getID () +
                     "' - completing the correlation again");
      }
      else
      {
        final EMlsReceptionStatus eCurrentMlsStatus = aCurrentTx == null ? null : aCurrentTx.getMlsStatus ();
        if (eCurrentMlsStatus == EMlsReceptionStatus.RECEIVED_AP ||
            eCurrentMlsStatus == EMlsReceptionStatus.RECEIVED_AB ||
            eCurrentMlsStatus == EMlsReceptionStatus.RECEIVED_RE)
        {
          LOGGER.warn (sLogPrefix +
                       "Ignoring the MLS response (" +
                       eResponseCode.getID () +
                       ") of inbound transaction '" +
                       sMlsInboundTransactionID +
                       "' for outbound transaction '" +
                       aTx.getID () +
                       "', because an MLS was already received for it with status '" +
                       eCurrentMlsStatus.getID () +
                       "' from inbound transaction '" +
                       aCurrentTx.getMlsInboundTransactionID () +
                       "' - only the first MLS is considered");
          return ESuccess.SUCCESS;
        }
        return ESuccess.FAILURE;
      }
    }
    else
    {
      LOGGER.info (sLogPrefix +
                   "Updated MLS status for transaction '" +
                   aTx.getID () +
                   "' to '" +
                   eMlsStatus.getID () +
                   "'");
    }

    // Remember the correlation on the inbound MLS, so that the forwarding (also a later retry) can
    // tell a correlated MLS apart from an uncorrelated one
    if (APJdbcMetaManager.getInboundTransactionMgr ()
                         .updateMlsCorrelatedOutboundTransactionID (sMlsInboundTransactionID, aTx.getID ())
                         .isFailure ())
      LOGGER.warn (sLogPrefix +
                   "Failed to store the correlated outbound transaction '" +
                   aTx.getID () +
                   "' on the inbound MLS transaction '" +
                   sMlsInboundTransactionID +
                   "'");

    // Compute round-trip duration if the original outbound send completion timestamp is known
    final OffsetDateTime aOutboundCompletedDT = aTx.getCompletedDT ();
    final Duration aRoundTrip = aOutboundCompletedDT != null ? Duration.between (aOutboundCompletedDT,
                                                                                 aMlsAS4ReceivedDT) : null;
    for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
      aHandler.onInboundMLSCorrelated (sMlsInboundTransactionID,
                                       aTx,
                                       eResponseCode,
                                       eMlsStatus,
                                       sMlsID,
                                       aMlsAS4ReceivedDT,
                                       aRoundTrip);

    return ESuccess.SUCCESS;
  }
}
