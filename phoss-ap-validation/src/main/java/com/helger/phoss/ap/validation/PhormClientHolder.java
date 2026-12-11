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

import java.time.Duration;

import org.apache.hc.core5.util.Timeout;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonempty;
import com.helger.annotation.concurrent.GuardedBy;
import com.helger.annotation.concurrent.ThreadSafe;
import com.helger.annotation.style.VisibleForTesting;
import com.helger.base.concurrent.SimpleReadWriteLock;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.httpclient.HttpClientSettings;
import com.helger.httpclient.HttpClientSettingsConfig;
import com.helger.phorm.client.PhormClient;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.basic.APBasicConfig;
import com.helger.phoss.ap.basic.APBasicMetaManager;

/**
 * Holder of the process wide {@link PhormClient} used by {@link PhormDocumentVerifier}. A
 * {@link PhormClient} owns an HTTP connection pool, so creating one per document would establish a
 * new TLS connection for every single verification - which is what the hand written predecessor of
 * the verifier did.
 * <p>
 * Inbound and outbound verification use separate clients, because the inbound verification runs
 * before the AS4 receipt is returned and therefore has a shorter response timeout (since 0.15.0).
 * A client is created lazily on the first call and rebuilt whenever the configured phorm URL or
 * token or the configuration object itself changes, so that a configuration change cannot be
 * masked by a cached client. The HTTP client settings are taken from the configuration when the
 * client is created - see {@link #createHttpClientSettings(IConfigWithFallback, boolean)}.
 * {@link #shutdown()} closes the pools; it is reached from
 * {@link com.helger.phoss.ap.core.APCoreMetaManager#shutdown()} through
 * {@link PhormDocumentVerifier#close()}, because the verifier SPI itself has no lifecycle.
 *
 * @author Philip Helger
 * @since 0.13.1
 */
@ThreadSafe
final class PhormClientHolder
{
  /**
   * The state of one shared client. Inbound and outbound verification use separate clients,
   * because they have different response timeouts.
   */
  private static final class ClientSlot
  {
    private final boolean m_bInbound;
    @GuardedBy ("RW_LOCK")
    private PhormClient m_aClient;
    @GuardedBy ("RW_LOCK")
    private String m_sBaseURL;
    @GuardedBy ("RW_LOCK")
    private String m_sToken;
    @GuardedBy ("RW_LOCK")
    private IConfigWithFallback m_aConfig;

    ClientSlot (final boolean bInbound)
    {
      m_bInbound = bInbound;
    }

    @NonNull
    String getDisplayName ()
    {
      return m_bInbound ? "inbound" : "outbound";
    }
  }

  private static final Logger LOGGER = LoggerFactory.getLogger (PhormClientHolder.class);

  private static final SimpleReadWriteLock RW_LOCK = new SimpleReadWriteLock ();
  private static final ClientSlot INBOUND = new ClientSlot (true);
  private static final ClientSlot OUTBOUND = new ClientSlot (false);

  private PhormClientHolder ()
  {}

  /**
   * @param aSlot
   *        The client slot to check. May not be <code>null</code>.
   * @param sBaseURL
   *        The requested base URL. May not be <code>null</code>.
   * @param sToken
   *        The requested token. May not be <code>null</code>.
   * @param aConfig
   *        The configuration the HTTP client settings are taken from. May not be <code>null</code>.
   * @return <code>true</code> if a client is present and was built for exactly that configuration.
   */
  @GuardedBy ("RW_LOCK")
  private static boolean _isUsable (@NonNull final ClientSlot aSlot,
                                    @NonNull final String sBaseURL,
                                    @NonNull final String sToken,
                                    @NonNull final IConfigWithFallback aConfig)
  {
    return aSlot.m_aClient != null &&
           sBaseURL.equals (aSlot.m_sBaseURL) &&
           sToken.equals (aSlot.m_sToken) &&
           aConfig == aSlot.m_aConfig;
  }

  /**
   * Close and forget the client of the provided slot, if any. Must be called with the write lock
   * held.
   *
   * @param aSlot
   *        The client slot to close. May not be <code>null</code>.
   */
  @GuardedBy ("RW_LOCK")
  private static void _closeClient (@NonNull final ClientSlot aSlot)
  {
    if (aSlot.m_aClient != null)
    {
      try
      {
        aSlot.m_aClient.close ();
        LOGGER.info ("Closed the shared " + aSlot.getDisplayName () + " phorm client of '" + aSlot.m_sBaseURL + "'");
      }
      catch (final Exception ex)
      {
        LOGGER.error ("Failed to close the shared " +
                      aSlot.getDisplayName () +
                      " phorm client of '" +
                      aSlot.m_sBaseURL +
                      "'",
                      ex);
      }
      aSlot.m_aClient = null;
      aSlot.m_sBaseURL = null;
      aSlot.m_sToken = null;
      aSlot.m_aConfig = null;
    }
  }

  /**
   * Create the HTTP client settings for the calls to phorm. The connect and response timeouts have
   * phorm specific defaults, the general proxy configuration (<code>http.proxy.*</code>) is
   * applied, and finally all ph-httpclient configuration keys with the prefix
   * {@link APConfigurationProperties#VERIFICATION_PHORM_HTTP_CONFIG_PREFIX} are applied on top, e.g.
   * <code>verification.phorm.http.timeout.response</code>. For inbound documents the response
   * timeout is {@link APConfigurationProperties#VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE}
   * instead, because the inbound verification runs before the AS4 receipt is returned.
   *
   * @param aConfig
   *        The configuration to read from. May not be <code>null</code>.
   * @param bInbound
   *        <code>true</code> for the verification of inbound documents, <code>false</code> for
   *        outbound documents.
   * @return A new HTTP client settings object. Never <code>null</code>.
   */
  @NonNull
  @VisibleForTesting
  static HttpClientSettings createHttpClientSettings (@NonNull final IConfigWithFallback aConfig,
                                                      final boolean bInbound)
  {
    final HttpClientSettings aHCS = new HttpClientSettings ();
    aHCS.setConnectTimeout (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_CONNECT_DEFAULT));
    // Validating a large document may take phorm a long time before the first response byte
    aHCS.setResponseTimeout (Timeout.of (APConfigurationProperties.VERIFICATION_PHORM_HTTP_TIMEOUT_RESPONSE_DEFAULT));
    APBasicConfig.applyHttpProxySettings (aHCS);
    HttpClientSettingsConfig.assignConfigValues (aHCS,
                                                 aConfig,
                                                 APConfigurationProperties.VERIFICATION_PHORM_HTTP_CONFIG_PREFIX);
    if (bInbound)
    {
      // C2 waits for the AS4 receipt meanwhile
      final Duration aInboundTimeout = aConfig.getAsConfigDuration (APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE,
                                                                    sErr -> LOGGER.warn ("Failed to parse configuration key '" +
                                                                                         APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE +
                                                                                         "' as duration: " +
                                                                                         sErr));
      aHCS.setResponseTimeout (Timeout.of (aInboundTimeout != null ? aInboundTimeout
                                                                   : APConfigurationProperties.VERIFICATION_PHORM_INBOUND_HTTP_TIMEOUT_RESPONSE_DEFAULT));
    }
    return aHCS;
  }

  @NonNull
  private static PhormClient _createClient (@NonNull @Nonempty final String sBaseURL,
                                            @NonNull @Nonempty final String sToken,
                                            @NonNull final HttpClientSettings aHCS)
  {
    return PhormClient.builder ()
                      .baseURL (sBaseURL)
                      .token (sToken)
                      // Only relevant if the determined document details are ever read - use the
                      // same factory as the rest of the AP, so that they mean the same thing
                      .identifierFactory (APBasicMetaManager.getIdentifierFactory ())
                      .httpClientSettings (aHCS)
                      .build ();
  }

  /**
   * Get the shared client for the provided phorm configuration, creating it if necessary.
   *
   * @param sBaseURL
   *        The configured phorm base URL. May neither be <code>null</code> nor empty.
   * @param sToken
   *        The configured phorm API token. May neither be <code>null</code> nor empty.
   * @param bInbound
   *        <code>true</code> for the verification of inbound documents, <code>false</code> for
   *        outbound documents. Since 0.15.0.
   * @return The shared client. Never <code>null</code>. It must not be closed by the caller.
   */
  @NonNull
  static PhormClient getClient (@NonNull @Nonempty final String sBaseURL,
                                @NonNull @Nonempty final String sToken,
                                final boolean bInbound)
  {
    ValueEnforcer.notEmpty (sBaseURL, "BaseURL");
    ValueEnforcer.notEmpty (sToken, "Token");

    final ClientSlot aSlot = bInbound ? INBOUND : OUTBOUND;
    final IConfigWithFallback aConfig = APConfigProvider.getConfig ();

    // The common case - the configuration is unchanged and a client is present
    final PhormClient aExisting = RW_LOCK.readLockedGet ( () -> _isUsable (aSlot, sBaseURL, sToken, aConfig) ? aSlot.m_aClient
                                                                                                             : null);
    if (aExisting != null)
      return aExisting;

    return RW_LOCK.writeLockedGet ( () -> {
      // Another thread may have created a matching client in the meantime
      if (_isUsable (aSlot, sBaseURL, sToken, aConfig))
        return aSlot.m_aClient;

      // A changed URL, token or configuration invalidates the pooled connections as well
      _closeClient (aSlot);
      final HttpClientSettings aHCS = createHttpClientSettings (aConfig, bInbound);
      aSlot.m_aClient = _createClient (sBaseURL, sToken, aHCS);
      aSlot.m_sBaseURL = sBaseURL;
      aSlot.m_sToken = sToken;
      aSlot.m_aConfig = aConfig;
      LOGGER.info ("Created the shared " +
                   aSlot.getDisplayName () +
                   " phorm client for '" +
                   sBaseURL +
                   "' with connect timeout " +
                   aHCS.getConnectTimeout () +
                   " and response timeout " +
                   aHCS.getResponseTimeout ());
      return aSlot.m_aClient;
    });
  }

  /**
   * Close the shared HTTP connection pools. Afterwards new clients are created on the next
   * {@link #getClient(String, String, boolean)}, so this is safe to call more than once.
   */
  static void shutdown ()
  {
    RW_LOCK.writeLocked ( () -> {
      _closeClient (INBOUND);
      _closeClient (OUTBOUND);
    });
  }
}
