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
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} lost
  "The boundary's answer for a call that outlived its deadline."
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/kubectl-timeout "kubectl deadline" {}))

(def ^{:stratum 0} answers
  "The Service's type and cluster IP, a check that exits 0, and a check pod created, as `-o json` prints it."
  [[["get" "service"] (fx/result 0 (str "ClusterIP/" fx/service-ip))]
   [["exec"] (fx/result 0 "")]
   [["create"] (fx/result 0 (json/generate-string {:kind "Pod"}))]])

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

(def ^{:stratum 0} image-check
  {:check/name :migrated :check/kind :check/image :check/timeout-seconds 5
   :check/image "registry.example/migrate@sha256:0" :check/argv ["migrate" "--check"] :check/expect-exit-code 0})

(def ^{:stratum 0} placed (assoc fx/placed :target/isolation "shared-kernel"))

(defn- ^{:stratum 0} probe-ended
  "A read of a check pod whose container ended with `exit`, having written `message`."
  [exit message]
  (fx/result 0 (json/generate-string {:kind "Pod"
                                      :status {:containerStatuses [{:name manifests/check-container-name
                                                                    :state {:terminated {:exitCode exit
                                                                                         :message message
                                                                                         :reason "Completed"}}}]}})))

(defn- ^{:stratum 0} ran? [call] (contains? #{"exec" "create"} (first (:args call))))

(deftest ^{:stratum 0} test-seconds-are-decimal-ascii
  (is (= ["0.100" "1.000" "61.005"] (mapv checks/seconds [100 1000 61005])))
  (is (= ["1" "1" "1" "2"] (mapv checks/whole-seconds [0 1 1000 1001]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked
  "Run `check` with `timeout-ms` over `overrides` then `answers`: its result and every exec or pod create it made."
  [check timeout-ms overrides]
  (let [calls (atom [])]
    [(checks/ran (fx/settings) (fx/scripted calls (into (vec overrides) answers)) placed check timeout-ms)
     (filterv ran? @calls)]))

(deftest ^{:stratum 1} test-a-check-in-a-pod-of-its-own-has-time-to-start
  (let [settings (fx/settings)
        grace (:kubernetes/check-grace-ms settings)]
    (is (= (+ 5000 grace) (checks/call-ms settings command-check 5000)))
    (is (= (+ 5000 grace (:kubernetes/check-start-ms settings))
           (checks/call-ms settings tcp-check 5000)
           (checks/call-ms settings http-check 5000)))))

(deftest ^{:stratum 1} test-a-pod-result-is-what-the-script-wrote
  (let [ended #(checks/pod-result http-check {:pod/exit-code %1 :pod/message %2 :pod/reason "Completed"})]
    (is (= {:result/check :web :result/status 404} (ended 0 "404")))
    (is (= {:result/check :db :result/connected? true}
           (checks/pod-result tcp-check {:pod/exit-code 0
                                         :pod/message checks/connected-marker
                                         :pod/reason "Completed"})))
    (is (= {:result/check :web :result/connected? false} (ended 0 checks/unanswered-marker)))
    (is (= {:result/check :web :result/timed-out? true} (ended 0 checks/timed-out-marker)))
    (is (= {:result/check :web :result/timed-out? true} (checks/pod-result http-check {:pod/timed-out? true})))
    (is (= :anomalies.agent-environment-kubernetes/check-unsupported (anomaly/subtype (ended 0 checks/unsupported-marker))))
    (testing "any other end, a status outside 100-599 or text around it → check-probe-failed with the exit, never a status"
      (doseq [[exit message] [[137 ""] [1 "200"] [1 checks/connected-marker] [0 "600"] [0 "099"] [0 "20"] [0 "200 OK"]
                              [0 ""]]]
        (let [failed (ended exit message)]
          (is (= [:anomalies.agent-environment-kubernetes/check-probe-failed exit]
                 [(anomaly/subtype failed) (get-in failed [:anomaly/data :pod/exit-code])])
              (str exit " " message)))))
    (testing "the pod's anomaly → as it is"
      (is (= fx/unsent (checks/pod-result http-check fx/unsent))))))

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
             (first (checked command-check budget-ms [[["exec"] escaped]])))))
    (is (= {:result/check :ok :result/exit-code checks/escaped-exit}
           (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/escaped-exit "")]])))))
  (testing "a program missing from the image → unsupported and not still running, only with the script's closing line"
    (let [missing (fx/remote-exit checks/unsupported-exit (str checks/unsupported-marker "\n"))
          result (first (checked command-check budget-ms [[["exec"] missing]]))]
      (is (= [:anomalies.agent-environment-kubernetes/check-unsupported nil]
             [(anomaly/subtype result) (get-in result [:anomaly/data :call/may-still-run?])])))
    (is (= {:result/check :ok :result/exit-code checks/unsupported-exit}
           (first (checked command-check budget-ms [[["exec"] (fx/remote-exit checks/unsupported-exit "")]]))))))

(deftest ^{:stratum 2} test-a-tcp-check-connects-from-a-check-pod
  (let [[result [create & more]] (checked tcp-check 4500 [[["get" "pod"] (probe-ended 0 checks/connected-marker)]])
        container (get-in (json/parse-string (:stdin create) true) [:spec :containers 0])]
    (is (= {:result/check :db :result/connected? true} result))
    (is (= [["create" "-f" "-" "-o" "json"] nil] [(:args create) more]) "one pod, and no exec in the workload")
    (is (= [(:kubernetes/check-image (fx/settings)) ["sh" "-c" checks/tcp-script "sh" "5" fx/service-ip "5432"]]
           [(:image container) (:command container)])
        "the pinned image, connecting to the cluster IP"))
  (is (= {:result/check :db :result/connected? false}
         (first (checked tcp-check budget-ms [[["get" "pod"] (probe-ended 0 checks/unanswered-marker)]]))))
  (testing "no such Service → not connected, and nothing runs"
    (is (= [{:result/check :db :result/connected? false} []] (checked tcp-check budget-ms [[["get" "service"] (fx/result 0 "")]]))))
  (testing "an unreadable Service → the read's anomaly, unmarked, and nothing runs"
    (let [[result runs] (checked tcp-check budget-ms [[["get" "service"] lost]])]
      (is (= [:anomalies.agent-environment-kubernetes/kubectl-timeout nil []]
             [(anomaly/subtype result) (get-in result [:anomaly/data :call/may-still-run?]) runs])))))

(deftest ^{:stratum 2} test-an-http-check-runs-its-probe-in-a-check-pod
  (let [[result [create & more]] (checked http-check 4500 [[["get" "pod"] (probe-ended 0 "200")]])
        manifest (json/parse-string (:stdin create) true)
        container (get-in manifest [:spec :containers 0])]
    (is (= {:result/check :web :result/status 200} result))
    (is (= [["create" "-f" "-" "-o" "json"] nil] [(:args create) more]) "one pod, and nothing in the workload container")
    (is (= [(:kubernetes/check-image (fx/settings)) ["sh" "-c" checks/http-script "sh" "5" fx/service-ip "80" "/healthz" "web:80"]]
           [(:image container) (:command container)])
        "the pinned image, the request sent to the cluster IP, the Host the Service's name and port")
    (is (= "shared-kernel" (get-in manifest [:metadata :labels :miniforge.ai/isolation]))))
  (testing "a check pod's anomaly → the check's"
    (is (= :anomalies.agent-environment-kubernetes/check-pod-refused
           (anomaly/subtype (first (checked http-check budget-ms [[["create"] (fx/refusal "Forbidden")]]))))))
  (testing "no such Service → not connected, and no pod made; an unreadable one → the read's anomaly"
    (is (= [{:result/check :web :result/connected? false} []] (checked http-check budget-ms [[["get" "service"] (fx/result 0 "")]])))
    (is (= [:anomalies.agent-environment-kubernetes/kubectl-timeout []]
           (update (checked http-check budget-ms [[["get" "service"] lost]]) 0 anomaly/subtype)))))

(deftest ^{:stratum 2} test-unsupported-checks-run-nothing
  (doseq [[check overrides] [[image-check []]
                             [tcp-check [[["get" "service"] (fx/result 0 "ClusterIP/None")]]]
                             [tcp-check [[["get" "service"] (fx/result 0 "ExternalName/")]]]
                             [http-check [[["get" "service"] (fx/result 0 "ClusterIP/None")]]]
                             [http-check [[["get" "service"] (fx/result 0 "ExternalName/")]]]]]
    (let [[result runs] (checked check budget-ms overrides)]
      (is (= [:anomalies.agent-environment-kubernetes/check-unsupported []] [(anomaly/subtype result) runs])))))

(deftest ^{:stratum 2} test-an-exec-whose-end-was-unseen-is-marked
  (is (true? (get-in (first (checked command-check budget-ms [[["exec"] lost]])) [:anomaly/data :call/may-still-run?]))))
