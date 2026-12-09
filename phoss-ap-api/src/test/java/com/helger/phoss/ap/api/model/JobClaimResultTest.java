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
package com.helger.phoss.ap.api.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Test class for class {@link JobClaimResult}.
 *
 * @author Philip Helger
 */
public final class JobClaimResultTest
{
  @Test
  public void testClaimed ()
  {
    final JobClaimResult aResult = JobClaimResult.claimed ("token");
    assertTrue (aResult.isSuccess ());
    assertFalse (aResult.isAlreadyDone ());
    assertFalse (aResult.isInProgress ());
    assertFalse (aResult.isError ());
    assertEquals ("token", aResult.getClaimToken ());
  }

  @Test
  public void testAlreadyDone ()
  {
    final JobClaimResult aResult = JobClaimResult.alreadyDone ();
    assertFalse (aResult.isSuccess ());
    assertTrue (aResult.isAlreadyDone ());
    assertFalse (aResult.isInProgress ());
    assertFalse (aResult.isError ());
    assertNull (aResult.getClaimToken ());
  }

  @Test
  public void testInProgress ()
  {
    final JobClaimResult aResult = JobClaimResult.inProgress ();
    assertFalse (aResult.isSuccess ());
    assertFalse (aResult.isAlreadyDone ());
    assertTrue (aResult.isInProgress ());
    assertFalse (aResult.isError ());
    assertNull (aResult.getClaimToken ());
  }

  @Test
  public void testError ()
  {
    final JobClaimResult aResult = JobClaimResult.error ();
    assertFalse (aResult.isSuccess ());
    assertFalse (aResult.isAlreadyDone ());
    assertFalse (aResult.isInProgress ());
    assertTrue (aResult.isError ());
    assertNull (aResult.getClaimToken ());
  }

  @Test (expected = IllegalArgumentException.class)
  public void testClaimedEmptyToken ()
  {
    JobClaimResult.claimed ("");
  }
}
