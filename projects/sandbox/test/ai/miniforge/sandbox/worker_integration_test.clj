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
(ns ai.miniforge.sandbox.worker-integration-test
  (:require
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [ai.miniforge.sandbox.worker-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fail-worker! [config target id error]
  (let [fail! (fn [_] (throw (java.util.concurrent.ExecutionException. error)))
        forbidden (fn [& _] (is false))
        settings (assoc config :current! fail! :resolve! (partial w/plan target) :start! forbidden :observe! forbidden)]
    (worker/acquire! settings id)))

(defn- ^{:stratum 0} delayed! [admitted {:keys [target] :as config} id events]
  (let [settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                        :start! (fn [_ _] nil) :observe! (fn [_] (is false)))]
    (is (= :failed (worker/acquire! settings id)))
    (let [request (first (events))]
      (is (= (str admitted) (get request "occurredAt")))
      (is (= (str w/epoch) (get request "recordedAt"))))))

(defn- ^{:stratum 0} recover-journal! [record! lost? {:keys [target] :as config} id events]
  (let [original @record!
        launches (atom 0)
        settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                        :start! (fn [_ _] (swap! launches inc) nil)
                        :observe! (fn [_] (is false "no handle")))
        fault (fn [& args] (when lost? (apply original args)) nil)
        run! #(worker/acquire! settings id)]
    (is (= :blocked (with-redefs-fn {record! fault} run!)))
    (is (zero? @launches))
    (is (= :failed (run!)))
    (is (= [1 2 3 4] (mapv #(get % "position") (events))))
    (is (= "failed" (get-in (events) [3 "payload" "to"])))
    (is (= :blocked (run!)))
    (is (= 1 @launches))))

(defn- ^{:stratum 0} handoff! [scenario {:keys [target fence ports] :as config} id events]
  (let [calls (atom 0)
        launched (atom [])
        locator {:tenant fx/tenant :operation-id id :target target}
        {:keys [evidence] :as provider} (checks/observe-launch scenario launched events target fence)
        checks (checks/authority scenario calls id fence (partial w/plan target))
        settings (merge config checks (dissoc provider :evidence))
        run! #(worker/acquire! settings id)]
    (is (= :blocked (worker/acquire! (dissoc settings :observe!) id)))
    (is (= :blocked (worker/acquire! (assoc settings :tenant (random-uuid)) id)))
    (is (= :blocked (worker/acquire! (assoc settings :target (random-uuid)) id)))
    (reset! calls 0)
    (let [result (run!)]
      (case scenario
        :stopped (is (= :blocked result))
        :replaced (is (not= :acquired result))
        (:new-revision :withdrawn :policy-change :plan-change :expired) (is (= :failed result))
        :lost (is (= :unconfirmed result))
        :success (is (= :acquired result))))
    (when (#{:success :lost} scenario)
      (is (= (if (= :lost scenario) 3 4) (count (events))))
      (is (= :blocked (run!)))
      (is (= :acquired (:outcome (admission/recover-acquisition! ports locator evidence)))))
    (is (not (.isLocked fence)))
    (is (= (if (#{:success :lost} scenario) 1 0) (count @launched)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-recover-the-original-admission-time
  (let [admitted (.minusSeconds w/epoch 10)]
    (w/scenario! admitted (partial delayed! admitted))))

(deftest ^{:stratum 1} test-recover-from-recording-failures-before-dispatch
  (doseq [record! [#'operation/start-create! #'operation/record-provision-allow! #'operation/begin-provision!]
          lost? [false true]]
    (w/exercise! (partial recover-journal! record! lost?))))

(defn- ^{:stratum 1} fatal! [{:keys [target fence] :as config} id events]
  (let [run! (partial fail-worker! config target id)]
    (is (thrown-with-msg? AssertionError #"worker" (run! (AssertionError. "worker"))))
    (let [result (run! (InterruptedException.))
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (= :unconfirmed result)))
    (is (= :unconfirmed (run! (java.io.IOException. "private"))))
    (is (not (.isLocked fence)))
    (is (= 1 (count (events))))))

(deftest ^{:stratum 1} test-confirm-the-intent-before-provider-handoff
  (doseq [scenario [:stopped :replaced :new-revision :withdrawn :policy-change :plan-change :expired :lost :success]]
    (w/exercise! (partial handoff! scenario))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-preserve-fatal-worker-failures
  (w/exercise! fatal!))

(comment (test-recover-the-original-admission-time))
