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
(ns qualification.focus
  (:require
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
   [ai.miniforge.agent-environment-kubernetes.http-checks-test :as http]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.agent-environment-kubernetes.kind-conformance-test :as lifecycle]
   [cheshire.core :as json]
   [clojure.test :as test])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} original-refusal controller/refuse!)

(defn- ^{:stratum 0} millis [s] (.toEpochMilli (Instant/parse s)))

(defn- ^{:stratum 0} refusal [ctrl subject operation reason steps]
  (println "Refusal" operation reason (mapv :step/name steps))
  (original-refusal ctrl subject operation reason steps))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} measured [settings args input]
  (let [answer (kube/kubectl-run settings args input)
        now (System/currentTimeMillis)]
    (when (and (= 0 (:kubectl/exit answer)) (some #{"get"} args) (some #{"pod"} args)
               (some #{"json"} args))
      (let [pod (json/parse-string (:kubectl/out answer) true)
            created (get-in pod [:metadata :creationTimestamp])
            {:keys [startedAt finishedAt]} (get-in pod [:status :containerStatuses 0 :state :terminated])]
        (when (and created startedAt finishedAt)
          (println "Timing ms (startup, execution, collection)"
                   (- (millis startedAt) (millis created))
                   (- (millis finishedAt) (millis startedAt))
                   (- now (millis finishedAt))))))
    answer))

;------------------------------------------------------------------------------ Layer 2

(assert (and lifecycle/target-cluster http/cluster))
(with-redefs [controller/refuse! refusal
              http/admin (partial target/pinned-run measured http/cluster)]
  (let [contract (binding [test/*report-counters* (ref test/*initial-report-counters*)]
                   (test/test-vars [#'lifecycle/test-provider-passes-the-contract-suite-on-the-cluster])
                   @test/*report-counters*)
        _ (println "Lifecycle" contract)
        checks (test/run-tests 'ai.miniforge.agent-environment-kubernetes.http-checks-test)]
    (System/exit (if (and (= 1 (:test contract)) (= 6 (:test checks))
                          (test/successful? contract) (test/successful? checks)) 0 1))))
