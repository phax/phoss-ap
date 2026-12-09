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

/**
 * The result of a claimed Peppol Reporting run - see
 * {@link APPeppolReportHelper#runPeppolReporting(java.time.YearMonth, boolean)}.
 *
 * @author Philip Helger
 * @since 0.15.0
 */
public enum EPeppolReportingRunResult
{
  /** The TSR and the EUSR were created and sent successfully. */
  SUCCESS,
  /**
   * The TSR or the EUSR could not be created or sent, or the claim could not be determined. Another
   * run may try again.
   */
  FAILURE,
  /** The reports of the period were already sent successfully. Nothing was done. */
  ALREADY_DONE,
  /** Another run currently creates and sends the reports of the period. Nothing was done. */
  IN_PROGRESS
}
