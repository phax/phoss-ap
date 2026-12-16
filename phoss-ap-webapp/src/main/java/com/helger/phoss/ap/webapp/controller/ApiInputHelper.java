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
package com.helger.phoss.ap.webapp.controller;

import java.util.Locale;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;

import com.helger.annotation.Nonempty;
import com.helger.annotation.concurrent.Immutable;
import com.helger.base.log.LogEscapeHelper;
import com.helger.json.JsonValue;
import com.helger.peppol.reporting.api.PeppolReportingHelper;

/**
 * Validation helpers for values provided by API clients, shared by the REST controllers.
 *
 * @author Philip Helger
 * @since 0.15.1
 */
@Immutable
final class ApiInputHelper
{
  private ApiInputHelper ()
  {}

  /**
   * Check if the passed value may be used as a single line value, like an identifier. Single line
   * values must not contain control characters (CWE-117).
   *
   * @param sValue
   *        The value to check. May be <code>null</code>.
   * @return <code>true</code> if the value is <code>null</code> or contains no control character.
   * @see LogEscapeHelper#containsCharToEscape(String)
   */
  static boolean isValidSingleLine (@Nullable final String sValue)
  {
    return !LogEscapeHelper.containsCharToEscape (sValue);
  }

  /**
   * Get the error message for a single line value that contains control characters.
   *
   * @param sFieldName
   *        The name of the parameter or field. May neither be <code>null</code> nor empty.
   * @return The error message. Never <code>null</code>.
   */
  @NonNull
  static String getSingleLineErrorMessage (@NonNull @Nonempty final String sFieldName)
  {
    return "The '" + sFieldName + "' value must not contain control characters like line breaks";
  }

  /**
   * Validate that the passed single line value contains no control characters.
   *
   * @param sFieldName
   *        The name of the parameter or field, used in the error message. May neither be
   *        <code>null</code> nor empty.
   * @param sValue
   *        The value to check. May be <code>null</code>.
   * @return A 400 Bad Request response with a JSON error message if the value contains control
   *         characters, <code>null</code> otherwise.
   */
  @Nullable
  static ResponseEntity <String> validateSingleLine (@NonNull @Nonempty final String sFieldName,
                                                     @Nullable final String sValue)
  {
    if (isValidSingleLine (sValue))
      return null;
    return ResponseEntity.badRequest ().body (JsonValue.create (getSingleLineErrorMessage (sFieldName)).getAsJsonString ());
  }

  /**
   * Normalise and validate a country code provided by an API client. The value is upper-cased and
   * must then be a valid country code as used in Peppol Reporting (two characters out of A-Z and
   * 0-9, which includes e.g. <code>ZZ</code> and <code>1A</code>).
   *
   * @param sCountryCode
   *        The country code as provided. May be <code>null</code>.
   * @return The upper-cased country code, or <code>null</code> if the passed value is
   *         <code>null</code> or not a valid country code.
   * @see PeppolReportingHelper#isValidCountryCode(String)
   */
  @Nullable
  static String getNormalizedCountryCode (@Nullable final String sCountryCode)
  {
    if (sCountryCode == null)
      return null;
    final String sUpper = sCountryCode.toUpperCase (Locale.ROOT);
    return PeppolReportingHelper.isValidCountryCode (sUpper) ? sUpper : null;
  }

  /**
   * Get the error message for an invalid country code. The provided value itself is deliberately
   * not part of the message.
   *
   * @param sFieldName
   *        The name of the parameter or field. May neither be <code>null</code> nor empty.
   * @return The error message. Never <code>null</code>.
   */
  @NonNull
  static String getCountryCodeErrorMessage (@NonNull @Nonempty final String sFieldName)
  {
    return "The '" + sFieldName + "' value must be a two character country code like 'AT'";
  }
}
