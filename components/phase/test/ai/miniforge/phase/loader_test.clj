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
   [ai.miniforge.phase.loader :as loader])
  (:import
   [java.util.concurrent TimeUnit]
   [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} loader-support-namespace
  'ai.miniforge.phase.loader-support)

(def ^{:stratum 0} loader-test-config-resource
  "config/phase/test-support-namespaces.edn")

(def ^{:stratum 0} optional-namespaces-config-resource
  "Lists loader-support and a namespace whose source is on no classpath."
  "config/phase/test-optional-namespaces.edn")

(def ^{:stratum 0} absent-namespace
  'ai.miniforge.phase.nonexistent-test-ns)

(def ^{:stratum 0} wait-limit-ms
  "How long the concurrent test waits on a call before counting it as hung.
   Far longer than a held load takes to release, so it ends only a hang."
  5000)

(defn- ^{:stratum 0} parked?
  "True when `thread` is waiting: on a monitor, a lock or a promise."
  [^Thread thread]
  (contains? #{"BLOCKED" "WAITING" "TIMED_WAITING"} (str (.getState thread))))

(deftest ^{:stratum 0} ensure-phase-implementations-loaded-test
  (testing "loading configured phase implementations registers their phase defaults"
    (phase/ensure-phase-implementations-loaded!)
    (let [phases (phase/list-phases)]
      (is (contains? phases :loader-test-phase)))))

(deftest ^{:stratum 0} present-namespace-load-error-throws-test
  (testing "given a present namespace whose load fails → the error reaches the caller, every call"
    (with-redefs [loader/require-ns! (fn [_] (throw (ex-info "load failed" {})))]
      (is (thrown? clojure.lang.ExceptionInfo (phase/ensure-phase-implementations-loaded!)))
      (is (thrown? clojure.lang.ExceptionInfo (phase/ensure-phase-implementations-loaded!))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} configured-phase-namespaces-test
  (testing "phase implementation namespaces are discovered from composed resources"
    (let [phase-namespaces (loader/configured-phase-namespaces)]
      (is (some #{loader-support-namespace} phase-namespaces))
      (is (every? symbol? phase-namespaces))
      (is (= (count phase-namespaces)
             (count (distinct phase-namespaces)))))))

(deftest ^{:stratum 1} concurrent-first-calls-load-once-test
  (testing "given a second call while the first is loading → it waits, and the phases load once"
    (let [loads (atom 0)
          loading (promise)
          finish (promise)
          namespaces [loader-support-namespace]
          held-config (fn []
                        (swap! loads inc)
                        (deliver loading true)
                        (deref finish wait-limit-ms nil)
                        namespaces)]
      (with-redefs [loader/configured-phase-namespaces held-config]
        (let [first-call (future (phase/ensure-phase-implementations-loaded!))
              _ (deref loading wait-limit-ms nil)
              second-result (promise)
              second-call (Thread. (bound-fn []
                                     (deliver second-result
                                              (phase/ensure-phase-implementations-loaded!))))]
          (.start second-call)
          ;; Hold the first load until the second call waits: on the lock, or
          ;; without one in a load of its own.
          (let [deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS wait-limit-ms))]
            (while (and (not (parked? second-call)) (< (System/nanoTime) deadline))
              (Thread/yield)))
          (deliver finish true)
          (is (= [{:loaded namespaces :skipped []}
                  {:loaded namespaces :skipped []}]
                 [(deref first-call wait-limit-ms nil) (deref second-result wait-limit-ms nil)]))
          (is (= 1 @loads)))))))

(deftest ^{:stratum 1} absent-namespace-is-skipped-test
  (binding [loader/phase-loader-config-resource optional-namespaces-config-resource]
    (testing "given a configured namespace not on the classpath → it is skipped, the rest load"
      (is (= {:loaded [loader-support-namespace] :skipped [absent-namespace]}
             (phase/ensure-phase-implementations-loaded!)))
      (is (contains? (phase/list-phases) :loader-test-phase)))
    (testing "given a skipped namespace → the unknown-phase error names it"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo (re-pattern (Pattern/quote (str absent-namespace)))
                            (phase/get-phase-interceptor {:phase :phase-no-namespace-registers}))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (binding [loader/phase-loader-config-resource loader-test-config-resource]
      (f))
    (phase/reset-phase-loader!)))
