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
(ns ai.miniforge.job-runner.port-test
  "The port checks a launch before the adapter sees it and the adapter's
   answer after, and turns an adapter's throw into a fault. An interrupt
   propagates with the thread's flag set."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface :as job-runner]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [ai.miniforge.job-runner.refusal :as refusal]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-id #uuid "00000000-0000-0000-0000-000000000001")

(defn ^{:stratum 0} answering
  "A runner whose `start!` and `shutdown!` call `started` and `stopped`,
   recording each launch it is given in `seen`."
  [seen started stopped]
  (reify protocol/JobRunner
    (start! [_ l] (swap! seen conj (:launch/run-id l)) (started l))
    (shutdown! [_] (stopped))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} launch
  {:launch/run-id run-id
   :launch/workflow {:id "implement" :version "1.0.0"}
   :launch/inputs {"task" "add a test"}
   :launch/claim! (constantly :claimed)
   :launch/finish! (constantly nil)})

(deftest ^{:stratum 1} test-shutdown-answer-checked
  (testing "given a shutdown answer → a valid one passes; a throw or a wrong shape is a fault"
    (is (= [{:job-runner/dropped #{run-id} :job-runner/unfinished #{}}
            :anomalies.job-runner/adapter-failed :anomalies.job-runner/invalid-adapter-output]
           (map #(let [answer (job-runner/shutdown! (answering (atom []) identity %))]
                   (if (anomaly/anomaly? answer) (anomaly/subtype answer) answer))
                [(constantly {:job-runner/dropped #{run-id} :job-runner/unfinished #{}})
                 #(throw (ex-info "pool gone" {}))
                 (constantly {:job-runner/dropped [run-id] :job-runner/unfinished #{}})])))
    (is (= (repeat 5 :anomalies.job-runner/invalid-adapter-output)
           (map #(anomaly/subtype (job-runner/shutdown! (answering (atom []) identity (constantly %))))
                [{:job-runner/dropped #{"1"} :job-runner/unfinished #{}} {:job-runner/dropped #{}}
                 {:job-runner/dropped #{} :job-runner/unfinished [run-id]}
                 {:job-runner/dropped #{run-id} :job-runner/unfinished #{run-id}}
                 {:job-runner/dropped #{} :job-runner/unfinished #{} :job-runner/extra 1}])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-explicit-limits-require-the-adapter-capability
  (let [limits {:cpu-millicores 600 :memory-mib 256}
        request (assoc launch :launch/resources limits)
        observed (atom [])
        limited-adapter (fn [capable?]
                          (reify protocol/JobRunner
                            (start! [_ l] (swap! observed conj l) {:job-runner/run-id run-id})
                            (shutdown! [_] nil)
                            protocol/ResourceLimits
                            (resource-limits? [_] capable?)))
        legacy (answering observed (constantly {:job-runner/run-id run-id}) (constantly nil))]
    (doseq [adapter [legacy (limited-adapter false)]]
      (is (= :anomalies.job-runner/unsupported-resource-limits
             (anomaly/subtype (job-runner/start! adapter request)))))
    (is (empty? @observed))
    (is (= {:job-runner/run-id run-id} (job-runner/start! (limited-adapter true) request)))
    (is (= [request] @observed))))

(deftest ^{:stratum 2} test-interrupt-propagates-with-its-flag
  (testing "given an adapter whose start! is interrupted → the port rethrows it, and the thread's flag stays set"
    ;; Read the flag before any `is`: clojure.test's report counter runs an
    ;; STM transaction, which clears a pending interrupt.
    (let [outcome (fn [^Throwable interrupt]
                    (let [runner (answering (atom []) (fn [_] (throw interrupt)) (constantly nil))
                          thrown (try+ (job-runner/start! runner launch) (catch Object _ (:throwable &throw-context)))]
                      [(identical? interrupt thrown) (Thread/interrupted)]))]
      ;; The second interrupt has an ex-info cause, which slingshot reads as
      ;; the thrown object.
      (is (= [[true true] [true true] false]
             [(outcome (InterruptedException. "stopped"))
              (outcome (doto (InterruptedException. "stopped") (.initCause (ex-info "store gone" {}))))
              (refusal/caught? (InterruptedException. "stopped"))])))))

(deftest ^{:stratum 2} test-launch-and-start-answer-checked
  (let [seen (atom [])
        ok (answering seen #(hash-map :job-runner/run-id (:launch/run-id %)) (constantly nil))]
    (testing "given a valid launch → it reaches the adapter and the answer passes"
      (is (= {:job-runner/run-id run-id} (job-runner/start! ok launch))))
    (testing "given an invalid launch → invalid-input, and the adapter never sees it"
      (is (= (repeat 9 :anomalies.job-runner/invalid-input)
             (map (comp anomaly/subtype (partial job-runner/start! ok))
                  [(dissoc launch :launch/run-id) (assoc launch :launch/run-id "1") (assoc launch :launch/extra 1)
                   (assoc launch :launch/inputs {:task "a keyword key"})
                   (assoc-in launch [:launch/workflow :version] "")
                   (dissoc launch :launch/claim!) (assoc launch :launch/claim! :not-a-fn)
                   (dissoc launch :launch/finish!) (assoc launch :launch/finish! :not-a-fn)])))
      (is (= [run-id] @seen))))
  (testing "given an adapter that throws or names another run, none, or more → a fault"
    (is (= [:anomalies.job-runner/adapter-failed :anomalies.job-runner/invalid-adapter-output
            :anomalies.job-runner/invalid-adapter-output :anomalies.job-runner/invalid-adapter-output]
           (map #(anomaly/subtype (job-runner/start! (answering (atom []) % (constantly nil)) launch))
                [(fn [_] (throw (ex-info "pool gone" {})))
                 (constantly {:job-runner/run-id (random-uuid)})
                 (constantly {})
                 #(hash-map :job-runner/run-id (:launch/run-id %) :job-runner/extra 1)]))))
  (testing "given an adapter that throws an Error → the Error propagates"
    (is (thrown? AssertionError
                 (job-runner/start! (answering (atom []) (fn [_] (throw (AssertionError. "bug"))) (constantly nil))
                                    launch)))))
