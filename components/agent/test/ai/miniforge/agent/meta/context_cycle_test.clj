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
(ns ai.miniforge.agent.meta.context-cycle-test
  "Tests for context-cycle: a cycle over a meta-loop context's own store.

   Layer 0: factories
   Layer 1: tests"
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.meta.context-cycle :as sut]
   [ai.miniforge.agent.meta.loop :as meta-loop]
   [ai.miniforge.event-stream.interface.stream :as stream]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} make-context
  "A meta-loop context on a fresh stream whose engine computes the :7d window
   for the :standard tier."
  []
  (meta-loop/create-meta-loop-context (stream/create-event-stream {:sinks []})
                                      {:reliability {:windows [:7d]
                                                     :tiers [:standard]}}))

(defn- ^{:stratum 0} failed-run-entries
  "Metrics-store entries for one run that failed with a timeout, in the shape
   `meta.sli-feed/process-event` gives a :workflow/failed event."
  []
  (let [now (java.util.Date.)]
    {:workflow-metrics [{:status :failed :timestamp now}]
     :failure-events [{:failure/class :failure.class/timeout :timestamp now}]}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} cycle-computes-from-the-contexts-store-test
  (testing "given a store holding one failed run → the cycle computes SLIs from it"
    (let [ctx (make-context)
          _ (swap! (:metrics-store ctx) merge (failed-run-entries))
          result (sut/run-cycle-from-context! ctx)]
      (is (pos? (:cycle/sli-count result)))
      (is (contains? result :cycle/started-at))
      (is (contains? result :cycle/duration-ms))
      (is (contains? result :cycle/signal-count))
      (is (contains? result :cycle/diagnosis-count))
      (is (contains? result :cycle/degradation-mode))))
  (testing "given an empty store → the cycle computes no SLIs"
    (is (zero? (:cycle/sli-count (sut/run-cycle-from-context! (make-context)))))))

(comment ::context-cycle-test)
