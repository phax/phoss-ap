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
import java.util.function.Predicate;

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonempty;
import com.helger.annotation.Nonnegative;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.numeric.mutable.MutableBoolean;
import com.helger.base.state.ESuccess;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.collection.commons.ICommonsList;
import com.helger.db.api.EDatabaseSystemType;
import com.helger.db.api.helper.DBValueHelper;
import com.helger.db.jdbc.callback.ConstantPreparedStatementDataProvider;
import com.helger.db.jdbc.executor.DBExecutor;
import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.phoss.ap.api.CPhossAP;
import com.helger.phoss.ap.api.IArchivalManager;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;

/**
 * JDBC manager dealing with Archival
 *
 * @author Philip Helger
 */
public class ArchivalManagerJdbc extends AbstractAPJdbcManager implements IArchivalManager
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ArchivalManagerJdbc.class);

  private final String m_sTableNamePrefix;
  private final String m_sForUpdateSkipLocked;

  /**
   * Constructor.
   *
   * @param aTimestampMgr
   *        The timestamp manager to use. May not be <code>null</code>.
   * @param sTableNamePrefix
   *        The database table name prefix. May not be <code>null</code>.
   * @param eDBType
   *        The database system type, to lock rows correctly. May not be <code>null</code>. Since
   *        0.15.0.
   */
  public ArchivalManagerJdbc (@NonNull final IAPTimestampManager aTimestampMgr,
                              @NonNull final String sTableNamePrefix,
                              @NonNull final EDatabaseSystemType eDBType)
  {
    super (aTimestampMgr);
    m_sTableNamePrefix = sTableNamePrefix;
    m_sForUpdateSkipLocked = getForUpdateSkipLockedClause (eDBType);
  }

  // The candidate SELECT holds no lock, so the row is locked here - and only if it is still
  // eligible for archival, because it may have changed since it was selected
  private boolean _lockLiveRow (@NonNull final DBExecutor aExecutor,
                                @NonNull final String sTable,
                                @NonNull final String sArchivalCondition,
                                @NonNull final ConstantPreparedStatementDataProvider aParams)
  {
    final ICommonsList <DBResultRow> aRows = aExecutor.queryAll ("SELECT id FROM " +
                                                                 m_sTableNamePrefix +
                                                                 sTable +
                                                                 " WHERE id=? AND " +
                                                                 sArchivalCondition +
                                                                 m_sForUpdateSkipLocked,
                                                                 aParams);
    return aRows != null && aRows.isNotEmpty ();
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess archiveOutboundTransaction (@Nonempty final String sID,
                                              @NonNull final OffsetDateTime aFailedCutoffDT,
                                              @NonNull final OffsetDateTime aMlsPendingCutoffDT)
  {
    ValueEnforcer.notEmpty (sID, "ID");
    ValueEnforcer.notNull (aFailedCutoffDT, "FailedCutoffDT");
    ValueEnforcer.notNull (aMlsPendingCutoffDT, "MlsPendingCutoffDT");

    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider (sID);
    final String sArchivalCondition = OutboundTransactionManagerJdbc.getArchivalCondition (aFailedCutoffDT,
                                                                                           aMlsPendingCutoffDT,
                                                                                           aParams);

    final DBExecutor aExecutor = newExecutor ();
    final MutableBoolean aArchived = new MutableBoolean (false);
    final ESuccess eSuccess = aExecutor.performInTransaction (() -> {
      if (!_lockLiveRow (aExecutor, "outbound_transaction", sArchivalCondition, aParams))
      {
        if (LOGGER.isDebugEnabled ())
          LOGGER.debug ("Outbound transaction '" +
                        sID +
                        "' is already archived, no longer eligible for archival or locked by a concurrent transaction - skipping");
        return;
      }

      // Copy sending attempts first
      aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                        m_sTableNamePrefix +
                                        "outbound_sending_attempt_archive" +
                                        " SELECT * FROM " +
                                        m_sTableNamePrefix +
                                        "outbound_sending_attempt" +
                                        " WHERE outbound_transaction_id=?",
                                        new ConstantPreparedStatementDataProvider (sID));
      aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                        m_sTableNamePrefix +
                                        "outbound_sending_attempt" +
                                        " WHERE outbound_transaction_id=?",
                                        new ConstantPreparedStatementDataProvider (sID));

      // Copy main transaction
      aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                        m_sTableNamePrefix +
                                        "outbound_transaction_archive" +
                                        " SELECT * FROM " +
                                        m_sTableNamePrefix +
                                        "outbound_transaction" +
                                        " WHERE id=?",
                                        new ConstantPreparedStatementDataProvider (sID));
      aExecutor.insertOrUpdateOrDelete ("DELETE FROM " + m_sTableNamePrefix + "outbound_transaction" + " WHERE id=?",
                                        new ConstantPreparedStatementDataProvider (sID));

      // The claim of the missing MLS notification is only needed while the transaction is live
      aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                        m_sTableNamePrefix +
                                        "ap_claim" +
                                        " WHERE claim_type=? AND claim_key=?",
                                        new ConstantPreparedStatementDataProvider (CPhossAP.CLAIM_TYPE_OUTBOUND_MLS_MISSING,
                                                                                   sID));

      aArchived.set (true);
      LOGGER.info ("Archived outbound transaction '" + sID + "'");
    });
    return ESuccess.valueOf (eSuccess.isSuccess () && aArchived.booleanValue ());
  }

  /** {@inheritDoc} */
  @NonNull
  public ESuccess archiveInboundTransaction (final String sID,
                                             final boolean bExcludeMlsPending,
                                             @NonNull final OffsetDateTime aFailedCutoffDT)
  {
    ValueEnforcer.notEmpty (sID, "ID");
    ValueEnforcer.notNull (aFailedCutoffDT, "FailedCutoffDT");

    final ConstantPreparedStatementDataProvider aParams = new ConstantPreparedStatementDataProvider (sID);
    final String sArchivalCondition = InboundTransactionManagerJdbc.getArchivalCondition (bExcludeMlsPending,
                                                                                          aFailedCutoffDT,
                                                                                          aParams);

    final DBExecutor aExecutor = newExecutor ();
    final MutableBoolean aArchived = new MutableBoolean (false);
    final ESuccess eSuccess = aExecutor.performInTransaction (() -> {
      if (!_lockLiveRow (aExecutor, "inbound_transaction", sArchivalCondition, aParams))
      {
        if (LOGGER.isDebugEnabled ())
          LOGGER.debug ("Inbound transaction '" +
                        sID +
                        "' is already archived, no longer eligible for archival or locked by a concurrent transaction - skipping");
        return;
      }

      // Copy forwarding attempts first
      aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                        m_sTableNamePrefix +
                                        "inbound_forwarding_attempt_archive" +
                                        " SELECT * FROM " +
                                        m_sTableNamePrefix +
                                        "inbound_forwarding_attempt" +
                                        " WHERE inbound_transaction_id=?",
                                        new ConstantPreparedStatementDataProvider (sID));
      aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                        m_sTableNamePrefix +
                                        "inbound_forwarding_attempt" +
                                        " WHERE inbound_transaction_id=?",
                                        new ConstantPreparedStatementDataProvider (sID));

      // Copy main transaction
      aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                        m_sTableNamePrefix +
                                        "inbound_transaction_archive" +
                                        " SELECT * FROM " +
                                        m_sTableNamePrefix +
                                        "inbound_transaction" +
                                        " WHERE id=?",
                                        new ConstantPreparedStatementDataProvider (sID));
      aExecutor.insertOrUpdateOrDelete ("DELETE FROM " + m_sTableNamePrefix + "inbound_transaction" + " WHERE id=?",
                                        new ConstantPreparedStatementDataProvider (sID));

      aArchived.set (true);
      LOGGER.info ("Archived inbound transaction '" + sID + "'");
    });
    return ESuccess.valueOf (eSuccess.isSuccess () && aArchived.booleanValue ());
  }

  /** {@inheritDoc} */
  @Nonnegative
  public int cleanupOutbound (@NonNull final OffsetDateTime aCutoff,
                              @Nonnegative final int nBatchSize,
                              @NonNull final Predicate <String> aDocumentDeleter)
  {
    ValueEnforcer.notNull (aCutoff, "Cutoff");
    ValueEnforcer.isGT0 (nBatchSize, "BatchSize");
    ValueEnforcer.notNull (aDocumentDeleter, "DocumentDeleter");

    final DBExecutor aExecutor = newExecutor ();
    final ICommonsList <DBResultRow> aRows = aExecutor.queryAll ("SELECT id, document_path FROM " +
                                                                 m_sTableNamePrefix +
                                                                 "outbound_transaction_archive" +
                                                                 " WHERE completed_dt < ?" +
                                                                 " ORDER BY completed_dt" +
                                                                 " LIMIT " +
                                                                 nBatchSize +
                                                                 m_sForUpdateSkipLocked,
                                                                 new ConstantPreparedStatementDataProvider (DBValueHelper.toTimestamp (aCutoff)));
    if (aRows == null || aRows.isEmpty ())
      return 0;

    int nDeleted = 0;
    for (final DBResultRow aRow : aRows)
    {
      final String sID = aRow.getAsString (0);
      final String sDocumentPath = aRow.getAsString (1);

      if (!aDocumentDeleter.test (sDocumentPath))
        continue;

      final ESuccess eSuccess = aExecutor.performInTransaction (() -> {
        aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                          m_sTableNamePrefix +
                                          "outbound_sending_attempt_archive" +
                                          " WHERE outbound_transaction_id=?",
                                          new ConstantPreparedStatementDataProvider (sID));
        aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                          m_sTableNamePrefix +
                                          "outbound_transaction_archive" +
                                          " WHERE id=?",
                                          new ConstantPreparedStatementDataProvider (sID));
      });
      if (eSuccess.isSuccess ())
      {
        nDeleted++;
        if (LOGGER.isDebugEnabled ())
          LOGGER.debug ("Cleaned up archived outbound transaction '" + sID + "'");
      }
      else
      {
        LOGGER.warn ("Failed to cleanup archived outbound transaction '" + sID + "'");
      }
    }
    return nDeleted;
  }

  /** {@inheritDoc} */
  @Nonnegative
  public int cleanupInbound (@NonNull final OffsetDateTime aCutoff,
                             @Nonnegative final int nBatchSize,
                             @NonNull final Predicate <String> aDocumentDeleter)
  {
    ValueEnforcer.notNull (aCutoff, "Cutoff");
    ValueEnforcer.isGT0 (nBatchSize, "BatchSize");
    ValueEnforcer.notNull (aDocumentDeleter, "DocumentDeleter");

    final DBExecutor aExecutor = newExecutor ();
    final ICommonsList <DBResultRow> aRows = aExecutor.queryAll ("SELECT id, document_path FROM " +
                                                                 m_sTableNamePrefix +
                                                                 "inbound_transaction_archive" +
                                                                 " WHERE completed_dt < ?" +
                                                                 " ORDER BY completed_dt" +
                                                                 " LIMIT " +
                                                                 nBatchSize +
                                                                 m_sForUpdateSkipLocked,
                                                                 new ConstantPreparedStatementDataProvider (DBValueHelper.toTimestamp (aCutoff)));
    if (aRows == null || aRows.isEmpty ())
      return 0;

    int nDeleted = 0;
    for (final DBResultRow aRow : aRows)
    {
      final String sID = aRow.getAsString (0);
      final String sDocumentPath = aRow.getAsString (1);

      if (!aDocumentDeleter.test (sDocumentPath))
        continue;

      final ESuccess eSuccess = aExecutor.performInTransaction (() -> {
        aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                          m_sTableNamePrefix +
                                          "inbound_forwarding_attempt_archive" +
                                          " WHERE inbound_transaction_id=?",
                                          new ConstantPreparedStatementDataProvider (sID));
        aExecutor.insertOrUpdateOrDelete ("DELETE FROM " +
                                          m_sTableNamePrefix +
                                          "inbound_transaction_archive" +
                                          " WHERE id=?",
                                          new ConstantPreparedStatementDataProvider (sID));
      });
      if (eSuccess.isSuccess ())
      {
        nDeleted++;
        if (LOGGER.isDebugEnabled ())
          LOGGER.debug ("Cleaned up archived inbound transaction '" + sID + "'");
      }
      else
      {
        LOGGER.warn ("Failed to cleanup archived inbound transaction '" + sID + "'");
      }
    }
    return nDeleted;
  }

  @Override
  public String toString ()
  {
    return ToStringGenerator.getDerived (super.toString ())
                            .append ("TableNamePrefix", m_sTableNamePrefix)
                            .getToString ();
  }
}
