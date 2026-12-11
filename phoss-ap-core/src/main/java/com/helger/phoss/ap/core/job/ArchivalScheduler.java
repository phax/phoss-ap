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
package com.helger.phoss.ap.core.job;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Timer;
import java.util.TimerTask;

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonnegative;
import com.helger.base.timing.StopWatch;
import com.helger.collection.commons.ICommonsList;
import com.helger.phoss.ap.api.codelist.EMlsSendingTrigger;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.otel.CPhossAPOtel;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.telemetry.Telemetry;
import com.helger.telemetry.ETelemetrySpanKind;
import com.helger.telemetry.ITelemetrySpan;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Background scheduler that periodically archives completed inbound and outbound transactions.
 *
 * @author Philip Helger
 */
public final class ArchivalScheduler
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ArchivalScheduler.class);

  // Added to the MLS reception timeout, so that the missing MLS check had its chance before the
  // transaction is archived
  private static final Duration MLS_PENDING_ARCHIVAL_MARGIN = Duration.ofHours (1);

  private static Timer s_aTimer;

  private ArchivalScheduler ()
  {}

  // Failed transactions completed before this date time are archived even if they were not closed
  @NonNull
  private static OffsetDateTime _getFailedCutoffDT ()
  {
    return APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ().minus (APCoreConfig.getArchivalFailedDelay ());
  }

  /**
   * @return The date time before which a sent transaction that is still waiting for its MLS must
   *         have been sent to be archived. A late MLS can only be correlated with a live
   *         transaction, and the missing MLS check only looks at live transactions. If that check is
   *         disabled, the default timeout is used, so that a late MLS can still be correlated.
   */
  @NonNull
  private static OffsetDateTime _getMlsPendingCutoffDT ()
  {
    Duration aTimeout = APCoreConfig.getMlsReceptionTimeout ();
    if (aTimeout.isZero ())
      aTimeout = APConfigurationProperties.MLS_RECEPTION_TIMEOUT_DEFAULT;
    return APBasicMetaManager.getTimestampMgr ()
                             .getCurrentDateTimeUTC ()
                             .minus (aTimeout)
                             .minus (MLS_PENDING_ARCHIVAL_MARGIN);
  }

  private static void _archiveOutbound (@Nonnegative final int nBatchSize)
  {
    final var aOutboundMgr = APJdbcMetaManager.getOutboundTransactionMgr ();
    final var aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final StopWatch aSW = StopWatch.createdStarted ();
    int nArchived = 0;

    try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_SCHEDULER_CYCLE,
                                                           ETelemetrySpanKind.INTERNAL)
                                               .setAttribute (CPhossAPOtel.ATTR_SCHEDULER_NAME, "archival")
                                               .setAttribute (CPhossAPOtel.ATTR_IS_OUTBOUND, true))
    {
      try
      {
        final OffsetDateTime aFailedCutoffDT = _getFailedCutoffDT ();
        final OffsetDateTime aMlsPendingCutoffDT = _getMlsPendingCutoffDT ();
        final ICommonsList <IOutboundTransaction> aTransactions = aOutboundMgr.getAllForArchival (nBatchSize,
                                                                                                  aFailedCutoffDT,
                                                                                                  aMlsPendingCutoffDT);
        if (aTransactions.isNotEmpty ())
        {
          LOGGER.info ("Archiving " + aTransactions.size () + " outbound transactions");
          for (final IOutboundTransaction aTx : aTransactions)
          {
            if (aArchivalMgr.archiveOutboundTransaction (aTx.getID (), aFailedCutoffDT, aMlsPendingCutoffDT)
                            .isSuccess ())
              nArchived++;
          }
        }
        else
        {
          if (LOGGER.isDebugEnabled ())
            LOGGER.debug ("Found no outbound transactions for archiving");
        }
      }
      catch (final Exception ex)
      {
        LOGGER.error ("Error in outbound archival cycle", ex);

        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
          aHandler.onUnexpectedException ("ArchivalScheduler._archiveOutbound", "Error in outbound archival cycle", ex);
      }
      finally
      {
        aSpan.setAttribute (CPhossAPOtel.ATTR_SCHEDULER_ITEMS, nArchived);
      }
    }

    final Duration aCycleDuration = aSW.stopAndGetDuration ();
    for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
      aHandler.onArchivalSchedulerCycle (true, nArchived, aCycleDuration);
  }

  private static void _archiveInbound (@Nonnegative final int nBatchSize)
  {
    final var aInboundMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    final var aArchivalMgr = APJdbcMetaManager.getArchivalMgr ();
    final StopWatch aSW = StopWatch.createdStarted ();
    int nArchived = 0;

    try (final ITelemetrySpan aSpan = Telemetry.startSpan (CPhossAPOtel.SPAN_SCHEDULER_CYCLE,
                                                           ETelemetrySpanKind.INTERNAL)
                                               .setAttribute (CPhossAPOtel.ATTR_SCHEDULER_NAME, "archival")
                                               .setAttribute (CPhossAPOtel.ATTR_IS_OUTBOUND, false))
    {
      try
      {
        final boolean bExcludeMlsPending = APCoreConfig.getMlsSendingTrigger () == EMlsSendingTrigger.API &&
                                           APCoreConfig.isMlsSendingEnabled ();
        final OffsetDateTime aFailedCutoffDT = _getFailedCutoffDT ();
        final ICommonsList <IInboundTransaction> aTransactions = aInboundMgr.getAllForArchival (nBatchSize,
                                                                                                bExcludeMlsPending,
                                                                                                aFailedCutoffDT);
        if (aTransactions.isNotEmpty ())
        {
          LOGGER.info ("Archiving " + aTransactions.size () + " inbound transactions");
          for (final IInboundTransaction aTx : aTransactions)
          {
            if (aArchivalMgr.archiveInboundTransaction (aTx.getID (), bExcludeMlsPending, aFailedCutoffDT)
                            .isSuccess ())
              nArchived++;
          }
        }
        else
        {
          if (LOGGER.isDebugEnabled ())
            LOGGER.debug ("Found no inbound transactions for archiving");
        }
      }
      catch (final Exception ex)
      {
        LOGGER.error ("Error in inbound archival cycle", ex);

        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
          aHandler.onUnexpectedException ("ArchivalScheduler._archiveInbound", "Error in inbound archival cycle", ex);
      }
      finally
      {
        aSpan.setAttribute (CPhossAPOtel.ATTR_SCHEDULER_ITEMS, nArchived);
      }
    }

    final Duration aCycleDuration = aSW.stopAndGetDuration ();
    for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
      aHandler.onArchivalSchedulerCycle (false, nArchived, aCycleDuration);
  }

  /**
   * Start the archival scheduler. If the archival scheduler is disabled via configuration, this
   * method does nothing.
   */
  public static void start ()
  {
    if (!APCoreConfig.isArchivalSchedulerEnabled ())
    {
      LOGGER.info ("phoss AP archival scheduler is disabled");
      return;
    }

    // The configuration was verified by StartupCheckArchivalScheduler
    final int nBatchSize = APCoreConfig.getArchivalSchedulerBatchSize ();

    final Duration aInterval = APCoreConfig.getArchivalSchedulerInterval ();
    final long nIntervalMs = aInterval.toMillis ();
    LOGGER.info ("Starting phoss AP archival scheduler with interval " + aInterval + " and batch size " + nBatchSize);

    s_aTimer = new Timer ("phoss-ap-archival-scheduler", true);
    s_aTimer.scheduleAtFixedRate (new TimerTask ()
    {
      @Override
      public void run ()
      {
        _archiveOutbound (nBatchSize);
        _archiveInbound (nBatchSize);
      }
    }, nIntervalMs, nIntervalMs);
  }

  /**
   * Stop the archival scheduler. If it was not started, this method does nothing.
   */
  public static void stop ()
  {
    if (s_aTimer != null)
    {
      s_aTimer.cancel ();
      s_aTimer = null;
      LOGGER.info ("phoss AP archival scheduler stopped");
    }
  }
}
