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
package com.helger.phoss.ap.webapp.controller;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.helger.base.log.LogEscapeHelper;
import com.helger.base.state.ESuccess;
import com.helger.base.string.StringHelper;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.dto.CircuitBreakerResponse;
import com.helger.phoss.ap.api.dto.InboundTransactionResponse;
import com.helger.phoss.ap.api.dto.OutboundTransactionResponse;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.CircuitBreakerManager;
import com.helger.phoss.ap.core.inbound.InboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;
import com.helger.phoss.ap.webapp.config.OpenApiConfig;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * REST controller for operational tasks including transaction history querying, payload retrieval,
 * manual inbound transaction replaying and closing of failed transactions.
 *
 * @author Philip Helger
 */
@RestController
@RequestMapping ("/api/ops")
@Tag (name = "Operations",
      description = "Operational APIs for transaction history auditing, payload inspection, and manual re-forwarding.")
@SecurityRequirement (name = OpenApiConfig.SECURITY_SCHEME_NAME)
public class OperationsController
{
  private static final Logger LOGGER = LoggerFactory.getLogger (OperationsController.class);

  /**
   * Get historical inbound transactions with pagination.
   *
   * @param offset
   *        Pagination offset.
   * @param limit
   *        Maximum number of transactions to return.
   * @return A paginated list of historical inbound transactions.
   */
  @GetMapping ("/inbound/history")
  @Operation (summary = "Get historical inbound transactions",
              description = "Returns a paginated list of historical inbound transactions.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "List of transactions") })
  public ResponseEntity <List <InboundTransactionResponse>> getInboundHistory (@RequestParam (name = "offset",
                                                                                              defaultValue = "0") final int offset,
                                                                               @RequestParam (name = "limit",
                                                                                              defaultValue = "50") final int limit)
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final var aTxs = aTxMgr.getAllTransactions (offset, limit);
    return ResponseEntity.ok (new ArrayList <> (aTxs.getAllMapped (InboundTransactionResponse::fromDomain)));
  }

  /**
   * Get the total count of active inbound transactions.
   *
   * @return The count of active (non-archived) inbound transactions.
   */
  @GetMapping ("/inbound/size")
  @Operation (summary = "Get total count of active inbound transactions",
              description = "Returns the count of active (non-archived) inbound transactions.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction count") })
  public ResponseEntity <Long> getInboundSize ()
  {
    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    return ResponseEntity.ok (Long.valueOf (aTxMgr.getTransactionCount ()));
  }

  /**
   * Fetch the raw document payload for an inbound transaction.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID.
   * @return The raw byte content of the document.
   */
  @GetMapping (value = "/inbound/{sbdhInstanceID}/payload", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  @Operation (summary = "Get the payload of an inbound transaction",
              description = "Returns the raw byte content of the document.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Payload content"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404",
                                 description = "Transaction or payload not found",
                                 content = @Content) })
  public ResponseEntity <byte []> getInboundPayload (@Parameter (description = "SBDH Instance ID",
                                                                 required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IInboundTransaction aTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
    if (aTx == null)
      return ResponseEntity.notFound ().build ();

    try
    {
      final byte [] aBytes = APBasicMetaManager.getDocPayloadMgr ().readDocument (aTx.getDocumentPath ());
      return ResponseEntity.ok (aBytes);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Failed to read payload for inbound transaction " + LogEscapeHelper.getEscaped (sbdhInstanceID), ex);
      return ResponseEntity.notFound ().build ();
    }
  }

  /**
   * Voluntarily replay (re-forward) an inbound transaction. If C2 was not answered yet, the positive
   * MLS is sent after a successful forwarding.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID of the transaction to replay.
   * @return 200 on success, 404 if not found, 409 if the transaction is archived, if its
   *         verification is not finished yet (status <code>received</code>,
   *         <code>receive_recovering</code> or <code>verification_deferred</code>), if it is being
   *         forwarded right now (status <code>forwarding</code>) or if its status changed while the
   *         replay was started, 500 on failure.
   */
  @PostMapping ("/inbound/{sbdhInstanceID}/replay")
  @Operation (summary = "Replay an inbound transaction",
              description = "Forces a re-forwarding of an existing inbound transaction. Rejected with 409 are: archived transactions; transactions whose verification is not finished yet ('received' and 'receive_recovering' are processed automatically, use 'reverify-and-forward' for 'verification_deferred'); transactions in status 'forwarding'; and transactions whose status was changed concurrently, e.g. by the retry scheduler.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction replay initiated"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404", description = "Transaction not found", content = @Content),
                   @ApiResponse (responseCode = "409",
                                 description = "The transaction is archived, not verified yet, being forwarded or was changed concurrently",
                                 content = @Content),
                   @ApiResponse (responseCode = "500", description = "Forwarding failed", content = @Content) })
  public ResponseEntity <InboundTransactionResponse> replayInbound (@Parameter (description = "SBDH Instance ID",
                                                                                required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IInboundTransaction aTx = aTxMgr.getBySbdhInstanceID (sbdhInstanceID);
    if (aTx == null)
    {
      // An archived transaction is done - and none of its status updates would reach the archive
      final IInboundTransaction aArchivedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      if (aArchivedTx == null)
        return ResponseEntity.notFound ().build ();

      LOGGER.warn ("The inbound transaction '" + LogEscapeHelper.getEscaped (sbdhInstanceID) + "' is archived - not replaying it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aArchivedTx));
    }

    // A replay does not verify. Forwarding a document whose verification is not finished yet would
    // deliver an unverified document to C4 and answer C2 with a positive MLS for it. "received" and
    // "receive_recovering" are still processed by the receive path or the receive recovery, and a
    // replay would race with them
    final EInboundStatus eStatus = aTx.getStatus ();
    if (eStatus == EInboundStatus.RECEIVED ||
        eStatus == EInboundStatus.RECEIVE_RECOVERING ||
        eStatus == EInboundStatus.VERIFICATION_DEFERRED)
    {
      LOGGER.warn ("The inbound transaction '" +
                   LogEscapeHelper.getEscaped (sbdhInstanceID) +
                   "' is in status '" +
                   eStatus.getID () +
                   "' and its verification is not finished yet - not replaying it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aTx));
    }

    // Somebody else is forwarding it right now - a replay would deliver it to C4 a second time
    if (eStatus == EInboundStatus.FORWARDING)
    {
      LOGGER.warn ("The inbound transaction '" + LogEscapeHelper.getEscaped (sbdhInstanceID) + "' is being forwarded right now - not replaying it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aTx));
    }

    // Claim it atomically, so that neither the retry scheduler nor a concurrent replay forwards it
    // at the same time
    if (aTxMgr.claimForReplay (aTx.getID (), eStatus).isFailure ())
    {
      LOGGER.warn ("The status of the inbound transaction '" +
                   LogEscapeHelper.getEscaped (sbdhInstanceID) +
                   "' changed from '" +
                   eStatus.getID () +
                   "' in the meantime - not replaying it");
      final IInboundTransaction aChangedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      return ResponseEntity.status (HttpStatus.CONFLICT)
                           .body (InboundTransactionResponse.fromDomain (aChangedTx != null ? aChangedTx : aTx));
    }

    final ESuccess eSuccess = InboundOrchestrator.forwardDocumentAndSendMls ("API Replay: ", aTx);
    final IInboundTransaction aUpdatedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
    final IInboundTransaction aFinalTx = aUpdatedTx != null ? aUpdatedTx : aTx;

    if (eSuccess.isSuccess ())
      return ResponseEntity.ok (InboundTransactionResponse.fromDomain (aFinalTx));
    return ResponseEntity.internalServerError ().body (InboundTransactionResponse.fromDomain (aFinalTx));
  }

  /**
   * Re-verify an inbound transaction whose verification was deferred and forward it to C4.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID of the transaction to re-verify and forward.
   * @return 200 on success, 404 if not found, 409 if the transaction is not in status
   *         <code>verification_deferred</code>, 500 if the verification or the forwarding failed.
   * @since 0.12.0
   */
  @PostMapping ("/inbound/{sbdhInstanceID}/reverify-and-forward")
  @Operation (summary = "Re-verify and forward an inbound transaction",
              description = "Re-evaluates all registered inbound document verifiers against the stored payload and forwards the document, if they all accept it. This is the manual trigger for documents in status 'verification_deferred'; transactions in any other status are rejected with 409.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction re-verified and forwarded"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404", description = "Transaction not found", content = @Content),
                   @ApiResponse (responseCode = "409",
                                 description = "Transaction is not in status 'verification_deferred'",
                                 content = @Content),
                   @ApiResponse (responseCode = "500",
                                 description = "Re-verification or forwarding failed",
                                 content = @Content) })
  public ResponseEntity <InboundTransactionResponse> reverifyAndForwardInbound (@Parameter (description = "SBDH Instance ID",
                                                                                            required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    // Deliberately not looking into the archive - an archived transaction is done
    final IInboundTransaction aTx = aTxMgr.getBySbdhInstanceID (sbdhInstanceID);
    if (aTx == null)
      return ResponseEntity.notFound ().build ();

    // Only a deferred verification may be resumed. Re-verifying anything else would forward an
    // already forwarded document a second time and could send an MLS that contradicts the one that
    // was already sent for this document
    if (aTx.getStatus () != EInboundStatus.VERIFICATION_DEFERRED)
    {
      LOGGER.warn ("The inbound transaction '" +
                   LogEscapeHelper.getEscaped (sbdhInstanceID) +
                   "' is in status '" +
                   aTx.getStatus ().getID () +
                   "' and not in status '" +
                   EInboundStatus.VERIFICATION_DEFERRED.getID () +
                   "' - not re-verifying it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aTx));
    }

    final ESuccess eSuccess = InboundOrchestrator.resumeDeferredInboundDocument ("API ReverifyAndForward: ", aTx);
    final IInboundTransaction aUpdatedTx = aTxMgr.getBySbdhInstanceID (sbdhInstanceID);
    final IInboundTransaction aFinalTx = aUpdatedTx != null ? aUpdatedTx : aTx;

    if (eSuccess.isSuccess ())
      return ResponseEntity.ok (InboundTransactionResponse.fromDomain (aFinalTx));
    return ResponseEntity.internalServerError ().body (InboundTransactionResponse.fromDomain (aFinalTx));
  }

  /**
   * Close a failed inbound transaction as handled, so that it is archived with the next archival
   * run. A closed transaction can still be replayed until it is archived - the replay reverts the
   * closing.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID of the transaction to close.
   * @param note
   *        An optional note on how the failure was handled. May be <code>null</code>.
   * @return 200 on success, 404 if not found, 409 if the transaction is archived, not in status
   *         <code>rejected</code> or <code>permanently_failed</code>, or already closed.
   * @since 0.15.0
   */
  @PostMapping ("/inbound/{sbdhInstanceID}/close")
  @Operation (summary = "Close a failed inbound transaction",
              description = "Marks an inbound transaction in status 'rejected' or 'permanently_failed' as handled by an operator, e.g. because the document was delivered to the Receiver Backend in another way or the failure was accepted. A closed transaction is archived with the next archival run. A failed transaction that is not closed is archived after 'archival.failed.delay' anyway. A closed transaction can still be replayed until it is archived - the replay reverts the closing. Rejected with 409 are: archived transactions, transactions in any other status, and transactions that are already closed.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction closed"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404", description = "Transaction not found", content = @Content),
                   @ApiResponse (responseCode = "409",
                                 description = "The transaction is archived, not failed or already closed",
                                 content = @Content) })
  public ResponseEntity <InboundTransactionResponse> closeInbound (@Parameter (description = "SBDH Instance ID",
                                                                               required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID,
                                                                   @Parameter (description = "Optional note on how the failure was handled") @RequestParam (name = "note",
                                                                                                                                                            required = false) final String note)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final IInboundTransaction aTx = aTxMgr.getBySbdhInstanceID (sbdhInstanceID);
    if (aTx == null)
    {
      // An archived transaction is done already
      final IInboundTransaction aArchivedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      if (aArchivedTx == null)
        return ResponseEntity.notFound ().build ();

      LOGGER.warn ("The inbound transaction '" + LogEscapeHelper.getEscaped (sbdhInstanceID) + "' is archived - not closing it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aArchivedTx));
    }

    // The status check is part of the atomic update, so that a concurrent status change is respected
    if (aTxMgr.close (aTx.getID (), StringHelper.isEmpty (note) ? null : note).isFailure ())
    {
      final IInboundTransaction aCurrentTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      final IInboundTransaction aFinalTx = aCurrentTx != null ? aCurrentTx : aTx;
      LOGGER.warn ("The inbound transaction '" +
                   LogEscapeHelper.getEscaped (sbdhInstanceID) +
                   "' is in status '" +
                   aFinalTx.getStatus ().getID () +
                   "'" +
                   (aFinalTx.getClosedDT () != null ? " and already closed" : "") +
                   " - not closing it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (InboundTransactionResponse.fromDomain (aFinalTx));
    }

    LOGGER.info ("Closed the failed inbound transaction '" +
                 LogEscapeHelper.getEscaped (sbdhInstanceID) +
                 "'" +
                 (StringHelper.isEmpty (note) ? "" : " with note '" + LogEscapeHelper.getEscaped (note) + "'"));
    final IInboundTransaction aUpdatedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
    return ResponseEntity.ok (InboundTransactionResponse.fromDomain (aUpdatedTx != null ? aUpdatedTx : aTx));
  }

  /**
   * Get historical outbound transactions with pagination.
   *
   * @param offset
   *        Pagination offset.
   * @param limit
   *        Maximum number of transactions to return.
   * @return A paginated list of historical outbound transactions.
   */
  @GetMapping ("/outbound/history")
  @Operation (summary = "Get historical outbound transactions",
              description = "Returns a paginated list of historical outbound transactions.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "List of transactions") })
  public ResponseEntity <List <OutboundTransactionResponse>> getOutboundHistory (@RequestParam (name = "offset",
                                                                                                defaultValue = "0") final int offset,
                                                                                 @RequestParam (name = "limit",
                                                                                                defaultValue = "50") final int limit)
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final var aTxs = aTxMgr.getAllTransactions (offset, limit);
    return ResponseEntity.ok (new ArrayList <> (aTxs.getAllMapped (OutboundTransactionResponse::fromDomain)));
  }

  /**
   * Get the total count of active outbound transactions.
   *
   * @return The count of active (non-archived) outbound transactions.
   */
  @GetMapping ("/outbound/size")
  @Operation (summary = "Get total count of active outbound transactions",
              description = "Returns the count of active (non-archived) outbound transactions.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction count") })
  public ResponseEntity <Long> getOutboundSize ()
  {
    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    return ResponseEntity.ok (Long.valueOf (aTxMgr.getTransactionCount ()));
  }

  /**
   * Fetch the raw document payload for an outbound transaction.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID.
   * @return The raw byte content of the document.
   */
  @GetMapping (value = "/outbound/{sbdhInstanceID}/payload", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  @Operation (summary = "Get the payload of an outbound transaction",
              description = "Returns the raw byte content of the document.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Payload content"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404",
                                 description = "Transaction or payload not found",
                                 content = @Content) })
  public ResponseEntity <byte []> getOutboundPayload (@Parameter (description = "SBDH Instance ID",
                                                                  required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundTransaction aTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
    if (aTx == null)
      return ResponseEntity.notFound ().build ();

    try
    {
      final byte [] aBytes = APBasicMetaManager.getDocPayloadMgr ().readDocument (aTx.getDocumentPath ());
      return ResponseEntity.ok (aBytes);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Failed to read payload for outbound transaction " + LogEscapeHelper.getEscaped (sbdhInstanceID), ex);
      return ResponseEntity.notFound ().build ();
    }
  }

  /**
   * Close a failed outbound transaction as handled, so that it is archived with the next archival
   * run.
   *
   * @param sbdhInstanceID
   *        The SBDH Instance ID of the transaction to close.
   * @param note
   *        An optional note on how the failure was handled. May be <code>null</code>.
   * @return 200 on success, 404 if not found, 409 if the transaction is archived, not in status
   *         <code>rejected</code> or <code>permanently_failed</code>, or already closed.
   * @since 0.15.0
   */
  @PostMapping ("/outbound/{sbdhInstanceID}/close")
  @Operation (summary = "Close a failed outbound transaction",
              description = "Marks an outbound transaction in status 'rejected' or 'permanently_failed' as handled by an operator, e.g. because the document was sent again or the failure was accepted. A closed transaction is archived with the next archival run. A failed transaction that is not closed is archived after 'archival.failed.delay' anyway. Rejected with 409 are: archived transactions, transactions in any other status, and transactions that are already closed.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Transaction closed"),
                   @ApiResponse (responseCode = "400",
                                 description = "The SBDH Instance ID contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404", description = "Transaction not found", content = @Content),
                   @ApiResponse (responseCode = "409",
                                 description = "The transaction is archived, not failed or already closed",
                                 content = @Content) })
  public ResponseEntity <OutboundTransactionResponse> closeOutbound (@Parameter (description = "SBDH Instance ID",
                                                                                 required = true) @PathVariable ("sbdhInstanceID") final String sbdhInstanceID,
                                                                     @Parameter (description = "Optional note on how the failure was handled") @RequestParam (name = "note",
                                                                                                                                                              required = false) final String note)
  {
    if (!ApiInputHelper.isValidSingleLine (sbdhInstanceID))
      return ResponseEntity.badRequest ().build ();

    final IOutboundTransactionManager aTxMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final IOutboundTransaction aTx = aTxMgr.getBySbdhInstanceID (sbdhInstanceID);
    if (aTx == null)
    {
      // An archived transaction is done already
      final IOutboundTransaction aArchivedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      if (aArchivedTx == null)
        return ResponseEntity.notFound ().build ();

      LOGGER.warn ("The outbound transaction '" + LogEscapeHelper.getEscaped (sbdhInstanceID) + "' is archived - not closing it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (OutboundTransactionResponse.fromDomain (aArchivedTx));
    }

    // The status check is part of the atomic update, so that a concurrent status change is respected
    if (aTxMgr.close (aTx.getID (), StringHelper.isEmpty (note) ? null : note).isFailure ())
    {
      final IOutboundTransaction aCurrentTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
      final IOutboundTransaction aFinalTx = aCurrentTx != null ? aCurrentTx : aTx;
      LOGGER.warn ("The outbound transaction '" +
                   LogEscapeHelper.getEscaped (sbdhInstanceID) +
                   "' is in status '" +
                   aFinalTx.getStatus ().getID () +
                   "'" +
                   (aFinalTx.getClosedDT () != null ? " and already closed" : "") +
                   " - not closing it");
      return ResponseEntity.status (HttpStatus.CONFLICT).body (OutboundTransactionResponse.fromDomain (aFinalTx));
    }

    LOGGER.info ("Closed the failed outbound transaction '" +
                 LogEscapeHelper.getEscaped (sbdhInstanceID) +
                 "'" +
                 (StringHelper.isEmpty (note) ? "" : " with note '" + LogEscapeHelper.getEscaped (note) + "'"));
    final IOutboundTransaction aUpdatedTx = aTxMgr.getBySbdhInstanceIDIncludingArchive (sbdhInstanceID);
    return ResponseEntity.ok (OutboundTransactionResponse.fromDomain (aUpdatedTx != null ? aUpdatedTx : aTx));
  }

  /**
   * List all known circuit breakers and their current state.
   *
   * @return The list of all circuit breakers that were used at least once.
   * @since 0.13.0
   */
  @GetMapping ("/circuit-breakers")
  @Operation (summary = "List all circuit breakers",
              description = "Returns the current state of every circuit breaker that was used at least once - which remote system is guarded, whether it is currently suspended, since when, for how much longer, how many failures were counted and what the last failure was.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "List of circuit breakers") })
  public ResponseEntity <List <CircuitBreakerResponse>> getAllCircuitBreakers ()
  {
    final var aInfos = CircuitBreakerManager.getAllInfos ();
    return ResponseEntity.ok (new ArrayList <> (aInfos.getAllMapped (CircuitBreakerResponse::fromDomain)));
  }

  /**
   * Reset a single circuit breaker, so that the guarded remote system is contacted again
   * immediately.
   *
   * @param circuitKey
   *        The key of the circuit breaker to reset.
   * @return 200 on success, 404 if no circuit breaker with that key is known.
   * @since 0.13.0
   */
  @PostMapping ("/circuit-breakers/{circuitKey}/reset")
  @Operation (summary = "Reset a circuit breaker",
              description = "Forgets the circuit breaker with the provided key, so that the next call creates a new, closed one from the current configuration. Use this if a suspended SMP or AP is known to be healthy again and the remaining open duration should not be waited out.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Circuit breaker was reset"),
                   @ApiResponse (responseCode = "400",
                                 description = "The circuit breaker key contains control characters",
                                 content = @Content),
                   @ApiResponse (responseCode = "404", description = "Circuit breaker not found", content = @Content) })
  public ResponseEntity <Void> resetCircuitBreaker (@Parameter (description = "Circuit breaker key, e.g. 'smp$https://smp.example.org'",
                                                                required = true) @PathVariable ("circuitKey") final String circuitKey)
  {
    if (!ApiInputHelper.isValidSingleLine (circuitKey))
      return ResponseEntity.badRequest ().build ();

    if (!CircuitBreakerManager.reset (circuitKey))
      return ResponseEntity.notFound ().build ();

    LOGGER.info ("The circuit breaker '" + LogEscapeHelper.getEscaped (circuitKey) + "' was reset via the Operations API");
    return ResponseEntity.ok ().build ();
  }
}
