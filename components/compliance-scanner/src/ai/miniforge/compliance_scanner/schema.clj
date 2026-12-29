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
(ns ai.miniforge.compliance-scanner.schema
  "Malli schemas for compliance-scanner domain types.

   Layer 0 — pure data definitions, no dependencies.")

;------------------------------------------------------------------------------ Layer 0

;; Violation — one detected instance of a rule breach
(def ^{:stratum 0} Violation
  [:map
   [:rule/id       :keyword]
   [:rule/category [:string {:min 1}]]
   [:rule/title    :string]
   [:file          :string]
   [:line          :int]
   [:column        {:optional true} :int]
   [:current       :string]
   [:suggested     [:maybe :string]]
   [:auto-fixable? :boolean]
   [:rationale     :string]])

;; PlanSummary — aggregate counts
(def ^{:stratum 0} PlanSummary
  [:map
   [:total-violations :int]
   [:auto-fixable     :int]
   [:needs-review     :int]
   [:files-affected   :int]
   [:rules-violated   :int]])

;------------------------------------------------------------------------------ Layer 1

;; ScanResult — output of the scan phase
(def ^{:stratum 1} ScanResult
  [:map
   [:violations       [:vector Violation]]
   [:rules-scanned    [:vector :keyword]]
   [:files-scanned    :int]
   [:scan-duration-ms :int]
   ;; anomalies of content-scan rules not run: a glob that does not compile
   [:rules-refused    {:optional true} [:vector :map]]
   ;; files not read because the path, or a directory above it, is a symbolic link
   [:files-skipped    {:optional true} [:vector [:map [:path :string] [:reason :keyword]]]]])

;; PlanTask — one DAG task node
(def ^{:stratum 1} PlanTask
  [:map
   [:task/id         uuid?]
   [:task/deps       [:set uuid?]]
   [:task/file       :string]
   [:task/rule-id    :keyword]
   [:task/violations [:vector Violation]]])

;; DeltaReport — final serialisable output
(def ^{:stratum 1} DeltaReport
  [:map
   [:repo-path       :string]
   [:standards-path  :string]
   [:scan-timestamp  :string]
   [:summary         PlanSummary]
   [:violations      [:vector Violation]]])

;------------------------------------------------------------------------------ Layer 2

;; Plan — output of the plan phase
(def ^{:stratum 2} Plan
  [:map
   [:dag-tasks [:vector PlanTask]]
   [:work-spec :string]
   [:summary   PlanSummary]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])

  (m/validate Violation
              {:rule/id       :std/clojure
               :rule/category "210"
               :rule/title    "Clojure Map Access"
               :file          "components/foo/src/ai/miniforge/foo/core.clj"
               :line          42
               :current       "(or (:k m) default)"
               :suggested     "(get m :k default)"
               :auto-fixable? true
               :rationale     "Literal default, non-JSON field"})
  ;; => true

  :leave-this-here)
