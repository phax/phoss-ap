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

import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Component;

import com.helger.peppol.reporting.api.backend.IPeppolReportingBackend;
import com.helger.phoss.ap.core.reporting.APPeppolReportingBackendManager;

/**
 * Health indicator for the Peppol Reporting backend (by default a separate schema in the AP
 * database). It is part of <code>/actuator/health</code> and of the readiness group
 * <code>/actuator/health/readiness</code> under the name <code>peppolReporting</code>.
 *
 * @author Philip Helger
 * @since 0.15.2
 */
@Component
public class PeppolReportingHealthIndicator extends AbstractTimeLimitedHealthIndicator
{
  public PeppolReportingHealthIndicator ()
  {
    super ("the Peppol Reporting backend");
  }

  @Override
  protected boolean isReachable (@NonNull final Duration aTimeout)
  {
    final IPeppolReportingBackend aBackend = APPeppolReportingBackendManager.getBackend ();
    // Not yet initialised or already shut down
    return aBackend != null && aBackend.isReady (aTimeout);
  }
}
