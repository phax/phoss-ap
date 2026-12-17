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

-- Issue #151: "ap_claim" (V9) and "as4_duplicate_item" (V2) were created without table options, so
-- they got the default collation of the database. All other tables use "DEFAULT CHARSET=utf8mb4"
-- and therefore the default collation of that character set. If the two differ, comparing columns
-- of these tables fails with "Illegal mix of collations".
-- Converting to the character set without an explicit collation gives the same collation as the
-- V1 tables, on MySQL as well as on MariaDB.

ALTER TABLE `ap_claim` CONVERT TO CHARACTER SET utf8mb4;
ALTER TABLE `as4_duplicate_item` CONVERT TO CHARACTER SET utf8mb4;
