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
(ns ai.miniforge.cli.catalog.evidence
  "Compare two independent executions of identical regression cases.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bound-receipt? [record receipt variant]
  (and (= 1 (:schema_version receipt)) (= variant (:variant receipt))
       (= (:id record) (:attempt_id receipt))
       (= (:baseline_commit record) (:baseline_commit receipt))
       (= (:head_commit record) (:head_commit receipt))
       (= (:observed_commit receipt) (if (= variant "baseline") (:baseline_commit record) (:head_commit record)))
       (string? (:test_digest receipt)) (re-matches #"[a-f0-9]{64}" (:test_digest receipt))
       (pos-int? (get-in receipt [:counts :test]))
       (nat-int? (get-in receipt [:counts :fail]))
       (nat-int? (get-in receipt [:counts :pass]))
       (= 0 (get-in receipt [:counts :error]))
       (integer? (:exit receipt))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} comparable? [record baseline candidate]
  (and (bound-receipt? record baseline "baseline") (bound-receipt? record candidate "candidate")
       (= (:test_digest baseline) (:test_digest candidate))
       (= (+ (get-in baseline [:counts :pass]) (get-in baseline [:counts :fail]))
          (+ (get-in candidate [:counts :pass]) (get-in candidate [:counts :fail])))
       (= (get-in baseline [:counts :test]) (get-in candidate [:counts :test]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure-reason [record baseline candidate]
  (cond
    (not (comparable? record baseline candidate)) "experiment_incomparable"
    (zero? (get-in baseline [:counts :fail])) "baseline_already_satisfied"
    :else "experiment_failed"))

(defn ^{:stratum 2} improved? [record baseline candidate]
  (and (comparable? record baseline candidate)
       (= 1 (:exit baseline))
       (pos-int? (get-in baseline [:counts :fail]))
       (zero? (get-in candidate [:counts :fail] -1))
       (zero? (:exit candidate -1))))
