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
package com.helger.phoss.ap.db.dto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.OffsetDateTime;

import org.jspecify.annotations.NonNull;
import org.junit.Rule;
import org.junit.Test;

import com.helger.db.jdbc.executor.DBResultRow;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.codelist.EVerificationResult;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.db.testhelper.DBResultRowHelper;
import com.helger.scope.mock.ScopeTestRule;

/**
 * Test class for {@link InboundTransactionRow}.
 *
 * @author Philip Helger
 */
public final class InboundTransactionRowTest
{
  @Rule
  public final ScopeTestRule m_aRule = new ScopeTestRule ();

  @NonNull
  private static DBResultRow _createValidRow ()
  {
    final OffsetDateTime aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();

    // 35 columns, matching InboundTransactionRow constructor order
    // 0 id
    // 1 incomingID
    // 2 c2SeatID
    // 3 c3SeatID
    // 4 signingCertCN
    // 5 senderID
    // 6 receiverID
    // 7 docTypeID
    // 8 processID
    // 9 documentPath
    // 10 documentSize
    // 11 documentHash
    // 12 as4MessageID
    // 13 as4Timestamp
    // 14 sbdhInstanceID
    // 15 c1CountryCode (nullable)
    // 16 c4CountryCode (nullable)
    // 17 isDuplicateAS4
    // 18 isDuplicateSBDH
    // 19 status
    // 20 attemptCount
    // 21 receivedDT
    // 22 completedDT (nullable)
    // 23 reportingStatus
    // 24 nextRetryDT (nullable)
    // 25 errorDetails (nullable)
    // 26 mlsTo (nullable)
    // 27 mlsType
    // 28 mlsResponseCode (nullable)
    // 29 mlsOutboundTransactionID (nullable)
    // 30 verificationResult (nullable)
    // 31 verificationDetails (nullable)
    // 32 mlsCorrelatedOutboundTransactionID (nullable)
    // 33 closedDT (nullable)
    // 34 closedNote (nullable)
    return DBResultRowHelper.createRow ("ib-001",
                                        "incoming-001",
                                        "POP000001",
                                        "POP000002",
                                        "CN=Test Cert",
                                        "iso6523-actorid-upis::sender",
                                        "iso6523-actorid-upis::recv",
                                        "busdox-docid-qns::inv",
                                        "cenbii-procid-ubl::proc",
                                        "/tmp/test-inbound.sbd",
                                        Long.valueOf (3L),
                                        "def456hash",
                                        "as4-msg-001@sender.example",
                                        aNow,
                                        "sbdh-ib-001",
                                        null,
                                        null,
                                        Boolean.FALSE,
                                        Boolean.FALSE,
                                        "received",
                                        Integer.valueOf (0),
                                        aNow,
                                        null,
                                        "pending",
                                        null,
                                        null,
                                        null,
                                        "ALWAYS_SEND",
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null);
  }

  @Test
  public void testAllMandatoryFieldsMappedCorrectly ()
  {
    final InboundTransactionRow aTx = new InboundTransactionRow (_createValidRow ());

    assertEquals ("ib-001", aTx.getID ());
    assertEquals ("incoming-001", aTx.getIncomingID ());
    assertEquals ("POP000001", aTx.getC2SeatID ());
    assertEquals ("POP000002", aTx.getC3SeatID ());
    assertEquals ("CN=Test Cert", aTx.getSigningCertCN ());
    assertEquals ("iso6523-actorid-upis::sender", aTx.getSenderID ());
    assertEquals ("iso6523-actorid-upis::recv", aTx.getReceiverID ());
    assertEquals ("busdox-docid-qns::inv", aTx.getDocTypeID ());
    assertEquals ("cenbii-procid-ubl::proc", aTx.getProcessID ());
    assertEquals ("/tmp/test-inbound.sbd", aTx.getDocumentPath ());
    assertEquals (3L, aTx.getDocumentSize ());
    assertEquals ("def456hash", aTx.getDocumentHash ());
    assertEquals ("as4-msg-001@sender.example", aTx.getAS4MessageID ());
    assertNotNull (aTx.getAS4Timestamp ());
    assertEquals ("sbdh-ib-001", aTx.getSbdhInstanceID ());
    assertFalse (aTx.isDuplicateAS4 ());
    assertFalse (aTx.isDuplicateSBDH ());
    assertEquals (EInboundStatus.RECEIVED, aTx.getStatus ());
    assertEquals (0, aTx.getAttemptCount ());
    assertNotNull (aTx.getReceivedDT ());
    assertEquals (EReportingStatus.PENDING, aTx.getReportingStatus ());
    assertEquals (EPeppolMLSType.ALWAYS_SEND, aTx.getMlsType ());
  }

  @Test
  public void testNullableFieldsReturnNull ()
  {
    final InboundTransactionRow aTx = new InboundTransactionRow (_createValidRow ());

    assertNull (aTx.getC1CountryCode ());
    assertNull (aTx.getC4CountryCode ());
    assertNull (aTx.getCompletedDT ());
    assertNull (aTx.getNextRetryDT ());
    assertNull (aTx.getErrorDetails ());
    assertNull (aTx.getMlsTo ());
    assertNull (aTx.getMlsResponseCode ());
    assertNull (aTx.getMlsOutboundTransactionID ());
    assertNull (aTx.getVerificationResult ());
    assertNull (aTx.getVerificationDetails ());
    assertNull (aTx.getMlsCorrelatedOutboundTransactionID ());
    assertNull (aTx.getClosedDT ());
    assertNull (aTx.getClosedNote ());
  }

  @Test
  public void testVerificationFieldsMapped ()
  {
    final OffsetDateTime aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();

    final DBResultRow aRow = DBResultRowHelper.createRow ("ib-ver",
                                                          "inc-ver",
                                                          "POP000001",
                                                          "POP000002",
                                                          "CN=Ver Cert",
                                                          "sender-ver",
                                                          "recv-ver",
                                                          "doctype-ver",
                                                          "process-ver",
                                                          "/tmp/test-ver.sbd",
                                                          Long.valueOf (1L),
                                                          "hash-ver",
                                                          "as4-ver@test",
                                                          aNow,
                                                          "sbdh-ver",
                                                          "AT",
                                                          "DE",
                                                          Boolean.FALSE,
                                                          Boolean.FALSE,
                                                          "forwarded",
                                                          Integer.valueOf (1),
                                                          aNow,
                                                          aNow,
                                                          "pending",
                                                          null,
                                                          null,
                                                          null,
                                                          "ALWAYS_SEND",
                                                          "RE",
                                                          "mls-out-ver",
                                                          "rejected",
                                                          "[{\"level\":\"error\",\"type\":\"business_rule\",\"description\":\"Nope\"}]",
                                                          "out-ver",
                                                          aNow,
                                                          "closed-ver");
    final InboundTransactionRow aTx = new InboundTransactionRow (aRow);

    // The verdict is independent of the status - a rejected document may well be "forwarded"
    assertEquals (EInboundStatus.FORWARDED, aTx.getStatus ());
    assertEquals (EVerificationResult.REJECTED, aTx.getVerificationResult ());
    assertEquals ("[{\"level\":\"error\",\"type\":\"business_rule\",\"description\":\"Nope\"}]",
                  aTx.getVerificationDetails ());
    assertEquals ("out-ver", aTx.getMlsCorrelatedOutboundTransactionID ());
    assertNotNull (aTx.getClosedDT ());
    assertEquals ("closed-ver", aTx.getClosedNote ());
  }

  @Test
  public void testDuplicateFlags ()
  {
    final OffsetDateTime aNow = APBasicMetaManager.getTimestampMgr ().getCurrentDateTimeUTC ();

    final DBResultRow aRow = DBResultRowHelper.createRow ("ib-dup",
                                                          "inc-dup",
                                                          "POP000001",
                                                          "POP000002",
                                                          "CN=Dup Cert",
                                                          "sender-dup",
                                                          "recv-dup",
                                                          "doctype-dup",
                                                          "process-dup",
                                                          "/tmp/test-dup.sbd",
                                                          Long.valueOf (1L),
                                                          "hash-dup",
                                                          "as4-dup@test",
                                                          aNow,
                                                          "sbdh-dup",
                                                          "AT",
                                                          "DE",
                                                          Boolean.TRUE,
                                                          Boolean.TRUE,
                                                          "received",
                                                          Integer.valueOf (0),
                                                          aNow,
                                                          null,
                                                          "pending",
                                                          null,
                                                          null,
                                                          null,
                                                          "ALWAYS_SEND",
                                                          null,
                                                          null,
                                                          null,
                                                          null,
                                                          null,
                                                          null,
                                                          null);
    final InboundTransactionRow aTx = new InboundTransactionRow (aRow);
    assertTrue (aTx.isDuplicateAS4 ());
    assertTrue (aTx.isDuplicateSBDH ());
  }
}
