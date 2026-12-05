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
(ns ai.miniforge.workflow.gate-failure-history-test
  "Every gate denial in a run stays in :execution/gate-failure-history;
   :execution/phase-results keeps only each phase's latest result."
  (:require [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.phase.registry :as registry]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.checkpoint-test-support :as checkpoint]
            [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
            [ai.miniforge.workflow.isolation-test-support :as isolation]
            [ai.miniforge.workflow.runner :as runner]
            [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} throw-denial
  "A policy-verify denial of a throw at namespace load."
  [{:gate :policy-verify
    :errors [{:code :std/exceptions-as-data :message "throw at namespace load"}]}])

(def ^{:stratum 0} fallback-denial
  "A policy-verify denial of the silent fallback that replaced the throw."
  [{:gate :policy-verify
    :errors [{:code :std/config-as-data :message "invalid config silently ignored"}]}])

(defn ^{:stratum 0} record
  "Record one phase result, denied by `gate-failures` when non-nil."
  [ctx phase-name gate-failures]
  (lifecycle/process-phase-result
   ctx phase-name
   (cond-> {:status :failed :phase/status :failed}
     gate-failures (assoc :phase/gate-failures gate-failures))
   (fn [metrics _] metrics)))

(def ^{:stratum 0} probe
  "Test-only phase the pack gate denies."
  :gate-failure-history-test/probe)

(def ^{:stratum 0} todo-pack
  "A pack whose one hard-halt rule denies any TODO marker."
  {:pack/id "todo-pack"
   :pack/version "2026.12.05"
   :pack/rules [{:rule/id :history/no-todo
                 :rule/severity :major
                 :rule/detection {:type :content-scan :patterns ["TODO"]}
                 :rule/enforcement {:action :hard-halt :message "no TODO markers"}}]})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} enter-probe
  "Complete with one source file carrying a TODO marker."
  [ctx]
  (assoc ctx :phase {:name probe :status :completed :started-at 0
                     :result {:status :success
                              :output {:artifact/path "src/probe.clj"
                                       :artifact/content "(ns probe) ; TODO"}}}))

(deftest ^{:stratum 1} every-denial-stays-in-the-history-test
  (let [ctx (-> {:execution/response-chain (response/create :wf)}
                (record :verify throw-denial)
                (record :implement nil)
                (record :verify fallback-denial))]
    (testing "given two denied verify rounds → the phase result keeps only the latest"
      (is (= fallback-denial
             (get-in ctx [:execution/phase-results :verify :phase/gate-failures]))))
    (testing "given two denied rounds and a clean one → the history keeps both
              denials, oldest first"
      (is (= [{:phase :verify :gate-failures throw-denial}
              {:phase :verify :gate-failures fallback-denial}]
             (:execution/gate-failure-history ctx))))))

(deftest ^{:stratum 1} no-denial-leaves-no-history-test
  (is (not (contains? (record {:execution/response-chain (response/create :wf)} :verify nil)
                      :execution/gate-failure-history))))

(deftest ^{:stratum 1} the-runner-records-a-denial-in-the-history-test
  (checkpoint/call-with-temp-checkpoint-root
   (fn [root]
     (let [result (runner/run-pipeline {:workflow/id :gate-failure-history-test
                                        :workflow/version "1.0.0"
                                        :workflow/pipeline [{:phase probe :gates [:policy-pack]}]}
                                       {:task "probe"}
                                       {:event-stream (events/create-event-stream {:sinks []})
                                        :policy-packs [todo-pack]
                                        :checkpoint/root root
                                        :skip-lifecycle-events true})
           failures (get-in result [:execution/phase-results probe :phase/gate-failures])]
       (is (= [:history/no-todo] (mapv :code (mapcat :errors failures)))
           "precondition: the pack denied the phase")
       (is (= [{:phase probe :gate-failures failures}]
              (:execution/gate-failure-history result)))))))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-phase-interceptor probe
  [config]
  {:name probe :config (registry/merge-with-defaults config) :enter enter-probe})

(registry/register-phase-defaults! probe {:phase probe :gates [] :budget {:iterations 1}})

(use-fixtures :once isolation/with-isolated-host)

(comment
  (clojure.test/run-tests (quote ai.miniforge.workflow.gate-failure-history-test)))
