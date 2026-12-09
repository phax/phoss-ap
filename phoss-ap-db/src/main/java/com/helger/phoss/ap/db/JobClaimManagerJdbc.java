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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonempty;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.state.ESuccess;
import com.helger.base.string.StringHelper;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.base.wrapper.Wrapper;
import com.helger.collection.commons.ICommonsList;
import com.helger.db.api.helper.DBValueHelper;
import com.helger.db.jdbc.callback.ConstantPreparedStatementDataProvider;
import com.helger.db.jdbc.executor.DBExecutor;
import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.phoss.ap.api.IJobClaimManager;
import com.helger.phoss.ap.api.codelist.EJobClaimStatus;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.model.JobClaimResult;

/**
 * JDBC-backed implementation of {@link IJobClaimManager}. Stores the claims in the
 * <code>ap_job_claim</code> table. The primary key on job key and period key makes sure that only
 * one instance can insert the claim of a period, and a claim is only taken over with a conditional
 * update, so that only one of several concurrent runs wins.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public class JobClaimManagerJdbc extends AbstractAPJdbcManager implements IJobClaimManager
{
  private static final Logger LOGGER = LoggerFactory.getLogger (JobClaimManagerJdbc.class);

  private final String m_sTableName;
  private final String m_sHostName;

  /**
   * Constructor.
   *
   * @param aTimestampMgr
   *        The timestamp manager to use. May not be <code>null</code>.
   * @param sTableNamePrefix
   *        The database table name prefix. May not be <code>null</code>.
   */
  public JobClaimManagerJdbc (@NonNull final IAPTimestampManager aTimestampMgr, @NonNull final String sTableNamePrefix)
  {
    super (aTimestampMgr);
    m_sTableName = sTableNamePrefix + "ap_job_claim";
    m_sHostName = _determineHostName ();
  }

  /**
   * @return The name of the host this instance runs on. It is only used for logging, so that the
   *         instance that won a claim can be identified. Never <code>null</code>.
   */
  @NonNull
  private static String _determineHostName ()
  {
    // Set in containers - avoids a potentially slow name lookup
    final String sEnvHostName = System.getenv ("HOSTNAME");
    if (StringHelper.isNotEmpty (sEnvHostName))
      return sEnvHostName;

    try
    {
      return InetAddress.getLocalHost ().getHostName ();
    }
    catch (final UnknownHostException ex)
    {
      LOGGER.warn ("Failed to determine the host name for job claim logging: " + ex.getMessage ());
      return "unknown";
    }
  }

  @NonNull
  private static String _getClaimDisplayName (@NonNull final String sJobKey, @NonNull final String sPeriodKey)
  {
    return "job '" + sJobKey + "' for period '" + sPeriodKey + "'";
  }

  /**
   * Read the current status of a claim.
   *
   * @param aExecutor
   *        The executor to use. May not be <code>null</code>.
   * @param sJobKey
   *        The job key. May not be <code>null</code>.
   * @param sPeriodKey
   *        The period key. May not be <code>null</code>.
   * @return <code>null</code> if the query failed, an empty list if there is no claim, or the list
   *         with the single row of the claim, consisting of the status and the claim date time.
   */
  @Nullable
  private ICommonsList <DBResultRow> _readClaim (@NonNull final DBExecutor aExecutor,
                                                 @NonNull final String sJobKey,
                                                 @NonNull final String sPeriodKey)
  {
    return aExecutor.queryAll ("SELECT status, claimed_dt FROM " + m_sTableName + " WHERE job_key=? AND period_key=?",
                               new ConstantPreparedStatementDataProvider (sJobKey, sPeriodKey));
  }

  @NonNull
  private JobClaimResult _insertClaim (@NonNull final String sJobKey,
                                       @NonNull final String sPeriodKey,
                                       @NonNull final String sClaimToken,
                                       @NonNull final OffsetDateTime aNow,
                                       @NonNull final OffsetDateTime aLeaseEndDT)
  {
    final DBExecutor aExecutor = newExecutor ();
    // When several instances start the same job at the same time, the primary key violation is the
    // expected outcome for all but one of them - so it must not be logged as an error
    aExecutor.exceptionCallbacks ().removeAll ();
    final Wrapper <Exception> aInsertEx = new Wrapper <> ();
    final long nRowsAffected = aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                                                 m_sTableName +
                                                                 " (job_key, period_key, status, claim_token, claimed_dt, lease_end_dt, finished_dt)" +
                                                                 " VALUES (?,?,?,?,?,?,NULL)",
                                                                 new ConstantPreparedStatementDataProvider (sJobKey,
                                                                                                            sPeriodKey,
                                                                                                            EJobClaimStatus.CLAIMED.getID (),
                                                                                                            sClaimToken,
                                                                                                            DBValueHelper.toTimestamp (aNow),
                                                                                                            DBValueHelper.toTimestamp (aLeaseEndDT)),
                                                                 null,
                                                                 aInsertEx::set);
    if (nRowsAffected == 1)
    {
      LOGGER.info ("Claimed " + _getClaimDisplayName (sJobKey, sPeriodKey) + " on host '" + m_sHostName + "'");
      return JobClaimResult.claimed (sClaimToken);
    }

    // Check if another instance inserted the claim in the meantime
    final ICommonsList <DBResultRow> aRows = _readClaim (newExecutor (), sJobKey, sPeriodKey);
    if (aRows == null || aRows.isEmpty ())
    {
      LOGGER.error ("Failed to insert the claim of " + _getClaimDisplayName (sJobKey, sPeriodKey), aInsertEx.get ());
      return JobClaimResult.error ();
    }

    LOGGER.info ("The " +
                 _getClaimDisplayName (sJobKey, sPeriodKey) +
                 " was claimed by another instance in the meantime - not running it on host '" +
                 m_sHostName +
                 "'");
    return EJobClaimStatus.getFromIDOrNull (aRows.getFirstOrNull ().getAsString (0)) == EJobClaimStatus.DONE
                                                                                                             ? JobClaimResult.alreadyDone ()
                                                                                                             : JobClaimResult.inProgress ();
  }

  @NonNull
  public JobClaimResult tryClaim (@NonNull @Nonempty final String sJobKey,
                                  @NonNull @Nonempty final String sPeriodKey,
                                  @NonNull final Duration aLeaseDuration,
                                  final boolean bClaimIfDone)
  {
    ValueEnforcer.notEmpty (sJobKey, "JobKey");
    ValueEnforcer.notEmpty (sPeriodKey, "PeriodKey");
    ValueEnforcer.notNull (aLeaseDuration, "LeaseDuration");
    ValueEnforcer.isTrue (aLeaseDuration::isPositive, "LeaseDuration must be positive");

    final String sClaimToken = createUniqueRowID ();
    final OffsetDateTime aNow = now ();
    final OffsetDateTime aLeaseEndDT = aNow.plus (aLeaseDuration);

    final DBExecutor aExecutor = newExecutor ();
    final ICommonsList <DBResultRow> aRows = _readClaim (aExecutor, sJobKey, sPeriodKey);
    if (aRows == null)
    {
      LOGGER.error ("Failed to read the claim of " + _getClaimDisplayName (sJobKey, sPeriodKey));
      return JobClaimResult.error ();
    }

    if (aRows.isEmpty ())
      return _insertClaim (sJobKey, sPeriodKey, sClaimToken, aNow, aLeaseEndDT);

    final DBResultRow aRow = aRows.getFirstOrNull ();
    final EJobClaimStatus eOldStatus = EJobClaimStatus.getFromIDOrNull (aRow.getAsString (0));
    if (eOldStatus == null)
    {
      LOGGER.error ("The claim of " +
                    _getClaimDisplayName (sJobKey, sPeriodKey) +
                    " has the unknown status '" +
                    aRow.getAsString (0) +
                    "'");
      return JobClaimResult.error ();
    }

    if (eOldStatus == EJobClaimStatus.DONE && !bClaimIfDone)
    {
      LOGGER.info ("The " + _getClaimDisplayName (sJobKey, sPeriodKey) + " is already done - not running it again");
      return JobClaimResult.alreadyDone ();
    }

    final ConstantPreparedStatementDataProvider aPSDP = new ConstantPreparedStatementDataProvider (EJobClaimStatus.CLAIMED.getID (),
                                                                                                  sClaimToken,
                                                                                                  DBValueHelper.toTimestamp (aNow),
                                                                                                  DBValueHelper.toTimestamp (aLeaseEndDT),
                                                                                                  sJobKey,
                                                                                                  sPeriodKey,
                                                                                                  EJobClaimStatus.FAILED.getID (),
                                                                                                  EJobClaimStatus.CLAIMED.getID (),
                                                                                                  DBValueHelper.toTimestamp (aNow));
    if (bClaimIfDone)
      aPSDP.addValue (EJobClaimStatus.DONE.getID ());

    // The conditions are checked again by the database, so that only one of several concurrent runs
    // takes over the claim
    final long nRowsAffected = aExecutor.insertOrUpdateOrDelete ("UPDATE " +
                                                                 m_sTableName +
                                                                 " SET status=?, claim_token=?, claimed_dt=?, lease_end_dt=?, finished_dt=NULL" +
                                                                 " WHERE job_key=? AND period_key=?" +
                                                                 " AND (status=? OR (status=? AND lease_end_dt<=?)" +
                                                                 (bClaimIfDone ? " OR status=?" : "") +
                                                                 ")",
                                                                 aPSDP);
    if (nRowsAffected == 1)
    {
      if (eOldStatus == EJobClaimStatus.CLAIMED)
        LOGGER.warn ("Took over the " +
                     _getClaimDisplayName (sJobKey, sPeriodKey) +
                     " on host '" +
                     m_sHostName +
                     "', because the lease of the claim from " +
                     aRow.getAsOffsetDateTime (1) +
                     " expired");
      else
        LOGGER.info ("Claimed the " +
                     eOldStatus.getID () +
                     " " +
                     _getClaimDisplayName (sJobKey, sPeriodKey) +
                     " again on host '" +
                     m_sHostName +
                     "'");
      return JobClaimResult.claimed (sClaimToken);
    }

    if (nRowsAffected == 0)
    {
      LOGGER.info ("The " +
                   _getClaimDisplayName (sJobKey, sPeriodKey) +
                   " is claimed by another run - not running it on host '" +
                   m_sHostName +
                   "'");
      return JobClaimResult.inProgress ();
    }

    LOGGER.error ("Failed to take over the claim of " + _getClaimDisplayName (sJobKey, sPeriodKey));
    return JobClaimResult.error ();
  }

  @NonNull
  private ESuccess _finishClaim (@NonNull @Nonempty final String sJobKey,
                                 @NonNull @Nonempty final String sPeriodKey,
                                 @NonNull @Nonempty final String sClaimToken,
                                 @NonNull final EJobClaimStatus eNewStatus)
  {
    ValueEnforcer.notEmpty (sJobKey, "JobKey");
    ValueEnforcer.notEmpty (sPeriodKey, "PeriodKey");
    ValueEnforcer.notEmpty (sClaimToken, "ClaimToken");

    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?, finished_dt=?" +
                                                                      " WHERE job_key=? AND period_key=? AND claim_token=? AND status=?",
                                                                      new ConstantPreparedStatementDataProvider (eNewStatus.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ()),
                                                                                                                 sJobKey,
                                                                                                                 sPeriodKey,
                                                                                                                 sClaimToken,
                                                                                                                 EJobClaimStatus.CLAIMED.getID ()));
    if (nRowsAffected == 1)
    {
      LOGGER.info ("Marked the claim of " +
                   _getClaimDisplayName (sJobKey, sPeriodKey) +
                   " as '" +
                   eNewStatus.getID () +
                   "' on host '" +
                   m_sHostName +
                   "'");
      return ESuccess.SUCCESS;
    }

    LOGGER.warn ("Failed to mark the claim of " +
                 _getClaimDisplayName (sJobKey, sPeriodKey) +
                 " as '" +
                 eNewStatus.getID () +
                 "' on host '" +
                 m_sHostName +
                 "' - it was already finished or taken over by another run");
    return ESuccess.FAILURE;
  }

  @NonNull
  public ESuccess markDone (@NonNull @Nonempty final String sJobKey,
                           @NonNull @Nonempty final String sPeriodKey,
                           @NonNull @Nonempty final String sClaimToken)
  {
    return _finishClaim (sJobKey, sPeriodKey, sClaimToken, EJobClaimStatus.DONE);
  }

  @NonNull
  public ESuccess markFailed (@NonNull @Nonempty final String sJobKey,
                              @NonNull @Nonempty final String sPeriodKey,
                              @NonNull @Nonempty final String sClaimToken)
  {
    return _finishClaim (sJobKey, sPeriodKey, sClaimToken, EJobClaimStatus.FAILED);
  }

  @Override
  public String toString ()
  {
    return ToStringGenerator.getDerived (super.toString ())
                            .append ("TableName", m_sTableName)
                            .append ("HostName", m_sHostName)
                            .getToString ();
  }
}
