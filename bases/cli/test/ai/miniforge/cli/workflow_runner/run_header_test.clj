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
(ns ai.miniforge.cli.workflow-runner.run-header-test
  "A spec-driven run's header names the workflow id the run registered with
   the operator channel: the id `workflow cancel` takes.

   Layer 0: run fixtures
   Layer 1: header-run
   Layer 2: tests"
  (:require
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private completed-result
  "What the stubbed pipeline returns: a run that completed."
  {:execution/status :completed})

(def ^{:stratum 0} ^:private printing-opts
  "Run options that let the header print."
  {:quiet false})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} header-run
  "Run one spec without quiet, recording the workflow id each header print
   is given. Returns the harness result with the recorded ids under
   :header-ids."
  []
  (let [header-ids (atom [])
        record-header (fn [workflow-id _version _quiet]
                        (swap! header-ids conj workflow-id))
        run (harness/run-spec! (constantly completed-result)
                               {#'display/print-workflow-header record-header}
                               {:opts printing-opts})]
    (assoc run :header-ids @header-ids)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} header-names-the-registered-workflow-id-test
  (testing "the header prints the id the run registered for operator control"
    (let [{:keys [registered header-ids thrown]} (header-run)]
      (is (nil? thrown))
      (is (uuid? registered))
      (is (= [(str registered)] header-ids)))))
