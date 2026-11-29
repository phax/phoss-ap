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

import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import org.junit.Test;

import com.helger.base.exception.InitializationException;
import com.helger.phoss.ap.api.config.APConfigProvider;

/**
 * Test class for {@link APPeppolReportingBackendManager}.
 *
 * @author Philip Helger
 */
public final class APPeppolReportingBackendManagerTest
{
  @Test
  public void testInitWithoutBackendOnClassPath ()
  {
    // The test class path contains no Peppol Reporting backend
    assertNull (APPeppolReportingBackendManager.getBackend ());
    try
    {
      APPeppolReportingBackendManager.init (APConfigProvider.getConfig ());
      fail ();
    }
    catch (final InitializationException ex)
    {
      // expected
    }
    assertNull (APPeppolReportingBackendManager.getBackend ());

    // Shutting down without a backend does nothing
    APPeppolReportingBackendManager.shutdown ();
    assertNull (APPeppolReportingBackendManager.getBackend ());
  }
}
