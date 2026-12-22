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

import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.db.api.helper.DBValueHelper;
import com.helger.db.jdbc.callback.ConstantPreparedStatementDataProvider;
import com.helger.db.jdbc.executor.DBExecutor;
import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.phoss.ap.api.IOutboundSendingAttemptManager;
import com.helger.phoss.ap.api.codelist.EAttemptStatus;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.model.IOutboundSendingAttempt;
import com.helger.phoss.ap.db.dto.OutboundSendingAttemptRow;

/**
 * JDBC implementation of {@link IOutboundSendingAttemptManager}.
 *
 * @author Philip Helger
 */
public class OutboundSendingAttemptManagerJdbc extends AbstractAPJdbcManager implements IOutboundSendingAttemptManager
{
  private static final String COLS = "id, outbound_transaction_id, as4_message_id, as4_timestamp," +
                                     " receipt_message_id, http_status_code, attempt_dt, attempt_status, error_details," +
                                     " sending_report";

  private final String m_sTableName;

  /**
   * Constructor.
   *
   * @param aTimestampMgr
   *        The timestamp manager to use. May not be <code>null</code>.
   * @param sTableNamePrefix
   *        The database table name prefix. May not be <code>null</code>.
   */
  public OutboundSendingAttemptManagerJdbc (@NonNull final IAPTimestampManager aTimestampMgr,
                                            @NonNull final String sTableNamePrefix)
  {
    super (aTimestampMgr);
    m_sTableName = sTableNamePrefix + "outbound_sending_attempt";
  }

  /** {@inheritDoc} */
  @Nullable
  public String create (@NonNull final String sOutboundTransactionID,
                        @NonNull final String sAS4MessageID,
                        @NonNull final OffsetDateTime aAS4Timestamp,
                        @Nullable final String sReceiptMessageID,
                        @Nullable final Integer aHttpStatusCode,
                        @NonNull final EAttemptStatus eAttemptStatus,
                        @Nullable final String sErrorDetails,
                        @Nullable final String sSendingReport)
  {
    final String sID = createUniqueRowID ();
    final OffsetDateTime aNow = now ();

    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("INSERT INTO " +
                                                                      m_sTableName +
                                                                      " (" +
                                                                      COLS +
                                                                      ")" +
                                                                      " VALUES (?,?,?,?,?,?,?,?,?,?)",
                                                                      new ConstantPreparedStatementDataProvider (sID,
                                                                                                                 sOutboundTransactionID,
                                                                                                                 sAS4MessageID,
                                                                                                                 DBValueHelper.toTimestamp (aAS4Timestamp),
                                                                                                                 sReceiptMessageID,
                                                                                                                 aHttpStatusCode,
                                                                                                                 DBValueHelper.toTimestamp (aNow),
                                                                                                                 eAttemptStatus.getID (),
                                                                                                                 sErrorDetails,
                                                                                                                 sSendingReport));
    return nRowsAffected == 0 ? null : sID;
  }

  /** {@inheritDoc} */
  @Nullable
  public String createSuccess (@NonNull final String sOutboundTransactionID,
                               @NonNull final String sAS4MessageID,
                               @NonNull final OffsetDateTime aAS4Timestamp,
                               @NonNull final String sReceiptMessageID,
                               @Nullable final String sSendingReport)
  {
    return create (sOutboundTransactionID,
                   sAS4MessageID,
                   aAS4Timestamp,
                   sReceiptMessageID,
                   null,
                   EAttemptStatus.SUCCESS,
                   null,
                   sSendingReport);
  }

  /** {@inheritDoc} */
  @NonNull
  public ICommonsList <IOutboundSendingAttempt> getByTransactionID (@NonNull final String sOutboundTransactionID)
  {
    final ICommonsList <DBResultRow> aRows = newExecutor ().queryAll ("SELECT " +
                                                                      COLS +
                                                                      " FROM " +
                                                                      m_sTableName +
                                                                      " WHERE outbound_transaction_id=?" +
                                                                      " ORDER BY attempt_dt",
                                                                      new ConstantPreparedStatementDataProvider (sOutboundTransactionID));
    final ICommonsList <IOutboundSendingAttempt> ret = new CommonsArrayList <> ();
    if (aRows != null)
      for (final DBResultRow aRow : aRows)
        ret.add (new OutboundSendingAttemptRow (aRow));
    return ret;
  }

  /** {@inheritDoc} */
  public boolean containsAS4MessageIDIncludingArchive (@NonNull final String sAS4MessageID)
  {
    ValueEnforcer.notNull (sAS4MessageID, "AS4MessageID");

    final DBExecutor aExecutor = newExecutor ();
    // Active table first
    if (aExecutor.queryCount ("SELECT COUNT(*) FROM " + m_sTableName + " WHERE as4_message_id=?",
                              new ConstantPreparedStatementDataProvider (sAS4MessageID)) > 0)
      return true;

    // Fall back to archive table
    return aExecutor.queryCount ("SELECT COUNT(*) FROM " + m_sTableName + "_archive" + " WHERE as4_message_id=?",
                                 new ConstantPreparedStatementDataProvider (sAS4MessageID)) > 0;
  }

  @Override
  public String toString ()
  {
    return ToStringGenerator.getDerived (super.toString ()).append ("TableName", m_sTableName).getToString ();
  }
}
