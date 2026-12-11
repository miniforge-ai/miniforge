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
(ns ai.miniforge.agent-environment-kubernetes.checks-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.checks :as checks]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} lost
  "The boundary's answer for a call that outlived its deadline."
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/kubectl-timeout "kubectl deadline" {}))

(def ^{:stratum 0} answers
  "The Service's type and cluster IP, and a check that exits 0."
  [[["get" "service"] (fx/result 0 (str "ClusterIP/" fx/service-ip))]
   [["exec"] (fx/result 0 "")]])

(def ^{:stratum 0} budget-ms
  "A check's budget where its size does not matter: the scripted exec answers at once."
  1000)

(def ^{:stratum 0} command-check
  {:check/name :ok :check/kind :check/command :check/timeout-seconds 1 :check/argv ["true"] :check/expect-exit-code 0})

(def ^{:stratum 0} tcp-check
  {:check/name :db :check/kind :check/tcp :check/timeout-seconds 5 :check/service "db" :check/port 5432})

(def ^{:stratum 0} http-check
  {:check/name :web :check/kind :check/http :check/timeout-seconds 5 :check/service "web" :check/port 80
   :check/path "/healthz" :check/expect-status 200})

(deftest ^{:stratum 0} test-seconds-are-decimal-ascii
  (is (= ["0.100" "1.000" "61.005"] (mapv checks/seconds [100 1000 61005]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked
  "Run `check` with `timeout-ms` over `overrides` then `answers`: its result and every exec it made."
  [check timeout-ms overrides]
  (let [calls (atom [])]
    [(checks/ran (fx/scripted calls (into (vec overrides) answers)) fx/placed check timeout-ms)
     (filterv #(= "exec" (first (:args %))) @calls)]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-command-check-runs-bounded-in-the-workload-container
  (let [[result [exec]] (checked command-check 100 [])]
    (is (= {:result/check :ok :result/exit-code 0} result))
    (is (= ["exec" "-i" "-n" fx/namespace-name fx/pod "-c" "workload" "--" "sh" "-c" checks/bounded-script "sh" "0.100" "true"]
           (:args exec))))
  (testing "the command's own exit, and a timeout only with the script's closing line"
    (is (= {:result/check :ok :result/exit-code 3} (first (checked command-check budget-ms [[["exec"] (fx/remote-exit 3 "")]]))))
    (is (= {:result/check :ok :result/timed-out? true}
           (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/timed-out-exit (str "partial\n" checks/timed-out-marker "\n"))]]))))
    (is (= {:result/check :ok :result/exit-code checks/timed-out-exit} (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/timed-out-exit "")]])))))
  (testing "a process that outlived the check → escaped and never timed out, only with the script's closing line"
    (let [escaped (fx/remote-exit checks/escaped-exit (str "partial\n" checks/escaped-marker "\n"))]
      (is (= {:result/check :ok :result/timed-out? false :result/escaped? true}
             (first (checked command-check budget-ms [[["exec"] escaped]]))))
      (is (= {:result/check :db :result/timed-out? false :result/escaped? true}
             (first (checked tcp-check budget-ms [[["exec"] escaped]])))))
    (is (= {:result/check :ok :result/exit-code checks/escaped-exit}
           (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/escaped-exit "")]])))))
  (testing "a program missing from the image → unsupported and not still running, only with the script's closing line"
    (doseq [check [command-check tcp-check]]
      (let [missing (fx/remote-exit checks/unsupported-exit (str checks/unsupported-marker "\n"))
            result (first (checked check budget-ms [[["exec"] missing]]))]
        (is (= [:anomalies.agent-environment-kubernetes/check-unsupported nil]
               [(anomaly/subtype result) (get-in result [:anomaly/data :call/may-still-run?])]))))
    (is (= {:result/check :ok :result/exit-code checks/unsupported-exit}
           (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/unsupported-exit "")]]))))))

(deftest ^{:stratum 2} test-a-tcp-check-connects-to-the-cluster-ip
  (let [[result [exec]] (checked tcp-check 4500 [])]
    (is (= {:result/check :db :result/connected? true} result))
    (is (= ["nc" "-z" "-n" "-w" "5" fx/service-ip (str (:check/port tcp-check))] (take-last 7 (:args exec)))))
  (is (= {:result/check :db :result/connected? false} (first (checked tcp-check budget-ms [[["exec"] (fx/remote-exit 1 "")]]))))
  (testing "no such Service → not connected, and nothing runs"
    (is (= [{:result/check :db :result/connected? false} []] (checked tcp-check budget-ms [[["get" "service"] (fx/result 0 "")]]))))
  (testing "an unreadable Service → the read's anomaly, unmarked, and nothing runs"
    (let [[result runs] (checked tcp-check budget-ms [[["get" "service"] lost]])]
      (is (= [:anomalies.agent-environment-kubernetes/kubectl-timeout nil []]
             [(anomaly/subtype result) (get-in result [:anomaly/data :call/may-still-run?]) runs])))))

(deftest ^{:stratum 2} test-unsupported-checks-run-nothing
  (doseq [[check overrides] [[http-check []] [tcp-check [[["get" "service"] (fx/result 0 "ClusterIP/None")]]]
                             [tcp-check [[["get" "service"] (fx/result 0 "ExternalName/")]]]]]
    (let [[result runs] (checked check budget-ms overrides)]
      (is (= [:anomalies.agent-environment-kubernetes/check-unsupported []] [(anomaly/subtype result) runs])))))

(deftest ^{:stratum 2} test-an-exec-whose-end-was-unseen-is-marked
  (is (true? (get-in (first (checked command-check budget-ms [[["exec"] lost]])) [:anomaly/data :call/may-still-run?]))))
