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
package com.helger.phoss.ap.validation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import java.time.Duration;
import java.util.Map;

import org.apache.hc.core5.util.Timeout;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

import com.helger.config.fallback.ConfigWithFallback;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.config.source.appl.ConfigurationSourceFunction;
import com.helger.httpclient.HttpClientSettings;
import com.helger.phorm.client.PhormClient;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.scope.mock.ScopeTestRule;

/**
 * Test class for class {@link PhormClientHolder}.
 *
 * @author Philip Helger
 */
public final class PhormClientHolderTest
{
  private static final String URL1 = "http://localhost:8080";
  private static final String URL2 = "http://localhost:9090";
  private static final String TOKEN1 = "token-1";
  private static final String TOKEN2 = "token-2";

  @Rule
  public final ScopeTestRule m_aScopeRule = new ScopeTestRule ();

  private static IConfigWithFallback _config (final Map <String, String> aValues)
  {
    return new ConfigWithFallback (new ConfigurationSourceFunction (aValues::get));
  }

  @After
  public void after ()
  {
    PhormClientHolder.shutdown ();
  }

  @Test
  public void testClientIsReused ()
  {
    final PhormClient aClient = PhormClientHolder.getClient (URL1, TOKEN1, false);
    assertEquals (URL1, aClient.getBaseURL ());
    // The connection pool is only worth something if the same client is handed out again
    assertSame (aClient, PhormClientHolder.getClient (URL1, TOKEN1, false));
  }

  @Test
  public void testChangedConfigurationRebuildsTheClient ()
  {
    final PhormClient aClient = PhormClientHolder.getClient (URL1, TOKEN1, false);

    // A changed URL must not be masked by the cached client
    final PhormClient aOtherURL = PhormClientHolder.getClient (URL2, TOKEN1, false);
    assertNotSame (aClient, aOtherURL);
    assertEquals (URL2, aOtherURL.getBaseURL ());

    // ... and neither must a changed token, even though it is not visible on the client
    assertNotSame (aOtherURL, PhormClientHolder.getClient (URL2, TOKEN2, false));
  }

  @Test
  public void testShutdownIsRepeatable ()
  {
    final PhormClient aClient = PhormClientHolder.getClient (URL1, TOKEN1, false);

    // The verifier is registered as an inbound and as an outbound SPI, so close() arrives twice
    PhormClientHolder.shutdown ();
    PhormClientHolder.shutdown ();

    // The next caller gets a working client again
    assertNotSame (aClient, PhormClientHolder.getClient (URL1, TOKEN1, false));
  }

  @Test
  public void testHttpClientSettingsDefaults ()
  {
    final HttpClientSettings aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of ()), false);
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_CONNECT_DEFAULT),
                  aHCS.getConnectTimeout ());
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE_DEFAULT),
                  aHCS.getResponseTimeout ());
  }

  @Test
  public void testHttpClientSettingsConfigured ()
  {
    // The ph-httpclient configuration keys with the phorm prefix
    final HttpClientSettings aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_CONNECT,
                                                                                                 "7s",
                                                                                                 APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE,
                                                                                                 "5m",
                                                                                                 "verification.phorm.http.timeout.connectionrequest",
                                                                                                 "3s",
                                                                                                 "verification.phorm.http.retry.count",
                                                                                                 "2")), false);
    assertEquals (Timeout.of (Duration.ofSeconds (7)), aHCS.getConnectTimeout ());
    assertEquals (Timeout.of (Duration.ofMinutes (5)), aHCS.getResponseTimeout ());
    assertEquals (Timeout.of (Duration.ofSeconds (3)), aHCS.getConnectionRequestTimeout ());
    assertEquals (2, aHCS.getRetryCount ());
  }

  @Test
  public void testHttpClientSettingsUnprefixedKeysAreIgnored ()
  {
    // The general "http.*" keys (except the proxy) do not apply to phorm
    final HttpClientSettings aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of ("http.timeout.response",
                                                                                                 "1s")), false);
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE_DEFAULT),
                  aHCS.getResponseTimeout ());
  }

  @Test
  public void testChangedConfigRebuildsTheClient ()
  {
    final PhormClient aClient = PhormClientHolder.getClient (URL1, TOKEN1, false);

    final IConfigWithFallback aOldConfig = APConfigProvider.setConfig (_config (Map.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE,
                                                                                        "5m")));
    try
    {
      // A changed configuration must not be masked by the cached client
      final PhormClient aOther = PhormClientHolder.getClient (URL1, TOKEN1, false);
      assertNotSame (aClient, aOther);
      assertSame (aOther, PhormClientHolder.getClient (URL1, TOKEN1, false));
    }
    finally
    {
      APConfigProvider.setConfig (aOldConfig);
    }
  }

  @Test
  public void testInboundHasOwnClient ()
  {
    final PhormClient aOutbound = PhormClientHolder.getClient (URL1, TOKEN1, false);
    final PhormClient aInbound = PhormClientHolder.getClient (URL1, TOKEN1, true);
    assertNotSame (aOutbound, aInbound);
    assertSame (aInbound, PhormClientHolder.getClient (URL1, TOKEN1, true));
    assertSame (aOutbound, PhormClientHolder.getClient (URL1, TOKEN1, false));
  }

  @Test
  public void testHttpClientSettingsInbound ()
  {
    // The inbound default is shorter, because C2 waits for the AS4 receipt meanwhile
    HttpClientSettings aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of ()), true);
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE_DEFAULT),
                  aHCS.getResponseTimeout ());
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_CONNECT_DEFAULT),
                  aHCS.getConnectTimeout ());

    // The general response timeout does not apply to inbound documents
    aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE,
                                                                        "5m",
                                                                        APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_CONNECT,
                                                                        "7s")),
                                                       true);
    assertEquals (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE_DEFAULT),
                  aHCS.getResponseTimeout ());
    // ... but all other keys do
    assertEquals (Timeout.of (Duration.ofSeconds (7)), aHCS.getConnectTimeout ());

    aHCS = PhormClientHolder.createHttpClientSettings (_config (Map.of (APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE,
                                                                        "20s")),
                                                       true);
    assertEquals (Timeout.of (Duration.ofSeconds (20)), aHCS.getResponseTimeout ());
  }
}
