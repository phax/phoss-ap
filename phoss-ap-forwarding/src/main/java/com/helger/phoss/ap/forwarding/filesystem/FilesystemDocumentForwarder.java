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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.helger.annotation.Nonempty;
import com.helger.annotation.style.VisibleForTesting;
import com.helger.base.enforce.ValueEnforcer;
import com.helger.base.io.stream.StreamHelper;
import com.helger.base.state.ESuccess;
import com.helger.base.string.StringHelper;
import com.helger.base.tostring.ToStringGenerator;
import com.helger.config.fallback.IConfigWithFallback;
import com.helger.io.file.FileHelper;
import com.helger.io.file.FileOperationManager;
import com.helger.io.file.SimpleFileIO;
import com.helger.phoss.ap.api.codelist.EForwardingMode;
import com.helger.phoss.ap.api.codelist.EForwardingFilesystemLayout;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.api.mgr.IDocumentForwarder;
import com.helger.phoss.ap.api.mgr.IDocumentPayloadManager;
import com.helger.phoss.ap.api.model.ForwardingFilenamePattern;
import com.helger.phoss.ap.api.model.ForwardingResult;
import com.helger.phoss.ap.api.model.IForwardableDocument;
import com.helger.phoss.ap.api.otel.CPhossAPOtel;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.telemetry.ETelemetrySpanKind;
import com.helger.telemetry.Telemetry;

/**
 * Implementation of {@link IDocumentForwarder} that writes the received SBD to a local filesystem
 * directory. Supports two layouts: {@code flat} (all files in a single directory) and
 * {@code per-transaction} (one subdirectory per transaction). A metadata JSON file is written
 * alongside each SBD.
 *
 * @author Philip Helger
 * @since v0.2.0
 */
public class FilesystemDocumentForwarder implements IDocumentForwarder
{
  private static final Logger LOGGER = LoggerFactory.getLogger (FilesystemDocumentForwarder.class);
  private static final int MAX_UNIQUENESS_TRIES = 1_000;
  // Configuration key suffixes (relative to the configured base prefix)
  private static final String SUFFIX_FILESYSTEM_DIRECTORY = "filesystem.directory";
  private static final String SUFFIX_FILESYSTEM_LAYOUT = "filesystem.layout";
  private static final String SUFFIX_FILESYSTEM_FILENAME_PATTERN = "filesystem.filename-pattern";

  private File m_aBaseDirectory;
  private EForwardingFilesystemLayout m_eLayout;
  private ForwardingFilenamePattern m_aFilenamePattern;

  /** {@inheritDoc} */
  @NonNull
  public ESuccess initFromConfiguration (@NonNull final IConfigWithFallback aConfig, @NonNull final String sKeyPrefix)
  {
    ValueEnforcer.notNull (sKeyPrefix, "KeyPrefix");

    final String sDirectoryKey = sKeyPrefix + SUFFIX_FILESYSTEM_DIRECTORY;
    final String sDirectory = aConfig.getAsString (sDirectoryKey);
    if (StringHelper.isEmpty (sDirectory))
    {
      LOGGER.error ("The forwarding filesystem directory at '" + sDirectoryKey + "' is missing");
      return ESuccess.FAILURE;
    }

    m_aBaseDirectory = new File (sDirectory);
    FileOperationManager.INSTANCE.createDirRecursiveIfNotExisting (m_aBaseDirectory);
    if (!m_aBaseDirectory.isDirectory ())
    {
      LOGGER.error ("The forwarding filesystem directory '" + sDirectory + "' could not be created");
      return ESuccess.FAILURE;
    }

    final String sLayout = aConfig.getAsString (sKeyPrefix + SUFFIX_FILESYSTEM_LAYOUT,
                                                APConfigurationProperties.FORWARDING_FILESYSTEM_LAYOUT_DEFAULT);
    m_eLayout = EForwardingFilesystemLayout.getFromIDOrDefault (sLayout);

    m_aFilenamePattern = ForwardingFilenamePattern.createFilenameFromConfig (aConfig,
                                                                             sKeyPrefix +
                                                                                      SUFFIX_FILESYSTEM_FILENAME_PATTERN,
                                                                             APConfigurationProperties.FORWARDING_FILESYSTEM_FILENAME_PATTERN_DEFAULT);
    if (m_aFilenamePattern == null)
      return ESuccess.FAILURE;

    return ESuccess.SUCCESS;
  }

  /**
   * Make the resolved base name unique. If a file with that name already exists, append a numeric
   * suffix. The name is sanitized by {@link ForwardingFilenamePattern} already.
   */
  @NonNull
  private static String _getUniqueBaseName (@NonNull final File aTargetDir, @NonNull final String sBaseName)
  {
    // Check if the base name is already in use
    if (!new File (aTargetDir, sBaseName + ".xml").exists () && !new File (aTargetDir, sBaseName).exists ())
      return sBaseName;

    // Append numeric suffix until unique
    for (int nSuffix = 1;; nSuffix++)
    {
      final String sCandidate = sBaseName + "-" + nSuffix;
      if (!new File (aTargetDir, sCandidate + ".xml").exists () && !new File (aTargetDir, sCandidate).exists ())
        return sCandidate;

      if (nSuffix >= MAX_UNIQUENESS_TRIES)
      {
        // Avoid endless loop
        throw new IllegalStateException ("The filename '" +
                                         sBaseName +
                                         "' exists alreay with too many suffixes (" +
                                         nSuffix +
                                         ")");
      }
    }
  }

  /**
   * Write the metadata JSON sidecar. Like the SBD it is written atomically - first to a file with
   * the extension ".tmp" that is then renamed - so that a consumer never sees a partial sidecar. A
   * failure is logged but does not fail the forwarding.
   *
   * @param aJsonFile
   *        The final sidecar file. May not be <code>null</code>.
   * @param aDoc
   *        The document to write the sidecar for. May not be <code>null</code>.
   */
  @VisibleForTesting
  static void writeMetadataJson (@NonNull final File aJsonFile, @NonNull final IForwardableDocument aDoc)
  {
    if (aDoc.metadataJson () == null)
      return;

    final File aTmpFile = new File (aJsonFile.getParentFile (), aJsonFile.getName () + ".tmp");
    if (SimpleFileIO.writeFile (aTmpFile, aDoc.metadataJson ().get (), StandardCharsets.UTF_8).isFailure ())
    {
      FileOperationManager.INSTANCE.deleteFileIfExisting (aTmpFile);
      LOGGER.error ("Failed to write metadata JSON to temporary file '" + aTmpFile.getAbsolutePath () + "'");
      return;
    }

    if (FileOperationManager.INSTANCE.renameFile (aTmpFile, aJsonFile).isFailure ())
    {
      FileOperationManager.INSTANCE.deleteFile (aTmpFile);
      LOGGER.error ("Failed to rename temporary file to metadata JSON '" + aJsonFile.getAbsolutePath () + "'");
    }
  }

  @NonNull
  private ForwardingResult _forwardFlat (@NonNull final IDocumentPayloadManager aDocPayloadMgr,
                                         @NonNull final IForwardableDocument aDoc,
                                         @NonNull final String sBaseName) throws IOException
  {
    final File aTmpFile = new File (m_aBaseDirectory, sBaseName + ".xml.tmp");
    final File aFinalFile = new File (m_aBaseDirectory, sBaseName + ".xml");
    final File aJsonFile = new File (m_aBaseDirectory, sBaseName + ".json");

    // Atomic write: .tmp → .xml
    try (final InputStream aIS = aDocPayloadMgr.openDocumentStreamForRead (aDoc.documentPath ());
         final OutputStream aOS = FileHelper.getBufferedOutputStream (aTmpFile))
    {
      if (aOS == null)
        return ForwardingResult.failure ("filesystem_io_error",
                                         "Failed to open temporary file '" + aTmpFile.getAbsolutePath () + "'");

      if (StreamHelper.copyByteStream ().from (aIS).closeFrom (false).to (aOS).closeTo (false).build ().isFailure ())
        return ForwardingResult.failure ("filesystem_io_error",
                                         "Failed to copy data to temporary file '" + aTmpFile.getAbsolutePath () + "'");
    }

    if (FileOperationManager.INSTANCE.renameFile (aTmpFile, aFinalFile).isFailure ())
    {
      FileOperationManager.INSTANCE.deleteFile (aTmpFile);
      return ForwardingResult.failure ("filesystem_io_error",
                                       "Failed to rename temporary file to '" + aFinalFile.getAbsolutePath () + "'");
    }

    LOGGER.info ("Forwarded transaction '" + aDoc.id () + "' to filesystem: '" + aFinalFile.getAbsolutePath () + "'");

    writeMetadataJson (aJsonFile, aDoc);
    return ForwardingResult.success ();
  }

  @NonNull
  private ForwardingResult _forwardPerTransaction (@NonNull final IDocumentPayloadManager aDocPayloadMgr,
                                                   @NonNull final IForwardableDocument aDoc,
                                                   @NonNull final String sBaseName) throws IOException
  {
    final File aTxDir = new File (m_aBaseDirectory, sBaseName);
    FileOperationManager.INSTANCE.createDirRecursiveIfNotExisting (aTxDir);

    final File aTmpFile = new File (aTxDir, "sbd.xml.tmp");
    final File aFinalFile = new File (aTxDir, "sbd.xml");
    final File aJsonFile = new File (aTxDir, "metadata.json");

    // Atomic write: .tmp → .xml
    try (final InputStream aIS = aDocPayloadMgr.openDocumentStreamForRead (aDoc.documentPath ());
         final OutputStream aOS = FileHelper.getBufferedOutputStream (aTmpFile))
    {
      if (aOS == null)
        return ForwardingResult.failure ("filesystem_io_error",
                                         "Failed to open temporary file '" + aTmpFile.getAbsolutePath () + "'");

      if (StreamHelper.copyByteStream ().from (aIS).closeFrom (false).to (aOS).closeTo (false).build ().isFailure ())
        return ForwardingResult.failure ("filesystem_io_error",
                                         "Failed to copy data to temporary file '" + aTmpFile.getAbsolutePath () + "'");
    }

    if (FileOperationManager.INSTANCE.renameFile (aTmpFile, aFinalFile).isFailure ())
    {
      FileOperationManager.INSTANCE.deleteFile (aTmpFile);
      return ForwardingResult.failure ("filesystem_io_error",
                                       "Failed to rename temporary file to '" + aFinalFile.getAbsolutePath () + "'");
    }

    LOGGER.info ("Forwarded transaction '" + aDoc.id () + "' to filesystem: '" + aFinalFile.getAbsolutePath () + "'");

    writeMetadataJson (aJsonFile, aDoc);
    return ForwardingResult.success ();
  }

  @NonNull
  private ForwardingResult _doForwardDocument (@NonNull final IForwardableDocument aDocument)
  {
    final IDocumentPayloadManager aDocPayloadMgr = APBasicMetaManager.getDocPayloadMgr ();
    final String sBaseName = _getUniqueBaseName (m_aBaseDirectory, m_aFilenamePattern.getResolvedBaseName (aDocument));

    try
    {
      return switch (m_eLayout)
      {
        case FLAT -> _forwardFlat (aDocPayloadMgr, aDocument, sBaseName);
        case PER_TRANSACTION -> _forwardPerTransaction (aDocPayloadMgr, aDocument, sBaseName);
      };
    }
    catch (final IOException ex)
    {
      LOGGER.error ("Filesystem forwarding failed for transaction '" + aDocument.id () + "'", ex);
      return ForwardingResult.failure ("filesystem_io_error",
                                       ex.getMessage () + " (" + ex.getClass ().getName () + ")");
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Filesystem forwarding failed for transaction '" + aDocument.id () + "'", ex);
      return ForwardingResult.failure ("filesystem_error", ex.getMessage () + " (" + ex.getClass ().getName () + ")");
    }
  }

  /** {@inheritDoc} */

  @NonNull
  @Nonempty
  public String getID ()
  {
    return EForwardingMode.FILESYSTEM.getID ();
  }

  @NonNull
  public ForwardingResult forwardDocument (@NonNull final IForwardableDocument aDocument)
  {
    return Telemetry.withSpan (CPhossAPOtel.SPAN_FORWARDER_DISPATCH, ETelemetrySpanKind.CLIENT, aSpan -> {
      aSpan.setAttribute (CPhossAPOtel.ATTR_FORWARDER_TYPE, "filesystem")
           .setAttribute (CPhossAPOtel.ATTR_FORWARDER_ID, getID ())
           .setAttribute (CPhossAPOtel.ATTR_TRANSACTION_ID, aDocument.id ());
      return _doForwardDocument (aDocument);
    });
  }

  public boolean isWithDeliveryConfirmation ()
  {
    return false;
  }

  /** {@inheritDoc} */
  @Override
  public String toString ()
  {
    return new ToStringGenerator (this).append ("BaseDirectory", m_aBaseDirectory)
                                       .append ("Layout", m_eLayout)
                                       .append ("FilenamePattern", m_aFilenamePattern)
                                       .getToString ();
  }
}
