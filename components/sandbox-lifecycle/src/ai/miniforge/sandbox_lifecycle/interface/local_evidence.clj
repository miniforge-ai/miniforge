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
(ns ai.miniforge.sandbox-lifecycle.interface.local-evidence
  "API surface class 1. Check the real-local orders profile against N6."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.local-controls :as controls]
   [ai.miniforge.sandbox-lifecycle.receipt :as receipt]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/report.edn" :sandbox-lifecycle/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify
  "Supply the protected receipt from interface.evidence and an independent
   vector of evidence references in observation order for the same run.
   Freeze target, configuration, required capabilities and inventory before
   testing. Never infer chronology from the report. Failed or unrun checks
   remain incomplete. Verified rows alone cannot authorize a release."
  [limit data protected order]
  (let [result (receipt/compare-report limit data protected)]
    (if (and result (controls/matches? protected order (= :verified-rows result)))
      result
      (anomaly/anomaly :invalid-input (translate :invalid) {}))))
