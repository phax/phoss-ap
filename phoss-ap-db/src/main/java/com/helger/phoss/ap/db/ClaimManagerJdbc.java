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
import com.helger.annotation.Nonnegative;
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
import com.helger.phoss.ap.api.IClaimManager;
import com.helger.phoss.ap.api.codelist.EClaimStatus;
import com.helger.phoss.ap.api.datetime.IAPTimestampManager;
import com.helger.phoss.ap.api.model.ClaimResult;

/**
 * JDBC-backed implementation of {@link IClaimManager}. Stores the claims in the
 * <code>ap_claim</code> table. The primary key on claim type and claim key makes sure that only
 * one instance can insert a claim, and a claim is only taken over with a conditional
 * update, so that only one of several concurrent runs wins.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public class ClaimManagerJdbc extends AbstractAPJdbcManager implements IClaimManager
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ClaimManagerJdbc.class);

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
  public ClaimManagerJdbc (@NonNull final IAPTimestampManager aTimestampMgr, @NonNull final String sTableNamePrefix)
  {
    super (aTimestampMgr);
    m_sTableName = sTableNamePrefix + "ap_claim";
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
      LOGGER.warn ("Failed to determine the host name for claim logging: " + ex.getMessage ());
      return "unknown";
    }
  }

  @NonNull
  private static String _getClaimDisplayName (@NonNull final String sClaimType, @NonNull final String sClaimKey)
  {
    return "'" + sClaimType + "' claim of '" + sClaimKey + "'";
  }

  /**
   * Read the current status of a claim.
   *
   * @param aExecutor
   *        The executor to use. May not be <code>null</code>.
   * @param sClaimType
   *        The claim type. May not be <code>null</code>.
   * @param sClaimKey
   *        The claim key. May not be <code>null</code>.
   * @return <code>null</code> if the query failed, an empty list if there is no claim, or the list
   *         with the single row of the claim, consisting of the status and the claim date time.
   */
  @Nullable
  private ICommonsList <DBResultRow> _readClaim (@NonNull final DBExecutor aExecutor,
                                                 @NonNull final String sClaimType,
                                                 @NonNull final String sClaimKey)
  {
    return aExecutor.queryAll ("SELECT status, claimed_dt FROM " + m_sTableName + " WHERE claim_type=? AND claim_key=?",
                               new ConstantPreparedStatementDataProvider (sClaimType, sClaimKey));
  }

  @NonNull
  private ClaimResult _insertClaim (@NonNull final String sClaimType,
                                       @NonNull final String sClaimKey,
                                       @NonNull final String sClaimToken,
                                       @NonNull final OffsetDateTime aNow,
                                       @NonNull final OffsetDateTime aLeaseEndDT)
  {
    final DBExecutor aExecutor = newExecutor ();
    // When several instances claim the same item at the same time, the primary key violation is the
    // expected outcome for all but one of them - so it must not be logged as an error
    aExecutor.exceptionCallbacks ().removeAll ();
    final Wrapper <Exception> aInsertEx = new Wrapper <> ();
    final long nRowsAffected = aExecutor.insertOrUpdateOrDelete ("INSERT INTO " +
                                                                 m_sTableName +
                                                                 " (claim_type, claim_key, status, claim_token, claimed_dt, lease_end_dt, finished_dt)" +
                                                                 " VALUES (?,?,?,?,?,?,NULL)",
                                                                 new ConstantPreparedStatementDataProvider (sClaimType,
                                                                                                            sClaimKey,
                                                                                                            EClaimStatus.CLAIMED.getID (),
                                                                                                            sClaimToken,
                                                                                                            DBValueHelper.toTimestamp (aNow),
                                                                                                            DBValueHelper.toTimestamp (aLeaseEndDT)),
                                                                 null,
                                                                 aInsertEx::set);
    if (nRowsAffected == 1)
    {
      if (LOGGER.isDebugEnabled ())
        LOGGER.debug ("Claimed " + _getClaimDisplayName (sClaimType, sClaimKey) + " on host '" + m_sHostName + "'");
      return ClaimResult.claimed (sClaimToken);
    }

    // Check if another instance inserted the claim in the meantime
    final ICommonsList <DBResultRow> aRows = _readClaim (newExecutor (), sClaimType, sClaimKey);
    if (aRows == null || aRows.isEmpty ())
    {
      LOGGER.error ("Failed to insert the claim of " + _getClaimDisplayName (sClaimType, sClaimKey), aInsertEx.get ());
      return ClaimResult.error ();
    }

    if (LOGGER.isDebugEnabled ())
      LOGGER.debug ("The " +
                    _getClaimDisplayName (sClaimType, sClaimKey) +
                    " was claimed by another instance in the meantime - not running it on host '" +
                    m_sHostName +
                    "'");
    return EClaimStatus.getFromIDOrNull (aRows.getFirstOrNull ().getAsString (0)) == EClaimStatus.DONE
                                                                                                             ? ClaimResult.alreadyDone ()
                                                                                                             : ClaimResult.inProgress ();
  }

  @NonNull
  public ClaimResult tryClaim (@NonNull @Nonempty final String sClaimType,
                                  @NonNull @Nonempty final String sClaimKey,
                                  @NonNull final Duration aLeaseDuration,
                                  final boolean bClaimIfDone)
  {
    ValueEnforcer.notEmpty (sClaimType, "ClaimType");
    ValueEnforcer.notEmpty (sClaimKey, "ClaimKey");
    ValueEnforcer.notNull (aLeaseDuration, "LeaseDuration");
    ValueEnforcer.isTrue (aLeaseDuration::isPositive, "LeaseDuration must be positive");

    final String sClaimToken = createUniqueRowID ();
    final OffsetDateTime aNow = now ();
    final OffsetDateTime aLeaseEndDT = aNow.plus (aLeaseDuration);

    final DBExecutor aExecutor = newExecutor ();
    final ICommonsList <DBResultRow> aRows = _readClaim (aExecutor, sClaimType, sClaimKey);
    if (aRows == null)
    {
      LOGGER.error ("Failed to read the claim of " + _getClaimDisplayName (sClaimType, sClaimKey));
      return ClaimResult.error ();
    }

    if (aRows.isEmpty ())
      return _insertClaim (sClaimType, sClaimKey, sClaimToken, aNow, aLeaseEndDT);

    final DBResultRow aRow = aRows.getFirstOrNull ();
    final EClaimStatus eOldStatus = EClaimStatus.getFromIDOrNull (aRow.getAsString (0));
    if (eOldStatus == null)
    {
      LOGGER.error ("The claim of " +
                    _getClaimDisplayName (sClaimType, sClaimKey) +
                    " has the unknown status '" +
                    aRow.getAsString (0) +
                    "'");
      return ClaimResult.error ();
    }

    if (eOldStatus == EClaimStatus.DONE && !bClaimIfDone)
    {
      if (LOGGER.isDebugEnabled ())
        LOGGER.debug ("The " + _getClaimDisplayName (sClaimType, sClaimKey) + " is already done - not running it again");
      return ClaimResult.alreadyDone ();
    }

    final ConstantPreparedStatementDataProvider aPSDP = new ConstantPreparedStatementDataProvider (EClaimStatus.CLAIMED.getID (),
                                                                                                  sClaimToken,
                                                                                                  DBValueHelper.toTimestamp (aNow),
                                                                                                  DBValueHelper.toTimestamp (aLeaseEndDT),
                                                                                                  sClaimType,
                                                                                                  sClaimKey,
                                                                                                  EClaimStatus.FAILED.getID (),
                                                                                                  EClaimStatus.CLAIMED.getID (),
                                                                                                  DBValueHelper.toTimestamp (aNow));
    if (bClaimIfDone)
      aPSDP.addValue (EClaimStatus.DONE.getID ());

    // The conditions are checked again by the database, so that only one of several concurrent runs
    // takes over the claim
    final long nRowsAffected = aExecutor.insertOrUpdateOrDelete ("UPDATE " +
                                                                 m_sTableName +
                                                                 " SET status=?, claim_token=?, claimed_dt=?, lease_end_dt=?, finished_dt=NULL" +
                                                                 " WHERE claim_type=? AND claim_key=?" +
                                                                 " AND (status=? OR (status=? AND lease_end_dt<=?)" +
                                                                 (bClaimIfDone ? " OR status=?" : "") +
                                                                 ")",
                                                                 aPSDP);
    if (nRowsAffected == 1)
    {
      if (eOldStatus == EClaimStatus.CLAIMED)
        LOGGER.warn ("Took over the " +
                     _getClaimDisplayName (sClaimType, sClaimKey) +
                     " on host '" +
                     m_sHostName +
                     "', because the lease of the claim from " +
                     aRow.getAsOffsetDateTime (1) +
                     " expired");
      else
        LOGGER.info ("Claimed the " +
                     eOldStatus.getID () +
                     " " +
                     _getClaimDisplayName (sClaimType, sClaimKey) +
                     " again on host '" +
                     m_sHostName +
                     "'");
      return ClaimResult.claimed (sClaimToken);
    }

    if (nRowsAffected == 0)
    {
      if (LOGGER.isDebugEnabled ())
        LOGGER.debug ("The " +
                      _getClaimDisplayName (sClaimType, sClaimKey) +
                      " is claimed by another run - not running it on host '" +
                      m_sHostName +
                      "'");
      return ClaimResult.inProgress ();
    }

    LOGGER.error ("Failed to take over the claim of " + _getClaimDisplayName (sClaimType, sClaimKey));
    return ClaimResult.error ();
  }

  @NonNull
  private ESuccess _finishClaim (@NonNull @Nonempty final String sClaimType,
                                 @NonNull @Nonempty final String sClaimKey,
                                 @NonNull @Nonempty final String sClaimToken,
                                 @NonNull final EClaimStatus eNewStatus)
  {
    ValueEnforcer.notEmpty (sClaimType, "ClaimType");
    ValueEnforcer.notEmpty (sClaimKey, "ClaimKey");
    ValueEnforcer.notEmpty (sClaimToken, "ClaimToken");

    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("UPDATE " +
                                                                      m_sTableName +
                                                                      " SET status=?, finished_dt=?" +
                                                                      " WHERE claim_type=? AND claim_key=? AND claim_token=? AND status=?",
                                                                      new ConstantPreparedStatementDataProvider (eNewStatus.getID (),
                                                                                                                 DBValueHelper.toTimestamp (now ()),
                                                                                                                 sClaimType,
                                                                                                                 sClaimKey,
                                                                                                                 sClaimToken,
                                                                                                                 EClaimStatus.CLAIMED.getID ()));
    if (nRowsAffected == 1)
    {
      if (LOGGER.isDebugEnabled ())
        LOGGER.debug ("Marked the claim of " +
                      _getClaimDisplayName (sClaimType, sClaimKey) +
                      " as '" +
                      eNewStatus.getID () +
                      "' on host '" +
                      m_sHostName +
                      "'");
      return ESuccess.SUCCESS;
    }

    LOGGER.warn ("Failed to mark the claim of " +
                 _getClaimDisplayName (sClaimType, sClaimKey) +
                 " as '" +
                 eNewStatus.getID () +
                 "' on host '" +
                 m_sHostName +
                 "' - it was already finished or taken over by another run");
    return ESuccess.FAILURE;
  }

  @NonNull
  public ESuccess markDone (@NonNull @Nonempty final String sClaimType,
                           @NonNull @Nonempty final String sClaimKey,
                           @NonNull @Nonempty final String sClaimToken)
  {
    return _finishClaim (sClaimType, sClaimKey, sClaimToken, EClaimStatus.DONE);
  }

  @NonNull
  public ESuccess markFailed (@NonNull @Nonempty final String sClaimType,
                              @NonNull @Nonempty final String sClaimKey,
                              @NonNull @Nonempty final String sClaimToken)
  {
    return _finishClaim (sClaimType, sClaimKey, sClaimToken, EClaimStatus.FAILED);
  }

  @Nonnegative
  public long deleteAllClaimedBefore (@NonNull @Nonempty final String sClaimType,
                                      @NonNull final OffsetDateTime aClaimedBefore)
  {
    ValueEnforcer.notEmpty (sClaimType, "ClaimType");
    ValueEnforcer.notNull (aClaimedBefore, "ClaimedBefore");

    final long nRowsAffected = newExecutor ().insertOrUpdateOrDelete ("DELETE FROM " +
                                                                      m_sTableName +
                                                                      " WHERE claim_type=? AND claimed_dt<?",
                                                                      new ConstantPreparedStatementDataProvider (sClaimType,
                                                                                                                 DBValueHelper.toTimestamp (aClaimedBefore)));
    // A negative value indicates an error, which was already logged by the executor
    return Math.max (nRowsAffected, 0);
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
