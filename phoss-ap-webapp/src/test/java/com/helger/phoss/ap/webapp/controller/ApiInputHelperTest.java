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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Test class for {@link ApiInputHelper}.
 *
 * @author Philip Helger
 */
final class ApiInputHelperTest
{
  @Test
  void testIsValidSingleLine ()
  {
    assertTrue (ApiInputHelper.isValidSingleLine (null));
    assertTrue (ApiInputHelper.isValidSingleLine (""));
    assertTrue (ApiInputHelper.isValidSingleLine ("550e8400-e29b-41d4-a716-446655440000"));
    assertFalse (ApiInputHelper.isValidSingleLine ("a\nb"));
    assertFalse (ApiInputHelper.isValidSingleLine ("a\rb"));
    assertFalse (ApiInputHelper.isValidSingleLine ("a\tb"));
  }

  @Test
  void testValidateSingleLine ()
  {
    assertNull (ApiInputHelper.validateSingleLine ("s3Key", "folder/document.xml"));

    final ResponseEntity <String> aResp = ApiInputHelper.validateSingleLine ("s3Key", "folder/\ndocument.xml");
    assertNotNull (aResp);
    assertEquals (HttpStatus.BAD_REQUEST, aResp.getStatusCode ());
    assertNotNull (aResp.getBody ());
    assertTrue (aResp.getBody ().contains ("'s3Key'"), aResp.getBody ());
  }

  @Test
  void testGetNormalizedCountryCode ()
  {
    assertEquals ("AT", ApiInputHelper.getNormalizedCountryCode ("AT"));
    assertEquals ("AT", ApiInputHelper.getNormalizedCountryCode ("at"));
    assertEquals ("ZZ", ApiInputHelper.getNormalizedCountryCode ("zz"));
    assertEquals ("1A", ApiInputHelper.getNormalizedCountryCode ("1a"));

    assertNull (ApiInputHelper.getNormalizedCountryCode (null));
    assertNull (ApiInputHelper.getNormalizedCountryCode (""));
    assertNull (ApiInputHelper.getNormalizedCountryCode ("A"));
    assertNull (ApiInputHelper.getNormalizedCountryCode ("AUT"));
    assertNull (ApiInputHelper.getNormalizedCountryCode ("A\n"));
    assertNull (ApiInputHelper.getNormalizedCountryCode ("A-"));
  }
}
