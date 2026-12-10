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
package com.helger.phoss.ap.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * JSON response DTO for reporting API operations, carrying a transaction ID, status, and a
 * human-readable message.
 *
 * @author Philip Helger
 */
@Schema (description = "Outcome of a reporting API operation — internal transaction ID, status keyword " +
                       "and a human-readable message.")
public class ReportResponse
{
  @Schema (description = "Internal transaction ID affected by the operation")
  private String transactionID;

  @Schema (description = "Status keyword describing the outcome", example = "updated")
  private String status;

  @Schema (description = "Human-readable message describing what happened", example = "C4 country code set to 'AT'")
  private String message;

  @Schema (description = "Internal ID of the outbound MLS transaction created by the operation; null if no MLS was created. " +
                         "Since 0.15.0.",
           nullable = true)
  private String mlsOutboundTransactionID;

  @Schema (description = "SBDH Instance Identifier of the outbound MLS transaction created by the operation, usable with " +
                         "GET /api/outbound/status/{sbdhInstanceID}; null if no MLS was created. Since 0.15.0.",
           example = "550e8400-e29b-41d4-a716-446655440000",
           nullable = true)
  private String mlsSbdhInstanceID;

  /**
   * Default constructor for JSON deserialization.
   */
  public ReportResponse ()
  {}

  /**
   * Constructor with all fields.
   *
   * @param sTransactionID
   *        The transaction ID.
   * @param sStatus
   *        The status string.
   * @param sMessage
   *        The human-readable message.
   */
  public ReportResponse (final String sTransactionID, final String sStatus, final String sMessage)
  {
    transactionID = sTransactionID;
    status = sStatus;
    message = sMessage;
  }

  /** @return the transaction ID */
  public String getTransactionID ()
  {
    return transactionID;
  }

  /**
   * @param sTransactionID
   *        The transaction ID to set.
   */
  public void setTransactionID (final String sTransactionID)
  {
    transactionID = sTransactionID;
  }

  /** @return the status string */
  public String getStatus ()
  {
    return status;
  }

  /**
   * @param sStatus
   *        The status to set.
   */
  public void setStatus (final String sStatus)
  {
    status = sStatus;
  }

  /** @return the human-readable message */
  public String getMessage ()
  {
    return message;
  }

  /**
   * @param sMessage
   *        The message to set.
   */
  public void setMessage (final String sMessage)
  {
    message = sMessage;
  }

  /**
   * @return the internal ID of the created outbound MLS transaction, or <code>null</code> if no MLS
   *         was created
   * @since 0.15.0
   */
  public String getMlsOutboundTransactionID ()
  {
    return mlsOutboundTransactionID;
  }

  /**
   * @param s
   *        The internal ID of the created outbound MLS transaction to set.
   * @since 0.15.0
   */
  public void setMlsOutboundTransactionID (final String s)
  {
    mlsOutboundTransactionID = s;
  }

  /**
   * @return the SBDH Instance Identifier of the created outbound MLS transaction, or
   *         <code>null</code> if no MLS was created
   * @since 0.15.0
   */
  public String getMlsSbdhInstanceID ()
  {
    return mlsSbdhInstanceID;
  }

  /**
   * @param s
   *        The SBDH Instance Identifier of the created outbound MLS transaction to set.
   * @since 0.15.0
   */
  public void setMlsSbdhInstanceID (final String s)
  {
    mlsSbdhInstanceID = s;
  }
}
