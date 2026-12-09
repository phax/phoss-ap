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

-- Job claims for jobs that must run only once per period across all instances (issue #146)
-- Used by the Peppol Reporting (scheduled and via API). The primary key makes sure only one
-- instance can insert the claim of a period. "claim_token" identifies the winner of a claim;
-- "lease_end_dt" is the date time after which another run may take over a claim that was not
-- finished.

CREATE TABLE `ap_job_claim` (
  `job_key`       VARCHAR(100)  NOT NULL,
  `period_key`    VARCHAR(100)  NOT NULL,
  `status`        VARCHAR(50)   NOT NULL,
  `claim_token`   VARCHAR(36)   NOT NULL,
  `claimed_dt`    DATETIME(6)   NOT NULL,
  `lease_end_dt`  DATETIME(6)   NOT NULL,
  `finished_dt`   DATETIME(6),
  CONSTRAINT `pk_ap_job_claim` PRIMARY KEY (`job_key`, `period_key`)
);
