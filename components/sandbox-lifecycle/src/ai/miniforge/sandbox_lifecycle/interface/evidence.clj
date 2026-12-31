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
(ns ai.miniforge.sandbox-lifecycle.interface.evidence
  "API surface class 1. Render and verify N6 Sandbox reports against trusted records."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.receipt :as receipt]
   [ai.miniforge.sandbox-lifecycle.render :as writer]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/report.edn" :sandbox-lifecycle/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify
  "Supply a byte limit, report bytes and an independent protected receipt.
   :sha256 pins the exact bytes. :run is the expected header excluding checks
   and metadata. :inventory lists frozen scope, check, expected and source.
   :resolved maps opaque evidence references to verified {:run ... :row ...}
   after checking private correlations. Never build this from the report.
   Returns :verified-rows, :incomplete or an anomaly. This verifies a supplied
   inventory only. Release qualification still requires independent coverage."
  [limit data protected]
  (or (receipt/compare-report limit data protected)
      (anomaly/anomaly :invalid-input (translate :invalid) {})))

(defn ^{:stratum 1} render
  "Supply a byte limit, a trusted run, inventory and resolved records as in
   verify (without :sha256), and a vector of explicit failed or unrun rows
   with a missing reason. All inputs must already be redacted. Returns
   {:data bytes :sha256 digest} or an anomaly. Protect the digest separately."
  [limit protected gaps]
  (or (writer/assemble limit protected gaps)
      (anomaly/anomaly :invalid-input (translate :invalid) {})))

(comment (render 1 {} []))
