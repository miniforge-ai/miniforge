;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.connector.result
  "Factory functions for connector protocol result maps.
   Every protocol method returns a well-known shape — these factories
   centralize construction so implementations stay DRY."
  (:import [java.time Instant]
           [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

;; -- Connector lifecycle --
(defn ^{:stratum 0} connect-result
  [handle]
  {:connection/handle    handle
   :connector/status     :connected
   :connection/opened-at (Instant/now)})

(defn ^{:stratum 0} close-result
  []
  {:connector/status     :closed
   :connection/closed-at (Instant/now)})

;; -- SourceConnector --
(defn ^{:stratum 0} discover-result
  [schemas]
  {:schemas              schemas
   :discover/total-count (count schemas)})

(defn ^{:stratum 0} extract-result
  [records cursor has-more]
  {:records              records
   :extract/cursor       cursor
   :extract/has-more     has-more
   :extract/row-count    (count records)
   :extract/completed-at (Instant/now)})

(defn ^{:stratum 0} checkpoint-result
  [cursor-state]
  {:checkpoint/id      (UUID/randomUUID)
   :checkpoint/created (Instant/now)
   :checkpoint/status  :committed
   :checkpoint/cursor  cursor-state})

;; -- SinkConnector --
(defn ^{:stratum 0} publish-result
  [records-written records-failed]
  {:publish/records-written records-written
   :publish/records-failed  records-failed})
