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
(ns stratum-lifecycle-test
  (:require [clojure.test :refer [deftest is testing]]
            [stratum-fixtures :as fixtures]
            [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy])
  (:import [java.util.concurrent CompletableFuture]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} await-worker! [started mode worker]
  (let [shortest-deadline-ms 1]
    (is (= worker (deref started fixtures/startup-ms nil)))
    (when (= mode :deadline) (.join ^Thread worker shortest-deadline-ms))))

(defn- ^{:stratum 0} ignore-interrupt! [started ^CompletableFuture release]
  (deliver started true)
  (.join release))

(defn- ^{:stratum 0} signal-and-wait! [started done]
  (try
    (deliver started (Thread/currentThread))
    @(promise)
    (finally (deliver done true))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-normal-exit-deadline-and-shutdown
  (testing "given a successful parser → its thread exits before returning"
    (let [finished (promise)]
      (lifecycle/within! fixtures/startup-ms #(deliver finished (Thread/currentThread)))
      (is (realized? finished))
      (is (false? (some-> (deref finished 0 nil) .isAlive)))))
  (doseq [mode [:deadline :shutdown]]
    (testing (str "given an active parser → " mode " waits for cleanup")
      (let [started (promise)
            done (promise)
            task (partial signal-and-wait! started done)]
        (lifecycle/with-worker! task (partial await-worker! started mode))
        (is (realized? done))
        (is (false? (some-> (deref started 0 nil) .isAlive)))))))

(deftest ^{:stratum 1 :integration true} test-unresponsive-parser-retires-the-listener
  (let [started (promise)
        release (CompletableFuture.)
        shortest-grace-ms 1
        settings (assoc @policy/settings :stratum/shutdown-ms shortest-grace-ms)]
    (try
      (with-redefs [policy/settings (delay settings)]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"shutdown-timeout"
                              (lifecycle/with-worker!
                                (partial ignore-interrupt! started release)
                                (fn [_] (is (true? (deref started fixtures/startup-ms false))))))))
      (finally (.complete release true)))))
