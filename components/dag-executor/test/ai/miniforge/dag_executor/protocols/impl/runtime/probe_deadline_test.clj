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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.probe-deadline-test
  "A governed run's deadline bounds the runtime probes that pick its
   capsule runtime (N11 §2.2): each probe's timeout is cut to the time
   left, and once the deadline has passed no probe runs."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.selector :as selector]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} docker-descriptor []
  (descriptor/make-descriptor {:runtime-kind :docker}))

(defn- ^{:stratum 0} deadlines-probed
  "The deadline each `runtime-info` call gets while F runs."
  [f]
  (let [seen (atom [])]
    (with-redefs [descriptor/runtime-info (fn [_ & [deadline-ms]]
                                            (swap! seen conj deadline-ms)
                                            {:available? true :runtime-version "1"})]
      (f)
      @seen)))

(deftest ^{:stratum 0} test-a-killed-probe-gets-no-grace-past-the-deadline
  (testing "given no deadline, or one more than the grace off at the kill → the usual 1 s"
    (is (= 1000 (descriptor/shutdown-grace-ms nil)))
    (is (= 1000 (descriptor/shutdown-grace-ms 55000))))
  (testing "given a deadline closer than that → the time it leaves"
    (is (= 400 (descriptor/shutdown-grace-ms 400))))
  (testing "given a deadline reached or passed at the kill → none"
    (is (= 0 (descriptor/shutdown-grace-ms 0)))
    (is (= 0 (descriptor/shutdown-grace-ms -50)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} probe-timeout
  "The timeout `descriptor/runtime-info` gives its probe for DEADLINE-MS;
   nil when no probe runs."
  [deadline-ms]
  (let [seen (atom nil)]
    (with-redefs [descriptor/run-probe (fn [_ _ timeout-ms _]
                                         (reset! seen timeout-ms)
                                         {:exit 0 :out "28.0.4" :err ""})]
      (descriptor/runtime-info (docker-descriptor) deadline-ms)
      @seen)))

(deftest ^{:stratum 1} test-selection-gives-every-probe-the-deadline
  (testing "given auto-probe or an explicit kind → each probe gets the config's deadline"
    (is (= [42 42] (deadlines-probed #(selector/select-runtime {:deadline-ms 42}))))
    (is (= [42] (deadlines-probed #(selector/select-runtime {:runtime-kind :docker :deadline-ms 42})))))
  (testing "given the selected executor's availability check → it gets the deadline too"
    (is (= [42] (deadlines-probed
                 #(dag/executor-available?
                   (oci-cli/map->OciCliExecutor {:config     {:deadline-ms 42}
                                                 :descriptor (docker-descriptor)})))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-probe-ends-by-the-deadline
  (let [now (System/currentTimeMillis)]
    (testing "given no deadline, or one far off → the probe's own 5 s"
      (is (= 5000 (probe-timeout nil)))
      (is (= 5000 (probe-timeout (+ now 60000)))))
    (testing "given a deadline 1 s off → the timeout is cut to the time left"
      (is (< 0 (probe-timeout (+ now 1000)) 1001)))
    (testing "given a deadline that has passed → no probe runs and the runtime is unavailable"
      (is (nil? (probe-timeout (dec now))))
      (is (= {:available? false :reason (messages/t :descriptor/probe-deadline-passed)}
             (descriptor/runtime-info (docker-descriptor) (dec now)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.probe-deadline-test))
