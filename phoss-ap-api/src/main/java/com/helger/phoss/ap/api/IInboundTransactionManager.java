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

import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.annotation.Nonnegative;
import com.helger.base.state.ESuccess;
import com.helger.collection.commons.ICommonsList;
import com.helger.peppol.mls.EPeppolMLSResponseCode;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.EVerificationResult;
import com.helger.phoss.ap.api.model.IInboundTransaction;

/**
 * Manager interface for creating and querying inbound transactions.
 *
 * @author Philip Helger
 */
public interface IInboundTransactionManager
{
  /**
   * Create a new inbound transaction in state 'pending'.
   *
   * @param sIncomingID
   *        The phase4 Incoming ID. Never <code>null</code>.
   * @param sC2SeatID
   *        Peppol Seat ID of the sending AP (C2). Never <code>null</code>.
   * @param sC3SeatID
   *        Peppol Seat ID of the receiving AP (C3). Never <code>null</code>.
   * @param sSigningCertCN
   *        Subject name of the signing certificate of C2 as RFC 2253 distinguished name. Never
   *        <code>null</code>.
   * @param sSenderID
   *        Peppol Participant ID of the sender. Never <code>null</code>.
   * @param sReceiverID
   *        Peppol Participant ID of the receiver. Never <code>null</code>.
   * @param sDocTypeID
   *        Peppol Document Type Identifier. Never <code>null</code>.
   * @param sProcessID
   *        Peppol Process Identifier. Never <code>null</code>.
   * @param sDocumentPath
   *        Absolute path to the document file on disk. Never <code>null</code>.
   * @param nDocumentSize
   *        Size of the document in bytes. Must be &ge; 0.
   * @param sDocumentHash
   *        SHA-256 hash of the document. Never <code>null</code>.
   * @param sAS4MessageID
   *        The AS4 Message ID. Never <code>null</code>.
   * @param aAS4Timestamp
   *        The AS4 MessageInfo/Timestamp (UTC). Never <code>null</code>.
   * @param sSbdhInstanceID
   *        The SBDH Instance Identifier. Never <code>null</code>.
   * @param sC1CountryCode
   *        The C1 country code. Never <code>null</code>.
   * @param bIsDuplicateAS4
   *        Whether this is a duplicate on the AS4 Message ID level.
   * @param bIsDuplicateSBDH
   *        Whether this is a duplicate on the SBDH Instance Identifier level.
   * @param sMlsTo
   *        Optional MLS_TO target participant ID. In the form scheme::value. May be
   *        <code>null</code>.
   * @param eMlsType
   *        The MLS sending strategy. Never <code>null</code>.
   * @return The ID of the created transaction. Only <code>null</code> if insertion fails.
   * @see #newTransactionBuilder()
   */
  @Nullable
  String create (@NonNull String sIncomingID,
                 @NonNull String sC2SeatID,
                 @NonNull String sC3SeatID,
                 @NonNull String sSigningCertCN,
                 @NonNull String sSenderID,
                 @NonNull String sReceiverID,
                 @NonNull String sDocTypeID,
                 @NonNull String sProcessID,
                 @NonNull String sDocumentPath,
                 @Nonnegative long nDocumentSize,
                 @NonNull String sDocumentHash,
                 @NonNull String sAS4MessageID,
                 @NonNull OffsetDateTime aAS4Timestamp,
                 @NonNull String sSbdhInstanceID,
                 @NonNull String sC1CountryCode,
                 boolean bIsDuplicateAS4,
                 boolean bIsDuplicateSBDH,
                 @Nullable String sMlsTo,
                 @NonNull EPeppolMLSType eMlsType);

  /**
   * Create a new builder for an inbound transaction. The builder calls
   * {@link #create(String, String, String, String, String, String, String, String, String, long, String, String, OffsetDateTime, String, String, boolean, boolean, String, EPeppolMLSType)}
   * of this manager.
   *
   * @return A new builder. Never <code>null</code>.
   * @since 0.15.0
   */
  @NonNull
  default InboundTransactionBuilder newTransactionBuilder ()
  {
    return new InboundTransactionBuilder (this);
  }

  /**
   * Look up a transaction by its unique ID.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @return The transaction, or <code>null</code> if not found.
   */
  @Nullable
  IInboundTransaction getByID (@NonNull String sID);

  /**
   * Check if the transaction with the provided ID exists in the DB or not.
   *
   * @param sID
   *        The ID to check. May not be <code>null</code>.
   * @return <code>true</code> if the transaction exists, <code>false</code> if not.
   */
  boolean containsTransactionWithID (@NonNull String sID);

  /**
   * Check if a transaction with the provided AS4 Message ID exists.
   *
   * @param sAS4MessageID
   *        The AS4 Message ID. Never <code>null</code>.
   * @return <code>true</code> if found, <code>false</code> otherwise.
   */
  boolean containsByAS4MessageID (@NonNull String sAS4MessageID);

  /**
   * Look up a transaction by its AS4 Message ID.
   *
   * @param sAS4MessageID
   *        The AS4 Message ID. Never <code>null</code>.
   * @return The transaction, or <code>null</code> if not found.
   */
  @Nullable
  IInboundTransaction getByAS4MessageID (@NonNull String sAS4MessageID);

  /**
   * Check if a transaction with the provided SBDH Instance Identifier exists.
   *
   * @param sSbdhInstanceID
   *        The SBDH Instance Identifier. Never <code>null</code>.
   * @return <code>true</code> if found, <code>false</code> otherwise.
   */
  boolean containsBySbdhInstanceID (@NonNull String sSbdhInstanceID);

  /**
   * Look up a transaction by its SBDH Instance Identifier. Searches the active
   * {@code inbound_transaction} table only.
   *
   * @param sSbdhInstanceID
   *        The SBDH Instance Identifier. Never <code>null</code>.
   * @return The transaction, or <code>null</code> if not found.
   */
  @Nullable
  IInboundTransaction getBySbdhInstanceID (@NonNull String sSbdhInstanceID);

  /**
   * Look up a transaction by its SBDH Instance Identifier, searching both the active
   * {@code inbound_transaction} table and the {@code inbound_transaction_archive} table. The active
   * table is queried first; the archive table is only consulted if no match is found there.
   *
   * @param sSbdhInstanceID
   *        The SBDH Instance Identifier. Never <code>null</code>.
   * @return The transaction (from the active table if present, otherwise from the archive), or
   *         <code>null</code> if not found in either.
   * @since 0.9.0
   */
  @Nullable
  IInboundTransaction getBySbdhInstanceIDIncludingArchive (@NonNull String sSbdhInstanceID);

  /**
   * Update the status of a transaction.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eStatus
   *        The new status. Never <code>null</code>. If it is a failed final state (see
   *        {@link EInboundStatus#isFailedFinalState()}), the completion date time is set as well.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateStatus (@NonNull String sID, @NonNull EInboundStatus eStatus);

  /**
   * Atomically claim a transaction returned by {@link #getAllForRetry(int)}: change its status from
   * {@link EInboundStatus#FORWARD_FAILED} or {@link EInboundStatus#RECOVERING} to
   * {@link EInboundStatus#FORWARDING}, if it is still in that status and due for a retry.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if this call claimed the transaction.
   * @since 0.14.0
   */
  @NonNull
  ESuccess claimForRetry (@NonNull String sID);

  /**
   * Atomically claim a transaction for a manual replay: change its status from the status it was
   * read with to {@link EInboundStatus#FORWARDING}, if it is still in that status. Unlike
   * {@link #claimForRetry(String)} this ignores the next retry date time, but it fails if anybody
   * else changed the status in the meantime - e.g. the retry scheduler that claimed it first. An
   * archived transaction can never be claimed. If the transaction was closed (see
   * {@link #close(String, String)}), the closing is reverted, so that a failing replay is an open
   * case again.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eExpectedStatus
   *        The status the transaction was read with. Never <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if this call claimed the transaction.
   * @since 0.14.0, reverting the closing since 0.15.0
   */
  @NonNull
  ESuccess claimForReplay (@NonNull String sID, @NonNull EInboundStatus eExpectedStatus);

  /**
   * Mark all transactions in {@link EInboundStatus#FORWARDING} as {@link EInboundStatus#RECOVERING},
   * due for a retry at the provided date time. A transaction that is still being forwarded leaves
   * that status again with its next regular status update; one that was left behind by an instance
   * that stopped unexpectedly is forwarded again when it is due.
   *
   * @param aRecoveryDueDT
   *        The date time at which the marked transactions become due for a retry. Never
   *        <code>null</code>.
   * @return The number of transactions marked. Always &ge; 0.
   * @since 0.14.0
   */
  @Nonnegative
  long markAllInFlightAsRecovering (@NonNull OffsetDateTime aRecoveryDueDT);

  /**
   * Mark all transactions in {@link EInboundStatus#RECEIVED} as
   * {@link EInboundStatus#RECEIVE_RECOVERING}, due for resuming at the provided date time. A
   * transaction that is still being processed leaves that status again with its next regular status
   * update; one that was left behind by an instance that stopped unexpectedly is resumed when it is
   * due.
   *
   * @param aRecoveryDueDT
   *        The date time at which the marked transactions become due for resuming. Never
   *        <code>null</code>.
   * @return The number of transactions marked. Always &ge; 0.
   * @since 0.14.0
   */
  @Nonnegative
  long markAllReceivedAsRecovering (@NonNull OffsetDateTime aRecoveryDueDT);

  /**
   * Atomically claim a transaction returned by {@link #getAllForReceiveRecovery(int)}: change its
   * status from {@link EInboundStatus#RECEIVE_RECOVERING} back to {@link EInboundStatus#RECEIVED},
   * if it is still in that status and due. Back in {@link EInboundStatus#RECEIVED}, it is marked
   * again, if the claiming instance stops as well.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if this call claimed the transaction.
   * @since 0.14.0
   */
  @NonNull
  ESuccess claimForReceiveRecovery (@NonNull String sID);

  /**
   * Atomically claim a transaction returned by {@link #getAllForVerificationRetry(int)}: move its
   * next retry to the lease end, if it is still deferred and due. The status stays unchanged.
   * <p>
   * The lease must be longer than the re-verification takes - until the status leaves
   * {@link EInboundStatus#VERIFICATION_DEFERRED}, an expired lease lets another caller claim the
   * transaction again. The lease end is compared with the database time, so a clock difference
   * between application and database shortens or extends it.
   * </p>
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param aLeaseEndDT
   *        Until when no other caller may claim the transaction. Never <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if this call claimed the transaction.
   * @since 0.14.0
   */
  @NonNull
  ESuccess claimForVerificationRetry (@NonNull String sID, @NonNull OffsetDateTime aLeaseEndDT);

  /**
   * Update the status after a failed attempt with retry information.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eStatus
   *        The new status. Never <code>null</code>. If it is a failed final state (see
   *        {@link EInboundStatus#isFailedFinalState()}), the completion date time is set as well.
   * @param nAttemptCount
   *        The updated attempt count. Must be &ge; 0.
   * @param aNextRetryDT
   *        The next retry date/time. May be <code>null</code> if we're on permanently failed.
   * @param sErrorDetails
   *        Error details. May be <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateStatusAndRetry (@NonNull String sID,
                                 @NonNull EInboundStatus eStatus,
                                 @Nonnegative int nAttemptCount,
                                 @Nullable OffsetDateTime aNextRetryDT,
                                 @Nullable String sErrorDetails);

  /**
   * Update the status and the next retry date/time of a transaction, without touching the attempt
   * count. This is used for the deferred verification, because it is retried independently of the
   * forwarding attempts.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eStatus
   *        The new status. Never <code>null</code>. If it is a failed final state (see
   *        {@link EInboundStatus#isFailedFinalState()}), the completion date time is set as well.
   * @param aNextRetryDT
   *        The next retry date/time. May be <code>null</code> if no further retry is to be done.
   * @param sErrorDetails
   *        Error details. May be <code>null</code>.
   * @return {@link ESuccess}
   * @since 0.12.0
   */
  @NonNull
  ESuccess updateStatusAndNextRetry (@NonNull String sID,
                                     @NonNull EInboundStatus eStatus,
                                     @Nullable OffsetDateTime aNextRetryDT,
                                     @Nullable String sErrorDetails);

  /**
   * Mark a transaction as completed.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eStatus
   *        The final status. Never <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateStatusCompleted (@NonNull String sID, @NonNull EInboundStatus eStatus);

  /**
   * Update the C4 country code for reporting.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param sC4CountryCode
   *        The C4 country code. Never <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateC4CountryCode (@NonNull String sID, @NonNull String sC4CountryCode);

  /**
   * Update MLS-related fields after an MLS response has been determined or sent.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eMlsResponseCode
   *        The MLS response code. May be <code>null</code>.
   * @param sMlsOutboundTransactionID
   *        The ID of the MLS outbound transaction. May be <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateMlsFields (@NonNull String sID,
                            @Nullable EPeppolMLSResponseCode eMlsResponseCode,
                            @Nullable String sMlsOutboundTransactionID);

  /**
   * Atomically reserve the single MLS slot of an inbound transaction. The response code is only
   * written if none was determined for the transaction yet, so the first caller wins and every
   * later one is told that the MLS is already decided. This is what keeps a Receiver Backend that
   * reports via {@code POST /api/mls/send}, the automatic MLS of the receive path and the MLS
   * watchdog from all answering C2 for the same business document.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eMlsResponseCode
   *        The MLS response code to claim the slot with. Never <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if the slot was claimed by this call, {@link ESuccess#FAILURE}
   *         if an MLS response code was already determined.
   * @since 0.13.0
   */
  @NonNull
  ESuccess claimMlsResponseCode (@NonNull String sID, @NonNull EPeppolMLSResponseCode eMlsResponseCode);

  /**
   * Give back a claim made by {@link #claimMlsResponseCode(String, EPeppolMLSResponseCode)} whose
   * MLS was never created, so that a later attempt can answer C2 after all. The response code is
   * only cleared as long as no MLS outbound transaction is referenced, so the code of an MLS that
   * really exists can never be erased by this.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @return {@link ESuccess}
   * @since 0.13.0
   */
  @NonNull
  ESuccess releaseMlsResponseCodeClaim (@NonNull String sID);

  /**
   * Update the verdict of the inbound document verification. The verdict is deliberately stored
   * independently of the transaction status, so that it survives the forwarding state machine and
   * is not cleared by {@link #updateStatusCompleted(String, EInboundStatus)}.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eVerificationResult
   *        The verification verdict. Never <code>null</code>.
   * @param sVerificationDetails
   *        The findings of the verification as a JSON array of
   *        {@link com.helger.phoss.ap.api.model.VerificationIssue}. May be <code>null</code> if the
   *        verifier provided no individual findings.
   * @return {@link ESuccess}
   * @since 0.12.0
   */
  @NonNull
  ESuccess updateVerificationResult (@NonNull String sID,
                                     @NonNull EVerificationResult eVerificationResult,
                                     @Nullable String sVerificationDetails);

  /**
   * Remember the outbound business document transaction that an inbound MLS was correlated with.
   *
   * @param sID
   *        The ID of the inbound MLS transaction. Never <code>null</code>.
   * @param sCorrelatedOutboundTransactionID
   *        The ID of the correlated outbound transaction. Never <code>null</code>.
   * @return {@link ESuccess}
   * @since 0.14.0
   */
  @NonNull
  ESuccess updateMlsCorrelatedOutboundTransactionID (@NonNull String sID,
                                                     @NonNull String sCorrelatedOutboundTransactionID);

  /**
   * Update the reporting status for a transaction.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param eReportingStatus
   *        The new reporting status. Never <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  ESuccess updateReportingStatus (@NonNull String sID, @NonNull EReportingStatus eReportingStatus);

  /**
   * @return All inbound transactions that are not yet in a final state. Never <code>null</code>.
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllInProcessing ();

  /**
   * Get failed and recovering inbound transactions eligible for retry. They are not locked - claim
   * each one with {@link #claimForRetry(String)} before processing it.
   *
   * @param nBatchSize
   *        Maximum number of transactions to return. Must be &gt; 0.
   * @return The list of transactions. Never <code>null</code>.
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllForRetry (@Nonnegative int nBatchSize);

  /**
   * Get inbound transactions in {@link EInboundStatus#RECEIVE_RECOVERING} whose processing is due for
   * resuming. They are not locked - claim each one with {@link #claimForReceiveRecovery(String)}
   * before processing it.
   *
   * @param nBatchSize
   *        Maximum number of transactions to return. Must be &gt; 0.
   * @return The list of transactions. Never <code>null</code>.
   * @since 0.14.0
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllForReceiveRecovery (@Nonnegative int nBatchSize);

  /**
   * Get inbound transactions with a deferred verification that are eligible for re-verification.
   * They are not locked - claim each one with
   * {@link #claimForVerificationRetry(String, OffsetDateTime)} before processing it.
   *
   * @param nBatchSize
   *        Maximum number of transactions to return. Must be &gt; 0.
   * @return The list of transactions. Never <code>null</code>.
   * @since 0.12.0
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllForVerificationRetry (@Nonnegative int nBatchSize);

  /**
   * Get forwarded inbound business documents that are still waiting for the MLS the Receiver
   * Backend was supposed to trigger via the API. These are the transactions the MLS watchdog of the
   * trigger mode {@link com.helger.phoss.ap.api.codelist.EMlsSendingTrigger#API} answers with the
   * fallback MLS.
   * <p>
   * Returned are the transactions in status {@link EInboundStatus#FORWARDED} without an MLS
   * response code, whose {@code as4_timestamp} is older than the provided limit. The age is
   * deliberately measured from the reception of the document and not from its forwarding, because
   * that is what the MLS-1 service level of the Peppol Network Policy measures - a forwarding that
   * itself took a long time therefore shortens the window of the Receiver Backend instead of
   * extending the SLA budget.
   * </p>
   * <p>
   * Excluded are inbound MLS and MLR documents, because they are never answered with an MLS, a
   * document that was rejected by the verification, because C2 already received the negative MLS
   * (RE) of that rejection, and a document with the MLS type
   * {@link com.helger.peppol.sbdh.EPeppolMLSType#FAILURE_ONLY}, which never gets a positive MLS at
   * all - recording a fallback response code for it would only block the rejection the Receiver
   * Backend may still report.
   * </p>
   *
   * @param nBatchSize
   *        Maximum number of transactions to return. Must be &gt; 0.
   * @param aMaxAS4Timestamp
   *        Only transactions that were received before this date time are returned. May not be
   *        <code>null</code>.
   * @return The list of transactions. Never <code>null</code>.
   * @since 0.13.0
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllForMlsApiTimeout (@Nonnegative int nBatchSize,
                                                             @NonNull OffsetDateTime aMaxAS4Timestamp);

  /**
   * Close a failed transaction as handled by an operator. Only a transaction in a failed final state
   * (see {@link EInboundStatus#isFailedFinalState()}) that is not closed yet can be closed. A closed
   * transaction is archived with the next archival run, unless it is replayed before.
   *
   * @param sID
   *        The transaction ID. Never <code>null</code>.
   * @param sNote
   *        An optional note on how the failure was handled. May be <code>null</code>.
   * @return {@link ESuccess#SUCCESS} if this call closed the transaction, {@link ESuccess#FAILURE}
   *         if it does not exist, is not in a failed final state or is already closed.
   * @since 0.15.0
   */
  @NonNull
  ESuccess close (@NonNull String sID, @Nullable String sNote);

  /**
   * Get completed inbound transactions eligible for archival. These are successfully completed
   * transactions whose Peppol Reporting is done, and failed transactions (see
   * {@link EInboundStatus#isFailedFinalState()}) that were either closed or completed before the
   * provided cutoff.
   *
   * @param nBatchSize
   *        Maximum number of transactions to return. Must be &gt; 0.
   * @param bExcludeMlsPending
   *        <code>true</code> to exclude forwarded business documents still waiting for their MLS
   *        (see {@link #getAllForMlsApiTimeout(int, OffsetDateTime)}). Required while the MLS
   *        watchdog is active, because it doesn't look into the archive.
   * @param aFailedCutoffDT
   *        Failed transactions completed before this date time are archived even if they were not
   *        closed. Never <code>null</code>.
   * @return The list of transactions. Never <code>null</code>.
   * @since 0.15.0 - the cutoff parameter
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllForArchival (@Nonnegative int nBatchSize,
                                                        boolean bExcludeMlsPending,
                                                        @NonNull OffsetDateTime aFailedCutoffDT);

  /**
   * Get all inbound business document transactions (excluding MLS messages) for which no MLS
   * response has been sent yet (i.e. {@code mls_response_code IS NULL}).
   *
   * @return The list of transactions without an MLS response. Never <code>null</code>.
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllWithoutMlsResponse ();

  /**
   * Get all forwarded inbound transactions for which the C4 country code has not yet been
   * determined (i.e. {@code c4_country_code IS NULL}). Only includes transactions in status
   * {@code FORWARDED} where reporting is still {@code PENDING}.
   *
   * @return The list of transactions without a C4 country code. Never <code>null</code>.
   * @since v0.1.3
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllWithoutC4CountryCode ();

  /**
   * Get historical transactions with pagination.
   *
   * @param nOffset
   *        Offset to start from. Must be &ge; 0.
   * @param nLimit
   *        Maximum number of transactions to return. Must be &ge; 0.
   * @return The list of transactions. Never <code>null</code>.
   */
  @NonNull
  ICommonsList <IInboundTransaction> getAllTransactions (@Nonnegative int nOffset, @Nonnegative int nLimit);

  /**
   * @return The total count of active (non-archived) inbound transactions. Must be &ge; 0.
   */
  @Nonnegative
  long getTransactionCount ();
}
