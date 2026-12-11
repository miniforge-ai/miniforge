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
   answer after, and turns an adapter's throw into a fault."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface :as job-runner]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [clojure.test :refer [deftest is testing]]))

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

(deftest ^{:stratum 1} shutdown-test
  (testing "a valid answer passes; a throw and a wrong shape are faults"
    (is (= [{:job-runner/dropped #{run-id} :job-runner/unfinished #{}}
            :anomalies.job-runner/adapter-failed :anomalies.job-runner/invalid-adapter-output]
           (map #(let [answer (job-runner/shutdown! (answering (atom []) identity %))]
                   (if (anomaly/anomaly? answer) (anomaly/subtype answer) answer))
                [(constantly {:job-runner/dropped #{run-id} :job-runner/unfinished #{}})
                 #(throw (ex-info "pool gone" {}))
                 (constantly {:job-runner/dropped [run-id] :job-runner/unfinished #{}})])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} start-test
  (let [seen (atom [])
        ok (answering seen #(hash-map :job-runner/run-id (:launch/run-id %)) (constantly nil))]
    (testing "a valid launch reaches the adapter and its answer passes"
      (is (= {:job-runner/run-id run-id} (job-runner/start! ok launch))))
    (testing "an invalid launch is invalid-input and never reaches the adapter"
      (is (= (repeat 4 :anomalies.job-runner/invalid-input)
             (map (comp anomaly/subtype (partial job-runner/start! ok))
                  [(dissoc launch :launch/run-id) (assoc launch :launch/extra 1)
                   (assoc launch :launch/inputs {:task "a keyword key"})
                   (assoc-in launch [:launch/workflow :version] "")])))
      (is (= [run-id] @seen))))
  (testing "a throw is adapter-failed; an answer naming another run, or no run, is invalid-adapter-output"
    (is (= [:anomalies.job-runner/adapter-failed :anomalies.job-runner/invalid-adapter-output
            :anomalies.job-runner/invalid-adapter-output]
           (map #(anomaly/subtype (job-runner/start! (answering (atom []) % (constantly nil)) launch))
                [(fn [_] (throw (ex-info "pool gone" {})))
                 (constantly {:job-runner/run-id (random-uuid)})
                 (constantly {})])))))
