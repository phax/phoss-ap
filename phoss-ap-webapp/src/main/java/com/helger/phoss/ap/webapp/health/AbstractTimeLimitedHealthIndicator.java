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
package com.helger.phoss.ap.webapp.health;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import com.helger.annotation.concurrent.GuardedBy;
import com.helger.annotation.style.VisibleForTesting;
import com.helger.base.concurrent.BasicThreadFactory;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.phoss.ap.core.APCoreConfig;

/**
 * Base class for health indicators whose check may block, like waiting for a database connection.
 * The check runs in a separate thread, so that it can never block the calling HTTP thread longer
 * than {@link APCoreConfig#getManagementHealthDatabaseTimeout()}. If the check does not finish in
 * time, the component is reported as down.<br>
 * A check that is still running is not started a second time: the next health request waits for
 * the running check instead. So a hanging database does not lead to more and more blocked threads.
 *
 * @author Philip Helger
 * @since 0.15.2
 */
public abstract class AbstractTimeLimitedHealthIndicator implements HealthIndicator
{
  public static final String DETAIL_REASON = "reason";

  private static final Logger LOGGER = LoggerFactory.getLogger (AbstractTimeLimitedHealthIndicator.class);
  private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool (BasicThreadFactory.builder ()
                                                                                                   .namingPattern ("phoss-ap-health-%d")
                                                                                                   .daemon (true)
                                                                                                   .build ());

  private final String m_sDisplayName;
  @GuardedBy ("this")
  private Future <Boolean> m_aRunningCheck;

  /**
   * @param sDisplayName
   *        The name of the checked component, for logging. May neither be <code>null</code> nor
   *        empty.
   */
  protected AbstractTimeLimitedHealthIndicator (@NonNull final String sDisplayName)
  {
    ValueEnforcer.notEmpty (sDisplayName, "DisplayName");
    m_sDisplayName = sDisplayName;
  }

  @NonNull
  private synchronized Future <Boolean> _getOrStartCheck (@NonNull final Duration aTimeout)
  {
    if (m_aRunningCheck == null || m_aRunningCheck.isDone ())
      m_aRunningCheck = EXECUTOR.submit ( () -> Boolean.valueOf (isReachable (aTimeout)));
    return m_aRunningCheck;
  }

  @NonNull
  private static Health _down (@NonNull final String sReason)
  {
    return Health.down ().withDetail (DETAIL_REASON, sReason).build ();
  }

  /**
   * Check if the component is reachable. This is called in a separate thread.
   *
   * @param aTimeout
   *        The maximum duration the check should take. Implementations should use it to bound
   *        their own calls where possible. Never <code>null</code>.
   * @return <code>true</code> if the component is reachable, <code>false</code> if not.
   * @throws Exception
   *         In case of an error. This is handled like <code>false</code>.
   */
  protected abstract boolean isReachable (@NonNull Duration aTimeout) throws Exception;

  /**
   * Run the check, but wait at most the provided duration for it.
   *
   * @param aTimeout
   *        The maximum duration to wait. Must be &gt; 0.
   * @return The health. Never <code>null</code>.
   */
  @VisibleForTesting
  @NonNull
  final Health checkHealth (@NonNull final Duration aTimeout)
  {
    ValueEnforcer.isTrue (aTimeout.isPositive (), "Timeout must be positive");

    final Future <Boolean> aFuture = _getOrStartCheck (aTimeout);
    try
    {
      if (aFuture.get (aTimeout.toMillis (), TimeUnit.MILLISECONDS).booleanValue ())
        return Health.up ().build ();
      return _down ("not reachable");
    }
    catch (final TimeoutException ex)
    {
      // The check is not cancelled, so that the next request waits for it instead of starting
      // another one
      LOGGER.warn ("The health check of " + m_sDisplayName + " did not finish within " + aTimeout);
      return _down ("no answer within " + aTimeout);
    }
    catch (final InterruptedException ex)
    {
      Thread.currentThread ().interrupt ();
      return _down ("interrupted");
    }
    catch (final ExecutionException ex)
    {
      LOGGER.warn ("The health check of " + m_sDisplayName + " failed", ex.getCause ());
      return _down ("check failed");
    }
  }

  @NonNull
  public Health health ()
  {
    return checkHealth (APCoreConfig.getManagementHealthDatabaseTimeout ());
  }
}
