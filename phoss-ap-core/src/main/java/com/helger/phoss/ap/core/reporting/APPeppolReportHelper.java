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

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.exception.InitializationException;
import com.helger.base.io.nonblocking.NonBlockingByteArrayInputStream;
import com.helger.base.numeric.mutable.MutableInt;
import com.helger.base.state.ESuccess;
import com.helger.base.timing.StopWatch;
import com.helger.base.wrapper.Wrapper;
import com.helger.peppol.reporting.api.CPeppolReporting;
import com.helger.peppol.reporting.api.PeppolReportingItem;
import com.helger.peppol.reporting.api.backend.IPeppolReportingBackend;
import com.helger.peppol.reporting.api.backend.IPeppolReportingItemReader;
import com.helger.peppol.reporting.api.backend.PeppolReportingBackendException;
import com.helger.peppol.reporting.eusr.EndUserStatisticsReport;
import com.helger.peppol.reporting.eusr.model.EUSRReportingItemAccumulator;
import com.helger.peppol.reporting.jaxb.eusr.EndUserStatisticsReport110Marshaller;
import com.helger.peppol.reporting.jaxb.eusr.v110.EndUserStatisticsReportType;
import com.helger.peppol.reporting.jaxb.tsr.TransactionStatisticsReport101Marshaller;
import com.helger.peppol.reporting.jaxb.tsr.v101.TransactionStatisticsReportType;
import com.helger.peppol.reporting.tsr.TransactionStatisticsReport;
import com.helger.peppol.reporting.tsr.model.TSRReportingItemAccumulator;
import com.helger.peppol.reportingsupport.EPeppolReportType;
import com.helger.peppol.reportingsupport.IPeppolReportSenderCallback;
import com.helger.peppol.reportingsupport.PeppolReportingSupport;
import com.helger.peppol.reportingsupport.sql.PeppolReportSQLHandler;
import com.helger.peppol.reportingsupport.sql.PeppolReportStorageSQL;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.peppol.servicedomain.EPeppolNetwork;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.IIdentifierFactory;
import com.helger.peppolid.peppol.spis.SPIDHelper;
import com.helger.phase4.logging.Phase4LoggerFactory;
import com.helger.phase4.peppol.Phase4PeppolSendingReport;
import com.helger.phoss.ap.api.IClaimManager;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.model.IOutboundTransaction;
import com.helger.phoss.ap.api.model.ClaimResult;
import com.helger.phoss.ap.api.model.OutboundSubmitResult;
import com.helger.phoss.ap.api.otel.CPhossAPOtel;
import com.helger.telemetry.Telemetry;
import com.helger.telemetry.ETelemetrySpanKind;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.outbound.OutboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Helper class for Peppol Reporting report generation
 *
 * @author Philip Helger
 */
public final class APPeppolReportHelper
{
  /**
   * The claim type used to claim the creation and sending of the Peppol Reports of a period. The
   * claim key is the period in the format <code>yyyy-MM</code>.
   *
   * @since 0.15.0
   */
  public static final String CLAIM_TYPE_PEPPOL_REPORTING = "peppol-reporting";

  private static final Logger LOGGER = Phase4LoggerFactory.getLogger (APPeppolReportHelper.class);

  /**
   * Validate and normalize the given year and month values for use in the Peppol Reporting API. The
   * year must be at least 2024, the month must be between 1 and 12, and the resulting date must not
   * be in the future.
   *
   * @param nYear
   *        The year value (clamped to a minimum of 2024).
   * @param nMonth
   *        The month value (clamped to 1..12).
   * @return A valid {@link YearMonth} instance. Never <code>null</code>.
   * @throws IllegalArgumentException
   *         if the resulting year/month is in the future.
   */
  @NonNull
  public static YearMonth getValidYearMonthInAPI (final int nYear, final int nMonth)
  {
    final int nRealYear = Math.max (nYear, 2024);
    final int nRealMonth = Math.min (Math.max (nMonth, 1), 12);

    final LocalDate aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ().toLocalDate ();
    if (nRealYear > aNow.getYear ())
      throw new IllegalArgumentException ("The year value " + nRealYear + " is in the future");
    if (nRealYear == aNow.getYear () && nRealMonth > aNow.getMonthValue ())
      throw new IllegalArgumentException ("The month value " + nRealMonth + " is in the future");

    return YearMonth.of (nRealYear, nRealMonth);
  }

  /**
   * Run the Flyway migrations of the Peppol Report storage (configuration properties
   * <code>peppol.report.*</code>). The migrations also run before each report run, but running them
   * at startup makes sure the tables exist after deployment and that schema problems surface then
   * and not only at the first report run.
   *
   * @throws InitializationException
   *         if the Peppol Report storage could not be initialised.
   * @since 0.15.2
   */
  public static void initPeppolReportStorage ()
  {
    try (final PeppolReportSQLHandler aHdl = new PeppolReportSQLHandler (APConfigProvider.getConfig ()))
    {
      LOGGER.info ("Initialised Peppol Report storage with table name prefix '" + aHdl.getTableNamePrefix () + "'");
    }
    catch (final RuntimeException ex)
    {
      throw new InitializationException ("Failed to init Peppol Report storage", ex);
    }
  }

  /**
   * @return The reader of the Peppol Reporting backend or <code>null</code> if no backend is
   *         initialised or if the backend cannot read the stored reporting items.
   */
  @Nullable
  private static IPeppolReportingItemReader _getReportingItemReader ()
  {
    final IPeppolReportingBackend aBackend = APPeppolReportingBackendManager.getBackend ();
    if (aBackend == null)
    {
      LOGGER.error ("No Peppol Reporting backend is available - it was not initialised");
      return null;
    }
    if (aBackend instanceof final IPeppolReportingItemReader aReader)
      return aReader;

    LOGGER.error ("The Peppol Reporting backend '" +
                  aBackend.getDisplayName () +
                  "' cannot read reporting items, so no reports can be created");
    return null;
  }

  @NonNull
  private static TransactionStatisticsReportType _buildTSR (@NonNull final YearMonth aYearMonth,
                                                            @NonNull final TSRReportingItemAccumulator aAccumulator)
  {
    return TransactionStatisticsReport.builder ()
                                      .monthOf (aYearMonth)
                                      .reportingServiceProviderID (APCoreConfig.getPeppolOwnerSeatID ())
                                      .reportingItemAccumulator (aAccumulator)
                                      .build ();
  }

  @NonNull
  private static EndUserStatisticsReportType _buildEUSR (@NonNull final YearMonth aYearMonth,
                                                         @NonNull final EUSRReportingItemAccumulator aAccumulator)
  {
    return EndUserStatisticsReport.builder ()
                                  .monthOf (aYearMonth)
                                  .reportingServiceProviderID (APCoreConfig.getPeppolOwnerSeatID ())
                                  .reportingItemAccumulator (aAccumulator)
                                  .build ();
  }

  /**
   * Create a Peppol Transaction Statistics Report (TSR) for the given reporting period.
   *
   * @param aYearMonth
   *        The reporting period. May not be <code>null</code>.
   * @param aItemCountSink
   *        Callback invoked with the number of reporting items read from the backend before the
   *        report is built. Only invoked when the backend read succeeded. Never <code>null</code>.
   * @return The created TSR or <code>null</code> if the reporting items could not be retrieved.
   * @throws PeppolReportingBackendException
   *         if an error occurs accessing the reporting backend.
   */
  @Nullable
  public static TransactionStatisticsReportType createTSR (@NonNull final YearMonth aYearMonth,
                                                           @NonNull final IntConsumer aItemCountSink) throws PeppolReportingBackendException
  {
    LOGGER.info ("Trying to create Peppol Reporting TSR for " + aYearMonth);

    // Feed all items from data storage one by one into the accumulator, without keeping them all
    // in memory
    final TSRReportingItemAccumulator aAccumulator = new TSRReportingItemAccumulator ();
    final MutableInt aItemCount = new MutableInt (0);
    final IPeppolReportingItemReader aReader = _getReportingItemReader ();
    if (aReader != null)
    {
      aReader.forEachReportingItem (aYearMonth, aItem -> {
        aAccumulator.accept (aItem);
        aItemCount.inc ();
      });
      aItemCountSink.accept (aItemCount.intValue ());
      // Create report with the accumulated transactions
      return _buildTSR (aYearMonth, aAccumulator);
    }
    return null;
  }

  /**
   * Create a Peppol End User Statistics Report (EUSR) for the given reporting period.
   *
   * @param aYearMonth
   *        The reporting period. May not be <code>null</code>.
   * @param aItemCountSink
   *        Callback invoked with the number of reporting items read from the backend before the
   *        report is built. Only invoked when the backend read succeeded. Never <code>null</code>.
   * @return The created EUSR or <code>null</code> if the reporting items could not be retrieved.
   * @throws PeppolReportingBackendException
   *         if an error occurs accessing the reporting backend.
   */
  @Nullable
  public static EndUserStatisticsReportType createEUSR (@NonNull final YearMonth aYearMonth,
                                                        @NonNull final IntConsumer aItemCountSink) throws PeppolReportingBackendException
  {
    LOGGER.info ("Trying to create Peppol Reporting EUSR for " + aYearMonth);

    // Feed all items from data storage one by one into the accumulator, without keeping them all
    // in memory
    final EUSRReportingItemAccumulator aAccumulator = new EUSRReportingItemAccumulator ();
    final MutableInt aItemCount = new MutableInt (0);
    final IPeppolReportingItemReader aReader = _getReportingItemReader ();
    if (aReader != null)
    {
      aReader.forEachReportingItem (aYearMonth, aItem -> {
        aAccumulator.accept (aItem);
        aItemCount.inc ();
      });
      aItemCountSink.accept (aItemCount.intValue ());
      // Create report with the accumulated transactions
      return _buildEUSR (aYearMonth, aAccumulator);
    }
    return null;
  }

  /**
   * Create a Peppol Transaction Statistics Report (TSR) for the given reporting period and return
   * its XML serialization. Exceptions and backend read failures are handled internally: registered
   * notification handlers are invoked and <code>null</code> is returned. The operation is wrapped
   * in a {@link CPhossAPOtel#SPAN_REPORTING_TSR} trace span.
   *
   * @param aYearMonth
   *        The reporting period. May not be <code>null</code>.
   * @return The marshalled TSR XML string, or <code>null</code> if the report could not be created.
   */
  @Nullable
  public static String createTSRAsString (@NonNull final YearMonth aYearMonth)
  {
    ValueEnforcer.notNull (aYearMonth, "YearMonth");

    return Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_TSR, ETelemetrySpanKind.PRODUCER, aSpan -> {
      aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "TSR")
           .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH, aYearMonth.toString ());
      try
      {
        final TransactionStatisticsReportType aReport = createTSR (aYearMonth,
                                                                   nCount -> aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_ITEM_COUNT,
                                                                                                 nCount));
        if (aReport == null)
        {
          LOGGER.error ("Failed to read Peppol Reporting backend data for TSR for " + aYearMonth);
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onPeppolReportingTSRFailure (aYearMonth);
          return null;
        }
        return new TransactionStatisticsReport101Marshaller ().getAsString (aReport);
      }
      catch (final PeppolReportingBackendException ex)
      {
        LOGGER.error ("Failed to read Peppol Reporting Items for TSR for " + aYearMonth, ex);
        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        {
          aHandler.onUnexpectedException ("APPeppolReportHelper.createTSRAsString",
                                          "Failed to read Peppol Reporting backend data for TSR for " + aYearMonth,
                                          ex);
          aHandler.onPeppolReportingTSRFailure (aYearMonth);
        }
        return null;
      }
    });
  }

  /**
   * Create a Peppol End User Statistics Report (EUSR) for the given reporting period and return its
   * XML serialization. Exceptions and backend read failures are handled internally: registered
   * notification handlers are invoked and <code>null</code> is returned. The operation is wrapped
   * in a {@link CPhossAPOtel#SPAN_REPORTING_EUSR} trace span.
   *
   * @param aYearMonth
   *        The reporting period. May not be <code>null</code>.
   * @return The marshalled EUSR XML string, or <code>null</code> if the report could not be
   *         created.
   */
  @Nullable
  public static String createEUSRAsString (@NonNull final YearMonth aYearMonth)
  {
    ValueEnforcer.notNull (aYearMonth, "YearMonth");

    return Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_EUSR, ETelemetrySpanKind.PRODUCER, aSpan -> {
      aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "EUSR")
           .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH, aYearMonth.toString ());
      try
      {
        final EndUserStatisticsReportType aReport = createEUSR (aYearMonth,
                                                                nCount -> aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_ITEM_COUNT,
                                                                                              nCount));
        if (aReport == null)
        {
          LOGGER.error ("Failed to read Peppol Reporting backend data for EUSR for " + aYearMonth);
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onPeppolReportingEUSRFailure (aYearMonth);
          return null;
        }
        return new EndUserStatisticsReport110Marshaller ().getAsString (aReport);
      }
      catch (final PeppolReportingBackendException ex)
      {
        LOGGER.error ("Failed to read Peppol Reporting Items for EUSR for " + aYearMonth, ex);
        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        {
          aHandler.onUnexpectedException ("APPeppolReportHelper.createEUSRAsString",
                                          "Failed to read Peppol Reporting backend data for EUSR for " + aYearMonth,
                                          ex);
          aHandler.onPeppolReportingEUSRFailure (aYearMonth);
        }
        return null;
      }
    });
  }

  /**
   * Read all reporting items of a period and pass each of them to the provided consumer. Failures
   * are logged and reported as unexpected exception to the notification handlers.
   *
   * @param aYearMonth
   *        The reporting period. May not be <code>null</code>.
   * @param aItemConsumer
   *        The consumer of each reporting item. May not be <code>null</code>.
   * @return {@link ESuccess#FAILURE} if no backend is available or reading failed.
   */
  @NonNull
  private static ESuccess _readAllReportingItems (@NonNull final YearMonth aYearMonth,
                                                  @NonNull final Consumer <? super PeppolReportingItem> aItemConsumer)
  {
    final IPeppolReportingItemReader aReader = _getReportingItemReader ();
    if (aReader == null)
      return ESuccess.FAILURE;

    try
    {
      aReader.forEachReportingItem (aYearMonth, aItemConsumer);
      return ESuccess.SUCCESS;
    }
    catch (final PeppolReportingBackendException ex)
    {
      LOGGER.error ("Failed to read Peppol Reporting Items for " + aYearMonth, ex);
      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
        aHandler.onUnexpectedException ("APPeppolReportHelper.createAndSendPeppolReports",
                                        "Failed to read Peppol Reporting backend data for " + aYearMonth,
                                        ex);
      return ESuccess.FAILURE;
    }
  }

  /**
   * Create, validate, store, send and store sending reports for Peppol TSR and EUSR for one period.
   * The reporting items are read only once for both reports.
   * <p>
   * Note: this method does not use the job claim, so it does not prevent that another instance
   * sends the same reports at the same time. Use {@link #runPeppolReporting(YearMonth, boolean)}
   * for that.
   * </p>
   *
   * @param aYearMonth
   *        The reporting period to use. May not be <code>null</code>.
   * @return {@link ESuccess}
   */
  @NonNull
  public static ESuccess createAndSendPeppolReports (@NonNull final YearMonth aYearMonth)
  {
    ValueEnforcer.notNull (aYearMonth, "YearMonth");

    final StopWatch aSW = StopWatch.createdStarted ();
    LOGGER.info ("Trying to create and send Peppol Reports for " + aYearMonth);

    // Feed all items from data storage one by one into the accumulators of both reports, so that
    // they are read only once and without keeping them all in memory
    final TSRReportingItemAccumulator aTSRAccumulator = new TSRReportingItemAccumulator ();
    final EUSRReportingItemAccumulator aEUSRAccumulator = new EUSRReportingItemAccumulator ();
    final MutableInt aItemCount = new MutableInt (0);
    if (_readAllReportingItems (aYearMonth, aItem -> {
      aTSRAccumulator.accept (aItem);
      aEUSRAccumulator.accept (aItem);
      aItemCount.inc ();
    }).isFailure ())
    {
      LOGGER.error ("Failed to read the Peppol Reporting Items for " + aYearMonth + " - no reports are created");
      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
      {
        aHandler.onPeppolReportingTSRFailure (aYearMonth);
        aHandler.onPeppolReportingEUSRFailure (aYearMonth);
      }
      return ESuccess.FAILURE;
    }
    LOGGER.info ("Read " + aItemCount.intValue () + " Peppol Reporting Items for " + aYearMonth);

    // How to do AS4 sending
    final IPeppolReportSenderCallback aPeppolSender = (aDocTypeID, aProcessID, sMessagePayload) -> {
      final IIdentifierFactory aIF = APBasicMetaManager.getIdentifierFactory ();
      final EPeppolNetwork ePeppolStage = APCoreConfig.getPeppolStage ();

      // Sender: your company participant ID
      final IParticipantIdentifier aSenderID = aIF.createParticipantIdentifierWithDefaultScheme (SPIDHelper.SPIS_PARTICIPANT_ID_SCHEME +
                                                                                                 ":" +
                                                                                                 APCoreConfig.getPeppolOwnerSPID ());

      // Receiver: production OpenPeppol; test Helger
      // OpenPeppol doesn't offer this participant ID on test :-/
      final IParticipantIdentifier aReceiverID = aIF.createParticipantIdentifierWithDefaultScheme (ePeppolStage.isProduction () ? CPeppolReporting.OPENPEPPOL_PARTICIPANT_ID
                                                                                                                                : "9915:helger");

      final String sC1CountryCode = APCoreConfig.getPeppolOwnerCountryCode ();
      // Validity of country code was checked on startup

      // Store in DB
      final String sMlsTo = null;
      final String sSbdhStandard = null;
      final String sSbdhTypeVersion = null;
      final String sSbdhType = null;
      final String sPayloadMimeType = null;
      // Custom fields do not apply to system-generated Peppol Reporting documents
      final String sCustom1 = null;
      final String sCustom2 = null;
      final String sCustom3 = null;
      // The configured MLS type and a random AS4 message ID apply
      final EPeppolMLSType eMlsType = null;
      final String sRequestedAS4MessageID = null;
      final OutboundSubmitResult aSubmitResult = OutboundOrchestrator.submitRawDocument ("[PeppolReporting] ",
                                                                                         aSenderID,
                                                                                         aReceiverID,
                                                                                         aDocTypeID,
                                                                                         aProcessID,
                                                                                         PeppolSBDHData.createRandomSBDHInstanceIdentifier (),
                                                                                         sC1CountryCode,
                                                                                         new NonBlockingByteArrayInputStream (sMessagePayload.getBytes (StandardCharsets.UTF_8)),
                                                                                         sMlsTo,
                                                                                         sSbdhStandard,
                                                                                         sSbdhTypeVersion,
                                                                                         sSbdhType,
                                                                                         sPayloadMimeType,
                                                                                         sCustom1,
                                                                                         sCustom2,
                                                                                         sCustom3,
                                                                                         eMlsType,
                                                                                         sRequestedAS4MessageID);
      if (aSubmitResult.isFailure ())
        throw new IllegalStateException ("Failed to submit Peppol Reporting document for transmission: " +
                                         (aSubmitResult.isVerificationRejected () ? aSubmitResult.getVerificationOutcome ()
                                                                                                 .getMessage ()
                                                                                  : aSubmitResult.getErrorMessage ()));
      final IOutboundTransaction aTx = aSubmitResult.getTransaction ();

      // Perform actual sending
      final Phase4PeppolSendingReport aSendingReport = OutboundOrchestrator.processPendingOutbound ("[PeppolReporting] ",
                                                                                                    aTx);
      return aSendingReport.getAsJsonString ();
    };

    boolean bTSRSuccess = false;
    boolean bEUSRSuccess = false;
    try (final PeppolReportSQLHandler aHdl = new PeppolReportSQLHandler (APConfigProvider.getConfig ()))
    {
      final PeppolReportStorageSQL aReportingStorage = new PeppolReportStorageSQL (aHdl, aHdl.getTableNamePrefix ());
      final PeppolReportingSupport aPRS = new PeppolReportingSupport (aReportingStorage);

      // Handle TSR
      bTSRSuccess = Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_TSR, ETelemetrySpanKind.PRODUCER, aSpan -> {
        aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "TSR")
             .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH, aYearMonth.toString ());
        try
        {
          aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_ITEM_COUNT, aItemCount.intValue ());
          LOGGER.info ("Trying to create Peppol Reporting TSR for " + aYearMonth);
          final TransactionStatisticsReportType aTSR = _buildTSR (aYearMonth, aTSRAccumulator);
          final Wrapper <String> aTSRString = new Wrapper <> ();
          if (Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_TSR_VALIDATE_STORE,
                                  ETelemetrySpanKind.INTERNAL,
                                  aChildSpan -> {
                                    aChildSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "TSR")
                                              .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH,
                                                             aYearMonth.toString ());
                                    return aPRS.validateAndStorePeppolTSR10 (aTSR, aTSRString::set);
                                  }).isFailure ())
          {
            LOGGER.error ("Failed to validate and store TSR for " + aYearMonth);
            return Boolean.FALSE;
          }
          if (aPRS.sendPeppolReport (aYearMonth, EPeppolReportType.TSR_V10, aTSRString.get (), aPeppolSender)
                  .isFailure ())
          {
            LOGGER.error ("Failed to send TSR for " + aYearMonth + " to OpenPeppol");
            return Boolean.FALSE;
          }
          LOGGER.info ("Successfully sent TSR for " + aYearMonth + " to OpenPeppol");
          return Boolean.TRUE;
        }
        catch (final Exception ex)
        {
          LOGGER.error ("Failed to create TSR for " + aYearMonth, ex);
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onUnexpectedException ("APPeppolReportHelper.createAndSendPeppolReports",
                                            "Failed to create TSR for " + aYearMonth,
                                            ex);
          return Boolean.FALSE;
        }
      }).booleanValue ();

      if (bTSRSuccess)
      {
        for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
          aHandler.onPeppolReportingTSRSuccess (aYearMonth);
      }
      else
      {
        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
          aHandler.onPeppolReportingTSRFailure (aYearMonth);
      }

      // Handle EUSR
      bEUSRSuccess = Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_EUSR, ETelemetrySpanKind.PRODUCER, aSpan -> {
        aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "EUSR")
             .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH, aYearMonth.toString ());
        try
        {
          aSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_ITEM_COUNT, aItemCount.intValue ());
          LOGGER.info ("Trying to create Peppol Reporting EUSR for " + aYearMonth);
          final EndUserStatisticsReportType aEUSR = _buildEUSR (aYearMonth, aEUSRAccumulator);
          final Wrapper <String> aEUSRString = new Wrapper <> ();
          if (Telemetry.withSpan (CPhossAPOtel.SPAN_REPORTING_EUSR_VALIDATE_STORE,
                                  ETelemetrySpanKind.INTERNAL,
                                  aChildSpan -> {
                                    aChildSpan.setAttribute (CPhossAPOtel.ATTR_REPORT_TYPE, "EUSR")
                                              .setAttribute (CPhossAPOtel.ATTR_REPORT_YEAR_MONTH,
                                                             aYearMonth.toString ());
                                    return aPRS.validateAndStorePeppolEUSR11 (aEUSR, aEUSRString::set);
                                  }).isFailure ())
          {
            LOGGER.error ("Failed to validate and store EUSR for " + aYearMonth);
            return Boolean.FALSE;
          }
          if (aPRS.sendPeppolReport (aYearMonth, EPeppolReportType.EUSR_V11, aEUSRString.get (), aPeppolSender)
                  .isFailure ())
          {
            LOGGER.error ("Failed to send EUSR for " + aYearMonth + " to OpenPeppol");
            return Boolean.FALSE;
          }
          LOGGER.info ("Successfully sent EUSR for " + aYearMonth + " to OpenPeppol");
          return Boolean.TRUE;
        }
        catch (final Exception ex)
        {
          LOGGER.error ("Failed to create EUSR for " + aYearMonth, ex);
          for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
            aHandler.onUnexpectedException ("APPeppolReportHelper.createAndSendPeppolReports",
                                            "Failed to create EUSR for " + aYearMonth,
                                            ex);
          return Boolean.FALSE;
        }
      }).booleanValue ();

      if (bEUSRSuccess)
      {
        for (final var aHandler : APCoreMetaManager.getAllLifecycleHandlers ())
          aHandler.onPeppolReportingEUSRSuccess (aYearMonth);
      }
      else
      {
        for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
          aHandler.onPeppolReportingEUSRFailure (aYearMonth);
      }
    }

    aSW.stop ();
    LOGGER.info ("Finished processing Peppol Reports after " + aSW.getDuration ());

    return ESuccess.valueOf (bTSRSuccess && bEUSRSuccess);
  }

  /**
   * Create, validate, store and send the Peppol TSR and EUSR for one period, but only if this run
   * wins the job claim of the period. This makes sure that only one instance of a multi-instance
   * setup sends the reports. The scheduled run and the explicit API call both use this method.
   *
   * @param aYearMonth
   *        The reporting period to use. May not be <code>null</code>.
   * @param bForce
   *        <code>true</code> to create and send the reports again, even if they were already sent
   *        successfully for the period. A run that is currently in progress is never overridden.
   * @return The result of the run. Never <code>null</code>.
   * @since 0.15.0
   */
  @NonNull
  public static EPeppolReportingRunResult runPeppolReporting (@NonNull final YearMonth aYearMonth, final boolean bForce)
  {
    ValueEnforcer.notNull (aYearMonth, "YearMonth");

    final IClaimManager aClaimMgr = APJdbcMetaManager.getClaimMgr ();
    final String sClaimKey = aYearMonth.toString ();
    final ClaimResult aClaim = aClaimMgr.tryClaim (CLAIM_TYPE_PEPPOL_REPORTING,
                                                   sClaimKey,
                                                   APCoreConfig.getPeppolReportingClaimLease (),
                                                   bForce);
    if (aClaim.isAlreadyDone ())
    {
      LOGGER.info ("The Peppol Reports for " + aYearMonth + " were already sent - not sending them again");
      return EPeppolReportingRunResult.ALREADY_DONE;
    }
    if (aClaim.isInProgress ())
    {
      LOGGER.info ("The Peppol Reports for " + aYearMonth + " are currently sent by another run - not sending them");
      return EPeppolReportingRunResult.IN_PROGRESS;
    }
    if (aClaim.isFailure ())
    {
      LOGGER.error ("Failed to claim the creation and sending of the Peppol Reports for " +
                    aYearMonth +
                    " - no reports are sent");
      for (final var aHandler : APCoreMetaManager.getAllNotificationHandlers ())
      {
        aHandler.onPeppolReportingTSRFailure (aYearMonth);
        aHandler.onPeppolReportingEUSRFailure (aYearMonth);
      }
      return EPeppolReportingRunResult.FAILURE;
    }

    LOGGER.info ("Claimed the creation and sending of the Peppol Reports for " + aYearMonth);
    ESuccess eSuccess = ESuccess.FAILURE;
    try
    {
      eSuccess = createAndSendPeppolReports (aYearMonth);
    }
    finally
    {
      // A failed run can be claimed again, e.g. via the API
      if (eSuccess.isSuccess ())
        aClaimMgr.markDone (CLAIM_TYPE_PEPPOL_REPORTING, sClaimKey, aClaim.getClaimToken ());
      else
        aClaimMgr.markFailed (CLAIM_TYPE_PEPPOL_REPORTING, sClaimKey, aClaim.getClaimToken ());
    }
    return eSuccess.isSuccess () ? EPeppolReportingRunResult.SUCCESS : EPeppolReportingRunResult.FAILURE;
  }
}
