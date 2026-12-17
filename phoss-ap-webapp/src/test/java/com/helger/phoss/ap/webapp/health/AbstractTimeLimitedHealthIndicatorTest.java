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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import com.helger.base.timing.StopWatch;

/**
 * Test class for {@link AbstractTimeLimitedHealthIndicator}.
 *
 * @author Philip Helger
 */
final class AbstractTimeLimitedHealthIndicatorTest
{
  private static final Duration TIMEOUT = Duration.ofMillis (200);

  @FunctionalInterface
  private interface ICheck
  {
    boolean isReachable () throws Exception;
  }

  private static final class MockIndicator extends AbstractTimeLimitedHealthIndicator
  {
    private final ICheck m_aCheck;
    private final AtomicInteger m_aInvocations = new AtomicInteger (0);

    MockIndicator (@NonNull final ICheck aCheck)
    {
      super ("mock");
      m_aCheck = aCheck;
    }

    @Override
    protected boolean isReachable (@NonNull final Duration aTimeout) throws Exception
    {
      m_aInvocations.incrementAndGet ();
      return m_aCheck.isReachable ();
    }
  }

  @Test
  void testUp ()
  {
    final Health aHealth = new MockIndicator ( () -> true).checkHealth (TIMEOUT);
    assertEquals (Status.UP, aHealth.getStatus ());
    assertTrue (aHealth.getDetails ().isEmpty ());
  }

  @Test
  void testDown ()
  {
    final Health aHealth = new MockIndicator ( () -> false).checkHealth (TIMEOUT);
    assertEquals (Status.DOWN, aHealth.getStatus ());
    assertEquals ("not reachable", aHealth.getDetails ().get (AbstractTimeLimitedHealthIndicator.DETAIL_REASON));
  }

  @Test
  void testException ()
  {
    final Health aHealth = new MockIndicator ( () -> {
      throw new IllegalStateException ("Expected test exception");
    }).checkHealth (TIMEOUT);
    assertEquals (Status.DOWN, aHealth.getStatus ());
    assertEquals ("check failed", aHealth.getDetails ().get (AbstractTimeLimitedHealthIndicator.DETAIL_REASON));
  }

  @Test
  void testHangingCheckIsBoundedAndNotStartedTwice () throws Exception
  {
    final CountDownLatch aRelease = new CountDownLatch (1);
    final MockIndicator aIndicator = new MockIndicator ( () -> aRelease.await (30, TimeUnit.SECONDS));
    try
    {
      // A hanging check is reported as down after the timeout
      final StopWatch aSW = StopWatch.createdStarted ();
      Health aHealth = aIndicator.checkHealth (TIMEOUT);
      assertTrue (aSW.stopAndGetMillis () < 5_000, "Waited " + aSW.getMillis () + " ms");
      assertEquals (Status.DOWN, aHealth.getStatus ());
      assertEquals ("no answer within " + TIMEOUT,
                    aHealth.getDetails ().get (AbstractTimeLimitedHealthIndicator.DETAIL_REASON));

      // The next request waits for the still running check instead of starting another one
      aHealth = aIndicator.checkHealth (TIMEOUT);
      assertEquals (Status.DOWN, aHealth.getStatus ());
      assertEquals (1, aIndicator.m_aInvocations.get ());
    }
    finally
    {
      aRelease.countDown ();
    }

    // Once released, the indicator is up again - with the result of the running check or of a new
    // one, depending on whether the running check already finished
    assertEquals (Status.UP, aIndicator.checkHealth (Duration.ofSeconds (10)).getStatus ());

    // A finished check is not reused - the next request starts a new one
    final int nInvocations = aIndicator.m_aInvocations.get ();
    assertEquals (Status.UP, aIndicator.checkHealth (Duration.ofSeconds (10)).getStatus ());
    assertEquals (nInvocations + 1, aIndicator.m_aInvocations.get ());
  }
}
