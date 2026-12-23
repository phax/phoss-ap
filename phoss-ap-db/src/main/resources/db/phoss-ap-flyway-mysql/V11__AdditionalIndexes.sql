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


-- Additional indices (issue #155)
-- * outbound_transaction (status, mls_status, completed_dt): the sent business documents still
--   waiting for their MLS ("getAllForMlsMissingNotification" of the retry scheduler and
--   "getAllWaitingForMls"), ordered by "completed_dt". "mls_status" is "pending" only for business
--   documents, so "transaction_type" is not needed in the index.
-- * inbound_transaction (status, mls_response_code, as4_timestamp): the forwarded business
--   documents without an MLS response code ("getAllForMlsApiTimeout" of the retry scheduler),
--   ordered by "as4_timestamp".
-- * outbound_sending_attempt_archive (outbound_transaction_id) and
--   inbound_forwarding_attempt_archive (inbound_transaction_id): the deletion of the attempts of a
--   transaction by the archive cleanup. The live attempt tables already have these indices.
-- * outbound_transaction_archive (sbdh_instance_id) and inbound_transaction_archive
--   (sbdh_instance_id): the lookup by SBDH Instance Identifier including the archive. The live
--   tables already have these indices.
-- * inbound_transaction (received_dt) and inbound_transaction_archive (received_dt): the default
--   sort order (newest first) and the reception date range filter of the paged list of inbound
--   transactions (issue #162).
-- MySQL can only index the TEXT columns "mls_status" and "mls_response_code" with a prefix length.
-- All values of these columns are shorter than the prefix length, so the index still serves the
-- equality and IS NULL conditions, and the range and sort on the following column.

CREATE INDEX idx_outbound_status_mls_compl ON `outbound_transaction` (`status`, `mls_status`(20), `completed_dt`);
CREATE INDEX idx_inbound_status_mls_as4_ts ON `inbound_transaction` (`status`, `mls_response_code`(20), `as4_timestamp`);

CREATE INDEX idx_outbnd_att_arch_tx        ON `outbound_sending_attempt_archive` (`outbound_transaction_id`);
CREATE INDEX idx_inbnd_att_arch_tx         ON `inbound_forwarding_attempt_archive` (`inbound_transaction_id`);

CREATE INDEX idx_outbnd_arch_sbdh_inst_id  ON `outbound_transaction_archive` (`sbdh_instance_id`);
CREATE INDEX idx_inbnd_arch_sbdh_inst_id   ON `inbound_transaction_archive` (`sbdh_instance_id`);

CREATE INDEX idx_inbound_received_dt       ON `inbound_transaction` (`received_dt`);
CREATE INDEX idx_inbnd_arch_received_dt    ON `inbound_transaction_archive` (`received_dt`);
