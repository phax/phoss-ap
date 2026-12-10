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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.style.VisibleForTesting;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.inbound.InboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Background scheduler that periodically deletes the claims of the SBDH duplicate detection that
 * are older than <code>duplicate.detection.sbdh.retention</code>. It cannot be configured and runs
 * on every instance, because deleting old claims is idempotent, and without it the claims would
 * grow by one per received document.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public final class ClaimCleanupScheduler
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ClaimCleanupScheduler.class);

  private static final Duration INTERVAL = Duration.ofHours (1);

  private static Timer s_aTimer;

  private ClaimCleanupScheduler ()
  {}

  /**
   * Delete all SBDH claims that are older than the configured retention.
   *
   * @return The number of deleted claims. Always &ge; 0.
   */
  @VisibleForTesting
  static long runCleanup ()
  {
    long nDeleted = 0;
    try
    {
      final OffsetDateTime aCutoff = APBasicMetaManager.getTimestampMgr ()
                                                       .getCurrentDateTimeUTC ()
                                                       .minus (APCoreConfig.getDuplicateDetectionSBDHRetention ());
      nDeleted = APJdbcMetaManager.getClaimMgr ()
                                  .deleteAllClaimedBefore (InboundOrchestrator.CLAIM_TYPE_INBOUND_SBDH, aCutoff);
      if (nDeleted > 0)
        LOGGER.info ("Deleted " + nDeleted + " SBDH claims claimed before " + aCutoff);
      else
        if (LOGGER.isDebugEnabled ())
          LOGGER.debug ("Found no SBDH claims claimed before " + aCutoff);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Error in claim cleanup cycle", ex);

      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        aHandler.onUnexpectedException ("ClaimCleanupScheduler.runCleanup", "Error in claim cleanup cycle", ex);
    }
    return nDeleted;
  }

  /**
   * Start the claim cleanup scheduler. The first cleanup runs after one interval.
   */
  public static void start ()
  {
    LOGGER.info ("Starting phoss AP claim cleanup scheduler with interval " +
                 INTERVAL +
                 " and SBDH retention " +
                 APCoreConfig.getDuplicateDetectionSBDHRetention ());

    final long nIntervalMs = INTERVAL.toMillis ();
    s_aTimer = new Timer ("phoss-ap-claim-cleanup-scheduler", true);
    s_aTimer.scheduleAtFixedRate (new TimerTask ()
    {
      @Override
      public void run ()
      {
        runCleanup ();
      }
    }, nIntervalMs, nIntervalMs);
  }

  /**
   * Stop the claim cleanup scheduler. If it was not started, this method does nothing.
   */
  public static void stop ()
  {
    if (s_aTimer != null)
    {
      s_aTimer.cancel ();
      s_aTimer = null;
      LOGGER.info ("phoss AP claim cleanup scheduler stopped");
    }
  }
}
