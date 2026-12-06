--
-- Copyright (C) 2026 Philip Helger (www.helger.com)
-- philip[at]helger[dot]com
--
-- Licensed under the Apache License, Version 2.0 (the "License");
-- you may not use this file except in compliance with the License.
-- You may obtain a copy of the License at
--
--         http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing, software
-- distributed under the License is distributed on an "AS IS" BASIS,
-- WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
-- See the License for the specific language governing permissions and
-- limitations under the License.
--

-- Closing of failed transactions and their delayed archival (issue #137)
-- "closed_dt" is the date time when an operator closed a failed transaction (status "rejected" or
-- "permanently_failed") as handled, "closed_note" is the optional note provided with it. A closed
-- transaction is archived with the next archival run. Existing rows default to NULL, meaning "not
-- closed". Mirrored into the archive tables.
-- The column order must stay identical to the archive tables, because archival copies rows with
-- "INSERT INTO ..._archive SELECT * FROM ...".
-- Failed transactions now get a "completed_dt" as well, because a failed transaction that was not
-- closed is archived after "archival.failed.delay". Existing failed rows are backfilled with the
-- date time of their last attempt, or with their creation or reception date time if there was no
-- attempt.

-- DB2 puts a table into REORG-pending state after ALTER TABLE ... ADD COLUMN,
-- so a REORG is required before the table is fully usable (and before exceeding
-- DB2's limit of 3 pending ALTERs per table).
ALTER TABLE outbound_transaction         ADD COLUMN closed_dt TIMESTAMP;
ALTER TABLE outbound_transaction         ADD COLUMN closed_note CLOB;
CALL SYSPROC.ADMIN_CMD('REORG TABLE outbound_transaction');

ALTER TABLE outbound_transaction_archive ADD COLUMN closed_dt TIMESTAMP;
ALTER TABLE outbound_transaction_archive ADD COLUMN closed_note CLOB;
CALL SYSPROC.ADMIN_CMD('REORG TABLE outbound_transaction_archive');

ALTER TABLE inbound_transaction          ADD COLUMN closed_dt TIMESTAMP;
ALTER TABLE inbound_transaction          ADD COLUMN closed_note CLOB;
CALL SYSPROC.ADMIN_CMD('REORG TABLE inbound_transaction');

ALTER TABLE inbound_transaction_archive  ADD COLUMN closed_dt TIMESTAMP;
ALTER TABLE inbound_transaction_archive  ADD COLUMN closed_note CLOB;
CALL SYSPROC.ADMIN_CMD('REORG TABLE inbound_transaction_archive');

UPDATE outbound_transaction SET completed_dt = COALESCE(
  (SELECT MAX(a.attempt_dt) FROM outbound_sending_attempt a
    WHERE a.outbound_transaction_id = outbound_transaction.id),
  created_dt)
WHERE status IN ('rejected', 'permanently_failed') AND completed_dt IS NULL;

UPDATE inbound_transaction SET completed_dt = COALESCE(
  (SELECT MAX(a.attempt_dt) FROM inbound_forwarding_attempt a
    WHERE a.inbound_transaction_id = inbound_transaction.id),
  received_dt)
WHERE status IN ('rejected', 'permanently_failed') AND completed_dt IS NULL;
