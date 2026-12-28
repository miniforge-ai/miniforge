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
(ns ai.miniforge.cli.workflow-runner.run-identity-test
  "One run, one id (#2377). The spec runner registers its run id with the
   operator channel, so `mf workflow cancel <id>` reaches only that id.
   The pipeline runs under the id its options carry (#1441); when the
   context handed to it dropped the id, the pipeline minted a second one,
   and its checkpoints and phase events sat under an id that a cancel
   could not reach: the request stayed `proposed` while the run went on."
  (:require
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [ai.miniforge.event-stream.interface :as es]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-spec-capturing
  "Run a spec through `harness/run-spec!` with a pipeline that records the
   options it ran with. Returns {:registered <id registered with the
   operator channel> :pipeline-opts <options the pipeline was run with>}."
  []
  (let [pipeline-opts (atom nil)
        {:keys [registered]} (harness/run-spec! (fn [_workflow _input opts]
                                                  (reset! pipeline-opts opts)
                                                  {:execution/status :completed})
                                                {})]
    {:registered registered :pipeline-opts @pipeline-opts}))

(deftest ^{:stratum 0} the-workflow-context-carries-the-run-id-test
  (testing "the context handed to the pipeline names the run it was built for"
    (let [workflow-id (random-uuid)
          ctx (context/create-workflow-context {:callbacks {}
                                                :event-stream (es/create-event-stream {:sinks []})
                                                :workflow-id workflow-id
                                                :workflow-type :quick-fix
                                                :workflow-version "latest"
                                                :quiet true})]
      (is (= workflow-id (:workflow-id ctx))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-spec-run-executes-under-its-registered-id-test
  (testing "the pipeline gets the id the operator channel routes cancels by"
    (let [{:keys [registered pipeline-opts]} (run-spec-capturing)]
      (is (uuid? registered))
      (is (some? pipeline-opts) "the pipeline ran")
      (is (= registered (:workflow-id pipeline-opts))))))
