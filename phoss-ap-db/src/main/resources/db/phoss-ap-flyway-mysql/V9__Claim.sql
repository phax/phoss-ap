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

-- Claims for work that must be done only once across all instances (issues #146 and #147)
-- "claim_type" identifies the kind of work, "claim_key" the item within that type:
--   * "peppol-reporting" with the reporting period (e.g. "2026-11") - creating and sending the
--     Peppol Reports of a period
--   * "inbound-sbdh" with the SBDH Instance Identifier - the duplicate detection of received
--     documents
-- The primary key makes sure only one instance can insert a claim. "claim_token" identifies the
-- winner of a claim; "lease_end_dt" is the date time after which another run may take over a claim
-- that was not finished. Claims of the type "inbound-sbdh" are deleted after
-- "duplicate.detection.sbdh.retention".

CREATE TABLE `ap_claim` (
  `claim_type`    VARCHAR(100)  NOT NULL,
  `claim_key`     VARCHAR(255)  NOT NULL,
  `status`        VARCHAR(50)   NOT NULL,
  `claim_token`   VARCHAR(36)   NOT NULL,
  `claimed_dt`    DATETIME(6)   NOT NULL,
  `lease_end_dt`  DATETIME(6)   NOT NULL,
  `finished_dt`   DATETIME(6),
  CONSTRAINT `pk_ap_claim` PRIMARY KEY (`claim_type`, `claim_key`)
);

CREATE INDEX `idx_ap_claim_type_claimed_dt` ON `ap_claim` (`claim_type`, `claimed_dt`);
