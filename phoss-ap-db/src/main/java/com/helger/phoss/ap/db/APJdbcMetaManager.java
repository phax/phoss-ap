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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumSet;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.style.UsedViaReflection;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.exception.InitializationException;
import com.helger.base.lang.clazz.ClassHelper;
import com.helger.base.string.StringImplode;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.db.api.EDatabaseSystemType;
import com.helger.db.api.helper.DBSystemHelper;
import com.helger.db.flyway.FlywayConfiguration;
import com.helger.db.jdbc.DataSourceProviderFromJdbcConfiguration;
import com.helger.phase4.duplicate.IAS4DuplicateManager;
import com.helger.phoss.ap.api.IArchivalManager;
import com.helger.phoss.ap.api.IInboundForwardingAttemptManager;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.IClaimManager;
import com.helger.phoss.ap.api.IOutboundSendingAttemptManager;
import com.helger.phoss.ap.api.IOutboundTransactionManager;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.db.config.APFlywayConfigurationBuilder;
import com.helger.phoss.ap.db.config.APJdbcConfiguration;
import com.helger.phoss.ap.db.flyway.APFlywayMigrator;
import com.helger.scope.IScope;
import com.helger.scope.singleton.AbstractGlobalSingleton;

/**
 * Central class to access all JDBC managers
 *
 * @author Philip Helger
 */
public final class APJdbcMetaManager extends AbstractGlobalSingleton
{
  private static final Logger LOGGER = LoggerFactory.getLogger (APJdbcMetaManager.class);
  private static final EnumSet <EDatabaseSystemType> ALLOWED_DB_TYPES = EnumSet.of (EDatabaseSystemType.POSTGRESQL,
                                                                                    EDatabaseSystemType.MYSQL,
                                                                                    EDatabaseSystemType.H2,
                                                                                    EDatabaseSystemType.DB2);

  private APJdbcConfiguration m_aJdbcConfig;
  private DataSourceProviderFromJdbcConfiguration m_aDSP;
  private OutboundTransactionManagerJdbc m_aOutboundTxMgr;
  private OutboundSendingAttemptManagerJdbc m_aOutboundAttemptMgr;
  private InboundTransactionManagerJdbc m_aInboundTxMgr;
  private IInboundForwardingAttemptManager m_aInboundAttemptMgr;
  private IArchivalManager m_aArchivalMgr;
  private MlsMetricsManagerJdbc m_aMlsMetricsMgr;
  private AS4DuplicateManagerJdbc m_aAS4DuplicateMgr;
  private ClaimManagerJdbc m_aClaimMgr;

  /**
   * @deprecated Only called via reflection
   */
  @Deprecated (forRemoval = false)
  @UsedViaReflection
  public APJdbcMetaManager ()
  {}

  /**
   * @param eDBType
   *        The database type to check. May be <code>null</code>.
   * @return <code>true</code> if the database type is supported by phoss AP.
   * @since 0.13.3
   */
  public static boolean isAllowedDatabaseType (@Nullable final EDatabaseSystemType eDBType)
  {
    return eDBType != null && ALLOWED_DB_TYPES.contains (eDBType);
  }

  /**
   * @param sConfiguredDBType
   *        The configured database type as is. May be <code>null</code>.
   * @return The error message for a missing or unsupported database type. Never <code>null</code>.
   * @since 0.13.3
   */
  @NonNull
  public static String getInvalidDatabaseTypeMessage (@Nullable final String sConfiguredDBType)
  {
    return "The database type MUST be provided and MUST be one of " +
           StringImplode.imploder ().source (ALLOWED_DB_TYPES, EDatabaseSystemType::getID).separator (", ").build () +
           " - provided value is '" +
           sConfiguredDBType +
           "'";
  }

  /**
   * @return The global singleton instance of this manager. Never <code>null</code>.
   */
  @NonNull
  public static APJdbcMetaManager getInstance ()
  {
    return getGlobalSingleton (APJdbcMetaManager.class);
  }

  @Override
  protected void onAfterInstantiation (@NonNull final IScope aScope)
  {
    LOGGER.info ("Initializing " + ClassHelper.getClassLocalName (this));
    try
    {
      // Init JDBC configuration
      final IConfigWithFallback aConfig = APConfigProvider.getConfig ();
      m_aJdbcConfig = new APJdbcConfiguration (aConfig);

      // Resolve database type
      final EDatabaseSystemType eDBType = m_aJdbcConfig.getJdbcDatabaseSystemType ();
      if (!isAllowedDatabaseType (eDBType))
        throw new IllegalStateException (getInvalidDatabaseTypeMessage (m_aJdbcConfig.getJdbcDatabaseType ()));

      // Run Flyway
      final FlywayConfiguration aFlywayConfig = new APFlywayConfigurationBuilder (aConfig, m_aJdbcConfig).build ();
      APFlywayMigrator.runFlyway (m_aJdbcConfig, aFlywayConfig);

      // Create DataSource and DBExecutor
      m_aDSP = new DataSourceProviderFromJdbcConfiguration (m_aJdbcConfig);
      APDBExecutor.setDataSourceProvider (m_aDSP);

      // Create managers
      final String sTableNamePrefix = DBSystemHelper.getTableNamePrefix (m_aJdbcConfig.getJdbcDatabaseSystemType (),
                                                                         m_aJdbcConfig.getJdbcSchema ());
      final var aTimestampMgr = APBasicMetaManager.getTimestampMgr ();
      m_aOutboundTxMgr = new OutboundTransactionManagerJdbc (aTimestampMgr, sTableNamePrefix);
      m_aOutboundAttemptMgr = new OutboundSendingAttemptManagerJdbc (aTimestampMgr, sTableNamePrefix);
      m_aInboundTxMgr = new InboundTransactionManagerJdbc (aTimestampMgr, sTableNamePrefix, eDBType);
      m_aInboundAttemptMgr = new InboundForwardingAttemptManagerJdbc (aTimestampMgr, sTableNamePrefix);
      m_aArchivalMgr = new ArchivalManagerJdbc (aTimestampMgr, sTableNamePrefix, eDBType);
      m_aMlsMetricsMgr = new MlsMetricsManagerJdbc (aTimestampMgr, sTableNamePrefix);
      m_aAS4DuplicateMgr = new AS4DuplicateManagerJdbc (aTimestampMgr, sTableNamePrefix);
      m_aClaimMgr = new ClaimManagerJdbc (aTimestampMgr, sTableNamePrefix);

      LOGGER.info (ClassHelper.getClassLocalName (this) + " was initialized");
    }
    catch (final Exception ex)
    {
      throw new InitializationException ("Failed to init " + ClassHelper.getClassLocalName (this), ex);
    }
  }

  @Override
  protected void onBeforeDestroy (@NonNull final IScope aScopeToBeDestroyed) throws Exception
  {
    LOGGER.info ("Shutting down " + ClassHelper.getClassLocalName (this));
    if (m_aDSP != null)
    {
      try
      {
        m_aDSP.close ();
      }
      catch (final Exception ex)
      {
        LOGGER.error ("Error closing DataSource", ex);
      }
    }
  }

  /**
   * Check if a usable connection to the AP database can be obtained. A connection is taken from the
   * connection pool and validated, so that a database that went down after the connection was
   * pooled is detected as well. If this manager is not (or no longer) initialised, no connection is
   * established and <code>false</code> is returned.
   *
   * @param nValidationTimeoutSeconds
   *        The timeout in seconds for validating the connection. Must be &gt; 0, because 0 means "no
   *        timeout" for the JDBC driver.
   * @return <code>true</code> if a valid connection could be obtained, <code>false</code>
   *         otherwise.
   * @since 0.15.2
   */
  public static boolean isDBConnectionPossible (final int nValidationTimeoutSeconds)
  {
    ValueEnforcer.isGT0 (nValidationTimeoutSeconds, "ValidationTimeoutSeconds");

    // Never trigger the initialisation from here
    final APJdbcMetaManager aInstance = getGlobalSingletonIfInstantiated (APJdbcMetaManager.class);
    if (aInstance == null)
      return false;

    final DataSourceProviderFromJdbcConfiguration aDSP = aInstance.m_aDSP;
    if (aDSP == null)
      return false;

    try (final Connection aConnection = aDSP.getDataSource ().getConnection ())
    {
      // The connection may be a pooled one that was established before the database went down
      return aConnection.isValid (nValidationTimeoutSeconds);
    }
    catch (final SQLException | RuntimeException ex)
    {
      if (LOGGER.isDebugEnabled ())
        LOGGER.debug ("Failed to establish a usable database connection", ex);
      return false;
    }
  }

  /**
   * @return The JDBC configuration used by this manager. Never <code>null</code>.
   */
  @NonNull
  public static APJdbcConfiguration getJdbcConfig ()
  {
    return getInstance ().m_aJdbcConfig;
  }

  /**
   * @return The outbound transaction manager. Never <code>null</code>.
   */
  @NonNull
  public static IOutboundTransactionManager getOutboundTransactionMgr ()
  {
    return getInstance ().m_aOutboundTxMgr;
  }

  /**
   * @return The outbound sending attempt manager. Never <code>null</code>.
   */
  @NonNull
  public static IOutboundSendingAttemptManager getOutboundSendingAttemptMgr ()
  {
    return getInstance ().m_aOutboundAttemptMgr;
  }

  /**
   * @return The inbound transaction manager. Never <code>null</code>.
   */
  @NonNull
  public static IInboundTransactionManager getInboundTransactionMgr ()
  {
    return getInstance ().m_aInboundTxMgr;
  }

  /**
   * @return The inbound forwarding attempt manager. Never <code>null</code>.
   */
  @NonNull
  public static IInboundForwardingAttemptManager getInboundForwardingAttemptMgr ()
  {
    return getInstance ().m_aInboundAttemptMgr;
  }

  /**
   * @return The archival manager. Never <code>null</code>.
   */
  @NonNull
  public static IArchivalManager getArchivalMgr ()
  {
    return getInstance ().m_aArchivalMgr;
  }

  /**
   * @return The MLS metrics manager for SLA calculations. Never <code>null</code>.
   */
  @NonNull
  public static MlsMetricsManagerJdbc getMlsMetricsMgr ()
  {
    return getInstance ().m_aMlsMetricsMgr;
  }

  /**
   * @return The AS4 incoming duplicate manager. Never <code>null</code>.
   */
  @NonNull
  public static IAS4DuplicateManager getAS4DuplicateMgr ()
  {
    return getInstance ().m_aAS4DuplicateMgr;
  }

  /**
   * @return The claim manager. Never <code>null</code>.
   * @since 0.15.0
   */
  @NonNull
  public static IClaimManager getClaimMgr ()
  {
    return getInstance ().m_aClaimMgr;
  }
}
