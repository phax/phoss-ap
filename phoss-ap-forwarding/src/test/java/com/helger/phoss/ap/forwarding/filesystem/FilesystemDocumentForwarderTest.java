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
package com.helger.phoss.ap.forwarding.filesystem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.helger.io.file.FileOperationManager;
import com.helger.io.file.SimpleFileIO;
import com.helger.phoss.ap.api.model.ForwardableDocument;
import com.helger.phoss.ap.forwarding.MockInboundTransaction;
import com.helger.phoss.ap.forwarding.MockOutboundMlsTransaction;

/**
 * Test class for class {@link FilesystemDocumentForwarder}, focusing on the metadata JSON sidecar.
 *
 * @author Philip Helger
 */
public final class FilesystemDocumentForwarderTest
{
  private static final File TEST_DIR = new File ("target/test-filesystem-forwarder");

  @Before
  public void before ()
  {
    FileOperationManager.INSTANCE.deleteDirRecursiveIfExisting (TEST_DIR);
    FileOperationManager.INSTANCE.createDirRecursive (TEST_DIR);
  }

  @After
  public void after ()
  {
    FileOperationManager.INSTANCE.deleteDirRecursiveIfExisting (TEST_DIR);
  }

  @Test
  public void testSidecarIsWrittenViaTmpFile ()
  {
    final ForwardableDocument aDoc = ForwardableDocument.fromInbound (new MockInboundTransaction (null, null), null);
    assertNotNull (aDoc.metadataJson ());

    final File aJsonFile = new File (TEST_DIR, "base.json");
    FilesystemDocumentForwarder.writeMetadataJson (aJsonFile, aDoc);

    assertTrue (aJsonFile.isFile ());
    assertEquals (aDoc.metadataJson ().get (), SimpleFileIO.getFileAsString (aJsonFile, StandardCharsets.UTF_8));
    // The temporary file is gone after the rename
    assertFalse (new File (TEST_DIR, "base.json.tmp").exists ());
  }

  @Test
  public void testStaleTmpFileIsReplaced ()
  {
    // Left over e.g. by a crash during an earlier attempt
    final File aTmpFile = new File (TEST_DIR, "base.json.tmp");
    SimpleFileIO.writeFile (aTmpFile, "{\"partial", StandardCharsets.UTF_8);

    final ForwardableDocument aDoc = ForwardableDocument.fromInbound (new MockInboundTransaction (null, null), null);
    final File aJsonFile = new File (TEST_DIR, "base.json");
    FilesystemDocumentForwarder.writeMetadataJson (aJsonFile, aDoc);

    assertEquals (aDoc.metadataJson ().get (), SimpleFileIO.getFileAsString (aJsonFile, StandardCharsets.UTF_8));
    assertFalse (aTmpFile.exists ());
  }

  @Test
  public void testNoSidecarWithoutMetadata ()
  {
    // An MLS copy has no sidecar
    final ForwardableDocument aDoc = ForwardableDocument.fromOutboundMlsCopy (new MockOutboundMlsTransaction (), null);
    final File aJsonFile = new File (TEST_DIR, "base.json");
    FilesystemDocumentForwarder.writeMetadataJson (aJsonFile, aDoc);

    assertFalse (aJsonFile.exists ());
    assertFalse (new File (TEST_DIR, "base.json.tmp").exists ());
  }
}
