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
(ns ai.miniforge.phase.loader-test
  (:require
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} loader-support-namespace
  'ai.miniforge.phase.loader-support)

(def ^{:stratum 0} loader-test-config-resource
  "config/phase/test-support-namespaces.edn")

(deftest ^{:stratum 0} ensure-phase-implementations-loaded-test
  (testing "loading configured phase implementations registers their phase defaults"
    (phase/ensure-phase-implementations-loaded!)
    (let [phases (phase/list-phases)]
      (is (contains? phases :loader-test-phase)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} configured-phase-namespaces-test
  (testing "phase implementation namespaces are discovered from composed resources"
    (let [phase-namespaces (loader/configured-phase-namespaces)]
      (is (some #{loader-support-namespace} phase-namespaces))
      (is (every? symbol? phase-namespaces))
      (is (= (count phase-namespaces)
             (count (distinct phase-namespaces)))))))

(deftest ^{:stratum 1} concurrent-first-calls-load-once-test
  (testing "given two first callers at once → one loads, the other waits and gets the same namespaces"
    (let [loads (atom 0)
          second-load (promise)
          namespaces [loader-support-namespace]
          ;; Holds the first load open until a second one starts, or 500 ms.
          slow-config (fn []
                        (when (< 1 (swap! loads inc))
                          (deliver second-load true))
                        (deref second-load 500 nil)
                        namespaces)]
      (with-redefs [loader/configured-phase-namespaces slow-config]
        (let [callers (doall (repeatedly 2 #(future (phase/ensure-phase-implementations-loaded!))))]
          (is (= [namespaces namespaces] (mapv deref callers)))
          (is (= 1 @loads)))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (binding [loader/phase-loader-config-resource loader-test-config-resource]
      (f))
    (phase/reset-phase-loader!)))
