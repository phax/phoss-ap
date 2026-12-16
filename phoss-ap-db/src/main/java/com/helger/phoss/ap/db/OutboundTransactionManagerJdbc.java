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
package com.helger.phoss.ap.db;

import java.time.Duration;
import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonnegative;
import com.helger.annotation.style.ReturnsMutableCopy;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.log.LogEscapeHelper;
import com.helger.base.state.ESuccess;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.db.api.helper.DBValueHelper;
import com.helger.db.jdbc.callback.ConstantPreparedStatementDataProvider;
import com.helger.db.jdbc.executor.DBExecutor;
import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.phoss.ap.api.CPhossAP;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EClaimStatus;
import com.helger.phoss.ap.api.codelist.EMlsReceptionStatus;
import com.helger.phoss.ap.api.codelist.EOutboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.ESourceType;
import com.helger.phoss.ap.api.codelist.ETransactionType;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.db.dto.OutboundTransactionRow;

/**
 * Implementation of {@link IOutboundTransactionManager} for JDBC backend.
 *
 * @author Philip Helger
 */
public class OutboundTransactionManagerJdbc extends AbstractAPJdbcManager implements IOutboundTransactionManager
{
  private static final Logger LOGGER = LoggerFactory.getLogger (OutboundTransactionManagerJdbc.class);

  private static final String COLS = "id, transaction_type, sender_id, receiver_id, doc_type_id, process_id," +
                                     " sbdh_instance_id, source_type, document_path, document_size, document_hash," +
                                     " c1_country_code, status, attempt_count, created_dt, completed_dt," +
                                     " reporting_status, next_retry_dt, error_details, mls_to, mls_status," +
                                     " mls_received_dt, mls_id, mls_inbound_transaction_id," +
                                     " sbdh_standard, sbdh_type_version, sbdh_type, payload_mime_type," +
                                     " custom1, custom2, custom3, mls_type, requested_as4_message_id," +
                                     " closed_dt, closed_note";

  private final String m_sTableName;
  private final String m_sClaimTableName;

  /**
   * Constructor.
   *
   * @param aTimestampMgr
   *        The timestamp manager to use. May not be <code>null</code>.
   * @param sTableNamePrefix
   *        The database table name prefix. May not be <code>null</code>.
   */
  public OutboundTransactionManagerJdbc (@NonNull final IAPTimestampManager aTimestampMgr,
                                         @NonNull final String sTableNamePrefix)
  {
    super (aTimestampMgr);
    m_sTableName = sTableNamePrefix + "outbound_transaction";
    m_sClaimTableName = sTableNamePrefix + "ap_claim";
  }

  /**
   * Get the SQL condition that an outbound transaction must fulfil to be archived. It is shared by
   * {@link #getAllForArchival(int, OffsetDateTime, OffsetDateTime)} and the archival itself, so
   * that the archival re-checks exactly the criteria of the candidate selection.
   * <p>
   * A sent transaction is archived once its Peppol Reporting is done. If it is still waiting for its
   * MLS, it is only archived once it was sent before the MLS pending cutoff, so that a late MLS can
   * still be correlated and a missing MLS can still be notified. A failed transaction never
   * creates a Peppol Reporting record, so it is archived independent of the reporting status once
   * it was closed by an operator or once it was completed before the provided cutoff.
   * </p>
   *
   * @param aFailedCutoffDT
   *        Failed transactions completed before this date time are archived even if they were not
   *        closed. May not be <code>null</code>.
   * @param aMlsPendingCutoffDT
   *        Sent transactions still waiting for their MLS are only archived if they were sent before
   *        this date time. May not be <code>null</code>.
   * @param aParams
   *        The parameters to which the values of the placeholders of the condition are appended.
   *        May not be <code>null</code>.
   * @return The SQL condition in parentheses without a leading <code>AND</code>. Never
   *         <code>null</code>.
   */
  @NonNull
  static String getArchivalCondition (@NonNull final OffsetDateTime aFailedCutoffDT,
                                      @NonNull final OffsetDateTime aMlsPendingCutoffDT,
                                      @NonNull final ConstantPreparedStatementDataProvider aParams)
  {
    aParams.addValue (EOutboundStatus.SENT.getID ())
           .addValue (EReportingStatus.REPORTED.getID ())
           .addValue (EReportingStatus.EXCLUDED.getID ())
           .addValue (EMlsReceptionStatus.PENDING.getID ())
           .addValue (DBValueHelper.toTimestamp (aMlsPendingCutoffDT))
           .addValue (EOutboundStatus.REJECTED.getID ())
           .addValue (EOutboundStatus.PERMANENTLY_FAILED.getID ())
           .addValue (DBValueHelper.toTimestamp (aFailedCutoffDT));
    return "((status=? AND reporting_status IN (?,?) AND (mls_status IS NULL OR mls_status<>? OR completed_dt < ?))" +
           " OR (status IN (?,?) AND (closed_dt IS NOT NULL OR completed_dt < ?)))";
  }

  // A failed final state is a completion as well - the delayed archival of failed transactions is
  // based on the completion date time
  @NonNull
  private String _getCompletedOnFailure (@NonNull final EOutboundStatus eStatus,
                                         @NonNull final ConstantPreparedStatementDataProvider aParams)
  {
    if (!eStatus.isFailedFinalState ())
      return "";
    aParams.addValue (DBValueHelper.toTimestamp (now ()));
    return ", completed_dt=?";
  }

  /** {@inheritDoc} */
  @Nullable
  public String create (@NonNull final ETransactionType eTransactionType,
                        @NonNull final String sSenderID,
                        @NonNull final String sReceiverID,
                        @NonNull final String sDocTypeID,
                        @NonNull final String sProcessID,
                        @NonNull final String sSbdhInstanceID,
                        @NonNull final ESourceType eSourceType,
                        @NonNull final String sDocumentPath,
                        @Nonnegative final long nDocumentSize,
                        @NonNull final String sDocumentHash,
                        @NonNull final String sC1CountryCode,
                        @NonNull final OffsetDateTime aCreationTD,
                        @Nullable final String sMlsTo,
                        @Nullable final String sMlsInboundTransactionID,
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
    final String sID = createUniqueRowID ();

    final DBExecutor aExecutor = newExecutor ();
    final long nRowsAffected = aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                                                 m_sTableName +
                                                                 " (" +
                                                                 COLS +
                                                                 ")" +
                                                                 " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                                                                 new ConstantPreparedStatementDataProvider (sID,
                                                                                                            eTransactionType.getID (),
                                                                                                            sSenderID,
                                                                                                            sReceiverID,
                                                                                                            sDocTypeID,
                                                                                                            sProcessID,
                                                                                                            sSbdhInstanceID,
                                                                                                            eSourceType.getID (),
                                                                                                            sDocumentPath,
                                                                                                            Long.valueOf (nDocumentSize),
                                                                                                            sDocumentHash,
                                                                                                            sC1CountryCode,
                                                                                                            EOutboundStatus.PENDING.getID (),
                                                                                                            Integer.valueOf (0),
                                                                                                            DBValueHelper.toTimestamp (aCreationTD),
                                                                                                            null,
                                                                                                            EReportingStatus.PENDING.getID (),
                                                                                                            null,
                                                                                                            null,
                                                                                                            sMlsTo,
                                                                                                            eTransactionType == ETransactionType.BUSINESS_DOCUMENT ? EMlsReceptionStatus.PENDING.getID ()
                                                                                                                                                                   : null,
                                                                                                            null,
                                                                                                            null,
                                                                                                            sMlsInboundTransactionID,
                                                                                                            sSbdhStandard,
                                                                                                            sSbdhTypeVersion,
                                                                                                            sSbdhType,
                                                                                                            sPayloadMimeType,
                                                                                                            sCustom1,
                                                                                                            sCustom2,
                                                                                                            sCustom3,
                                                                                                            eMlsType == null ? null
                                                                                                                             : eMlsType.getID (),
                                                                                                            sRequestedAS4MessageID,
                                                                                                            null,
                                                                                                            null));
    if (LOGGER.isDebugEnabled ())
      LOGGER.debug ("Stored new outbound transaction in DB. " + nRowsAffected + " rows affected.");

    return nRowsAffected == 0 ? null : sID;
  }

  /** {@inheritDoc} */
  @Nullable
  public IOutboundTransaction getByID (@NonNull final String sID)
  {
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE id=?",
                                                                      new ConstantPreparedStatementDataProvider (sID));
    if (aRows != null)
    {
      if (aRows.size () == 1)
        return new OutboundTransactionRow (aRows.getFirstOrNull ());
      LOGGER.warn ("Found " + aRows.size () + " transactions that all match the Transaction Identifier '" + LogEscapeHelper.getEscaped (sID) + "'");
    }
    return null;
  }

  /** {@inheritDoc} */
  @Nullable
  public IOutboundTransaction getByIDIncludingArchive (@NonNull final String sID)
  {
    // Active table first
    final IOutboundTransaction aActive = getByID (sID);
    if (aActive != null)
      return aActive;

    // Fall back to archive table
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      "_archive" +
                                                                      " WHERE id=?",
                                                                      new ConstantPreparedStatementDataProvider (sID));
    if (aRows != null)
    {
      if (aRows.size () == 1)
        return new OutboundTransactionRow (aRows.getFirstOrNull ());
      if (aRows.size () > 1)
        LOGGER.warn ("Found " +
                     aRows.size () +
                     " archived transactions that all match the Transaction Identifier '" +
                     LogEscapeHelper.getEscaped (sID) +
                     "'");
    }
    return null;
  }

  /** {@inheritDoc} */
  public boolean containsTransactionWithID (@NonNull final String sID)
  {
    final long nAffectedRows = newExecutor ().queryCount ("SELECT COUNT(*)" + " FROM " + m_sTableName + " WHERE id=?",
                                                          new ConstantPreparedStatementDataProvider (sID));
    return nAffectedRows > 0;
  }

  /** {@inheritDoc} */
  public boolean containsRequestedAS4MessageIDIncludingArchive (@NonNull final String sAS4MessageID)
  {
    ValueEnforcer.notNull (sAS4MessageID, "AS4MessageID");

    final DBExecutor aExecutor = newExecutor ();
    // Active table first
    if (aExecutor.queryCount ("SELECT COUNT(*) FROM " + m_sTableName + " WHERE requested_as4_message_id=?",
                              new ConstantPreparedStatementDataProvider (sAS4MessageID)) > 0)
      return true;

    // Fall back to archive table
    return aExecutor.queryCount ("SELECT COUNT(*) FROM " +
                                 m_sTableName +
                                 "_archive" +
                                 " WHERE requested_as4_message_id=?",
                                 new ConstantPreparedStatementDataProvider (sAS4MessageID)) > 0;
  }

  /** {@inheritDoc} */
  @Nullable
  public IOutboundTransaction getBySbdhInstanceID (@NonNull final String sSbdhInstanceID)
  {
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE sbdh_instance_id=?",
                                                                      new ConstantPreparedStatementDataProvider (sSbdhInstanceID));
    if (aRows != null)
    {
      if (aRows.size () == 1)
        return new OutboundTransactionRow (aRows.getFirstOrNull ());
      LOGGER.warn ("Found " +
                   aRows.size () +
                   " transactions that all match the SBDH Instance Identifier '" +
                   LogEscapeHelper.getEscaped (sSbdhInstanceID) +
                   "'");
    }
    return null;
  }

  /** {@inheritDoc} */
  @Nullable
  public IOutboundTransaction getBySbdhInstanceIDIncludingArchive (@NonNull final String sSbdhInstanceID)
  {
    // Active table first
    final IOutboundTransaction aActive = getBySbdhInstanceID (sSbdhInstanceID);
    if (aActive != null)
      return aActive;

    // Fall back to archive table
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      "_archive" +
                                                                      " WHERE sbdh_instance_id=?",
                                                                      new ConstantPreparedStatementDataProvider (sSbdhInstanceID));
    if (aRows != null)
    {
      if (aRows.size () == 1)
        return new OutboundTransactionRow (aRows.getFirstOrNull ());
      if (aRows.size () > 1)
        LOGGER.warn ("Found " +
                     aRows.size () +
                     " archived transactions that all match the SBDH Instance Identifier '" +
                     LogEscapeHelper.getEscaped (sSbdhInstanceID) +
                     "'");
    }
    return null;
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess updateStatus (@NonNull final String sID, @NonNull final EOutboundStatus eStatus)
  {
    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider (eStatus.getID ());
    final String sCompleted = _getCompletedOnFailure (eStatus, aParams);
    aParams.addValue (sID);
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?" +
                                                                      sCompleted +
                                                                      " WHERE id=?",
                                                                      aParams);
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess claimForRetry (@NonNull final String sID)
  {
    ValueEnforcer.notNull (sID, "ID");

    // "next_retry_dt" keeps an instance with an old batch from claiming a transaction that was
    // retried and failed again in the meantime
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?" +
                                                                      " WHERE id=? AND status IN (?,?) AND next_retry_dt <= ?",
                                                                      new ConstantPreparedStatementDataProvider (EOutboundStatus.SENDING.getID (),
                                                                                                                 sID,
                                                                                                                 EOutboundStatus.FAILED.getID (),
                                                                                                                 EOutboundStatus.RECOVERING.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ())));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess claimForSending (@NonNull final String sID, @NonNull final Duration aGracePeriod)
  {
    ValueEnforcer.notNull (sID, "ID");
    ValueEnforcer.notNull (aGracePeriod, "GracePeriod");

    // "recovering" without a due check: the retry scheduler marks every in-flight row, also one
    // whose sending is just waiting to run. It moves the row to "sending" when it claims it.
    // "created_dt" is checked in the same statement, so that a row the retry scheduler may already
    // claim is never claimed here as well
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?" +
                                                                      " WHERE id=? AND status IN (?,?) AND created_dt > ?",
                                                                      new ConstantPreparedStatementDataProvider (EOutboundStatus.SENDING.getID (),
                                                                                                                 sID,
                                                                                                                 EOutboundStatus.PENDING.getID (),
                                                                                                                 EOutboundStatus.RECOVERING.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ().minus (aGracePeriod))));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @Nonnegative
  public long markAllInFlightAsRecovering (@NonNull final OffsetDateTime aRecoveryDueDT)
  {
    ValueEnforcer.notNull (aRecoveryDueDT, "RecoveryDueDT");

    // Rows that are being processed right now are marked as well - their next regular status update
    // overwrites the mark again
    return newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                  m_sTableName +
                                                  " SET status=?, next_retry_dt=?" +
                                                  " WHERE status IN (?,?)",
                                                  new ConstantPreparedStatementDataProvider (EOutboundStatus.RECOVERING.getID (),
                                                                                             DBValueHelper.toTimestamp (aRecoveryDueDT),
                                                                                             EOutboundStatus.PENDING.getID (),
                                                                                             EOutboundStatus.SENDING.getID ()));
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess updateStatusAndRetry (@NonNull final String sID,
                                        @NonNull final EOutboundStatus eStatus,
                                        @Nonnegative final int nAttemptCount,
                                        @Nullable final OffsetDateTime aNextRetryDT,
                                        @Nullable final String sErrorDetails)
  {
    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider (eStatus.getID (),
                                                                                                     Integer.valueOf (nAttemptCount),
                                                                                                     DBValueHelper.toTimestamp (aNextRetryDT),
                                                                                                     sErrorDetails);
    final String sCompleted = _getCompletedOnFailure (eStatus, aParams);
    aParams.addValue (sID);
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?, attempt_count=?, next_retry_dt=?, error_details=?" +
                                                                      sCompleted +
                                                                      " WHERE id=?",
                                                                      aParams);
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess updateStatusCompleted (@NonNull final String sID, @NonNull final EOutboundStatus eStatus)
  {
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?, completed_dt=?" +
                                                                      " WHERE id=?",
                                                                      new ConstantPreparedStatementDataProvider (eStatus.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ()),
                                                                                                                 sID));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess updateMlsStatus (@NonNull final String sID,
                                   @NonNull final EMlsReceptionStatus eMlsStatus,
                                   @Nullable final OffsetDateTime aMlsReceivedDT,
                                   @Nullable final String sMlsID,
                                   @Nullable final String sMlsInboundTransactionID)
  {
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET mls_status=?, mls_received_dt=?, mls_id=?, mls_inbound_transaction_id=?" +
                                                                      " WHERE id=? AND (mls_status IS NULL OR mls_status=?)",
                                                                      new ConstantPreparedStatementDataProvider (eMlsStatus.getID (),
                                                                                                                 DBValueHelper.toTimestamp (aMlsReceivedDT),
                                                                                                                 sMlsID,
                                                                                                                 sMlsInboundTransactionID,
                                                                                                                 sID,
                                                                                                                 EMlsReceptionStatus.PENDING.getID ()));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess updateReportingStatus (@NonNull final String sID, @NonNull final EReportingStatus eReportingStatus)
  {
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET reporting_status=?" +
                                                                      " WHERE id=?",
                                                                      new ConstantPreparedStatementDataProvider (eReportingStatus.getID (),
                                                                                                                 sID));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess close (@NonNull final String sID, @Nullable final String sNote)
  {
    ValueEnforcer.notNull (sID, "ID");

    // The check and the update are a single atomic statement, so that a concurrent status change
    // cannot be closed by accident
    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET closed_dt=?, closed_note=?" +
                                                                      " WHERE id=? AND status IN (?,?) AND closed_dt IS NULL",
                                                                      new ConstantPreparedStatementDataProvider (DBValueHelper.toTimestamp (now ()),
                                                                                                                 sNote,
                                                                                                                 sID,
                                                                                                                 EOutboundStatus.REJECTED.getID (),
                                                                                                                 EOutboundStatus.PERMANENTLY_FAILED.getID ()));
    return ESuccess.valueOf (nRowsAffected == 1);
  }

  /** {@inheritDoc} */
  @NonNull
  @ReturnsMutableCopy
  public ICommonsList <IOutboundTransaction> getAllInTransmission ()
  {
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE status IN (?,?,?,?)",
                                                                      new ConstantPreparedStatementDataProvider (EOutboundStatus.PENDING.getID (),
                                                                                                                 EOutboundStatus.SENDING.getID (),
                                                                                                                 EOutboundStatus.FAILED.getID (),
                                                                                                                 EOutboundStatus.RECOVERING.getID ()));
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /**
   * Get the SQL condition for sent business documents still waiting for their MLS. See
   * {@link #getAllWaitingForMls(OffsetDateTime, EPeppolMLSType)} for the details.
   *
   * @param aMaxCompletedDT
   *        If not <code>null</code>, only transactions sent before this date time match.
   * @param eDefaultMlsType
   *        The MLS type of the transactions without an own MLS type. May not be <code>null</code>.
   * @param aParams
   *        The parameters to which the values of the placeholders of the condition are appended.
   *        May not be <code>null</code>.
   * @return The SQL condition without a leading <code>AND</code>. Never <code>null</code>.
   */
  @NonNull
  private static String _getWaitingForMlsCondition (@Nullable final OffsetDateTime aMaxCompletedDT,
                                                    @NonNull final EPeppolMLSType eDefaultMlsType,
                                                    @NonNull final ConstantPreparedStatementDataProvider aParams)
  {
    aParams.addValue (ETransactionType.BUSINESS_DOCUMENT.getID ())
           .addValue (EOutboundStatus.SENT.getID ())
           .addValue (EMlsReceptionStatus.PENDING.getID ())
           .addValue (EPeppolMLSType.FAILURE_ONLY.getID ());
    // A transaction without an own MLS type was sent with the configured default
    String ret = "transaction_type=? AND status=? AND mls_status=? AND mls_to IS NULL AND " +
                 (eDefaultMlsType == EPeppolMLSType.FAILURE_ONLY ? "mls_type IS NOT NULL AND mls_type<>?"
                                                                 : "(mls_type IS NULL OR mls_type<>?)");
    if (aMaxCompletedDT != null)
    {
      aParams.addValue (DBValueHelper.toTimestamp (aMaxCompletedDT));
      ret += " AND completed_dt < ?";
    }
    return ret;
  }

  /** {@inheritDoc} */
  @NonNull
  @ReturnsMutableCopy
  public ICommonsList <IOutboundTransaction> getAllWaitingForMls (@Nullable final OffsetDateTime aMaxCompletedDT,
                                                                  @NonNull final EPeppolMLSType eDefaultMlsType)
  {
    ValueEnforcer.notNull (eDefaultMlsType, "DefaultMlsType");

    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider ();
    final String sCondition = _getWaitingForMlsCondition (aMaxCompletedDT, eDefaultMlsType, aParams);
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE " +
                                                                      sCondition +
                                                                      " ORDER BY completed_dt",
                                                                      aParams);
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  @NonNull
  @ReturnsMutableCopy
  public ICommonsList <IOutboundTransaction> getAllForMlsMissingNotification (@Nonnegative final int nBatchSize,
                                                                              @NonNull final OffsetDateTime aMaxCompletedDT,
                                                                              @NonNull final EPeppolMLSType eDefaultMlsType)
  {
    ValueEnforcer.isGT0 (nBatchSize, "BatchSize");
    ValueEnforcer.notNull (aMaxCompletedDT, "MaxCompletedDT");
    ValueEnforcer.notNull (eDefaultMlsType, "DefaultMlsType");

    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider ();
    final String sCondition = _getWaitingForMlsCondition (aMaxCompletedDT, eDefaultMlsType, aParams);
    // Skip the transactions that were already notified or are being notified right now - a failed
    // claim or one with an expired lease is taken over
    aParams.addValue (CPhossAP.CLAIM_TYPE_OUTBOUND_MLS_MISSING)
           .addValue (EClaimStatus.DONE.getID ())
           .addValue (EClaimStatus.CLAIMED.getID ())
           .addValue (DBValueHelper.toTimestamp (now ()));
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE " +
                                                                      sCondition +
                                                                      " AND NOT EXISTS (SELECT 1 FROM " +
                                                                      m_sClaimTableName +
                                                                      " c WHERE c.claim_type=? AND c.claim_key=" +
                                                                      m_sTableName +
                                                                      ".id AND (c.status=? OR (c.status=? AND c.lease_end_dt>?)))" +
                                                                      " ORDER BY completed_dt" +
                                                                      " LIMIT " +
                                                                      nBatchSize,
                                                                      aParams);
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  @NonNull
  @ReturnsMutableCopy
  public ICommonsList <IOutboundTransaction> getAllForRetry (@Nonnegative final int nBatchSize)
  {
    ValueEnforcer.isGT0 (nBatchSize, "BatchSize");

    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE status IN (?,?) AND next_retry_dt <= ?" +
                                                                      " ORDER BY next_retry_dt" +
                                                                      " LIMIT " +
                                                                      nBatchSize,
                                                                      new ConstantPreparedStatementDataProvider (EOutboundStatus.FAILED.getID (),
                                                                                                                 EOutboundStatus.RECOVERING.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ())));
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  @NonNull
  @ReturnsMutableCopy
  public ICommonsList <IOutboundTransaction> getAllForArchival (@Nonnegative final int nBatchSize,
                                                                @NonNull final OffsetDateTime aFailedCutoffDT,
                                                                @NonNull final OffsetDateTime aMlsPendingCutoffDT)
  {
    ValueEnforcer.isGT0 (nBatchSize, "BatchSize");
    ValueEnforcer.notNull (aFailedCutoffDT, "FailedCutoffDT");
    ValueEnforcer.notNull (aMlsPendingCutoffDT, "MlsPendingCutoffDT");

    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider ();
    final String sCondition = getArchivalCondition (aFailedCutoffDT, aMlsPendingCutoffDT, aParams);
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE " +
                                                                      sCondition +
                                                                      " ORDER BY completed_dt" +
                                                                      " LIMIT " +
                                                                      nBatchSize,
                                                                      aParams);
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  @NonNull
  public ICommonsList <IOutboundTransaction> getAllTransactions (@Nonnegative final int nOffset,
                                                                 @Nonnegative final int nLimit)
  {
    ValueEnforcer.isGE0 (nOffset, "Offset");
    ValueEnforcer.isGE0 (nLimit, "Limit");

    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " ORDER BY created_dt DESC" +
                                                                      " LIMIT " +
                                                                      nLimit +
                                                                      " OFFSET " +
                                                                      nOffset);
    final ICommonsList <IOutboundTransaction> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundTransactionRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  @Nonnegative
  public long getTransactionCount ()
  {
    return newExecutor ().queryCount ("SELECT COUNT(*) FROM " + m_sTableName);
  }

  @Override
  public String toString ()
  {
    return ToStringGenerator.getDerived (super.toString ()).append ("TableName", m_sTableName).getToString ();
  }
}
