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
package com.helger.phoss.ap.core.reporting;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.exception.InitializationException;
import com.helger.config.IConfig;
import com.helger.peppol.reporting.api.backend.IPeppolReportingBackend;
import com.helger.peppol.reporting.api.backend.PeppolReportingBackend;
import com.helger.peppol.reporting.api.backend.PeppolReportingBackendException;

/**
 * Holds the single Peppol Reporting backend of the application. It is created once at startup,
 * shared by all threads and closed at shutdown.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public final class APPeppolReportingBackendManager
{
  private static final Logger LOGGER = LoggerFactory.getLogger (APPeppolReportingBackendManager.class);

  private static volatile IPeppolReportingBackend s_aBackend;

  private APPeppolReportingBackendManager ()
  {}

  /**
   * Create the Peppol Reporting backend from the provided configuration. May only be called once
   * before {@link #shutdown()}.
   *
   * @param aConfig
   *        The configuration to use. May not be <code>null</code>.
   * @throws InitializationException
   *         if the backend was already initialised or if it could not be created.
   */
  public static synchronized void init (@NonNull final IConfig aConfig)
  {
    ValueEnforcer.notNull (aConfig, "Config");
    if (s_aBackend != null)
      throw new InitializationException ("The Peppol Reporting backend was already initialised");

    try
    {
      s_aBackend = PeppolReportingBackend.createBackend (aConfig);
      LOGGER.info ("Initialised Peppol Reporting backend '" + s_aBackend.getDisplayName () + "'");
    }
    catch (final PeppolReportingBackendException ex)
    {
      throw new InitializationException ("Failed to init Peppol Reporting backend", ex);
    }
  }

  /**
   * @return The Peppol Reporting backend or <code>null</code> if it was not initialised or was
   *         already shut down.
   */
  @Nullable
  public static IPeppolReportingBackend getBackend ()
  {
    return s_aBackend;
  }

  /**
   * Close the Peppol Reporting backend, if it was initialised. Does nothing otherwise.
   */
  public static synchronized void shutdown ()
  {
    final IPeppolReportingBackend aBackend = s_aBackend;
    if (aBackend != null)
    {
      s_aBackend = null;
      aBackend.close ();
      LOGGER.info ("Closed Peppol Reporting backend '" + aBackend.getDisplayName () + "'");
    }
  }
}
