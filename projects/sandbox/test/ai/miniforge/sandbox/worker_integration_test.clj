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
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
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
        pending? (#{:lost :crash-after} scenario)
        launched (atom [])
        locator {:tenant fx/tenant :operation-id id :target target}
        {:keys [evidence] :as provider} (checks/observe-launch scenario launched events target fence)
        checks (checks/authority scenario calls id fence (partial w/plan target))
        settings (merge config checks (dissoc provider :evidence))
        run! #(worker/acquire! settings id)]
    (is (= :blocked (worker/acquire! (dissoc settings :observe!) id)))
    (is (= :blocked (worker/acquire! (assoc settings :tenant (random-uuid)) id)))
    (is (= :blocked (worker/acquire! (assoc settings :target (random-uuid)) id)))
    (when (= :success scenario)
      (is (= :blocked (grant/with-admission! (:directory ports) [id] run!)))
      (doseq [kind [:sandbox/root :sandbox/worker]]
        (is (= store/absent (store/read-entry (:ledger ports) [kind id]))))
      (is (empty? @launched)))
    (reset! calls 0)
    (let [prepare! admission/prepare-provision!
          compete! (fn [ports live worker]
                     (let [ready (prepare! ports live worker)]
                       (is (= id (:operation-id ready)))
                       (is (= :unauthorized (:anomaly/type (prepare! ports live nil))))
                       (checks/legacy! config id)
                       ready))
          result (case scenario
                   :replaced (with-redefs [admission/prepare-provision! compete!] (run!))
                   :crash-after (checks/crash! true run!)
                   (run!))]
      (case scenario
        :stopped (is (= :blocked result))
        :replaced (do
                    (is (not= :acquired result))
                    (checks/legacy! config id)
                    (is (= 2 (count (events))))
                    (is (= "admitted" (:state ((:snapshot! config) id)))))
        (:new-revision :withdrawn :policy-change :plan-change :expired) (is (= :failed result))
        (:lost :crash-after) (is (= :unconfirmed result))
        :success (is (= :acquired result))))
    (when (or pending? (= :success scenario))
      (is (= (if pending? 3 4) (count (events))))
      (is (= :blocked (run!)))
      (when pending?
        (let [tx (effect/read-record (str (:directory ports) "/effects") id)
              probe! (fn [grant proposal] (is (= grant (:effect/grant-id tx))) (evidence proposal))
              recovery (assoc config :probe! probe!)]
          (is (= (if (= :lost scenario) :unknown-outcome :committing) (:effect/state tx)))
          (is (= :unconfirmed (worker/recover! (assoc config :probe! (constantly nil)) id)))
          (is (= tx (effect/read-record (str (:directory ports) "/effects") id)))
          (is (= 3 (count (events))))
          (is (= :acquired (worker/recover! recovery id)))
          (is (= :acquired (worker/recover! recovery id)))
          (is (= [1 2 3 4] (mapv #(get % "position") (events))))
          (is (= "seeding" (get-in (events) [3 "payload" "to"])))))
      (is (= :acquired (:outcome (admission/recover-acquisition! ports locator evidence)))))
    (is (not (.isLocked fence)))
    (is (= (if (or pending? (= :success scenario)) 1 0) (count @launched)))
    (when (= :replaced scenario)
      (is (= :unconfirmed (run!)))
      (is (= 1 (count @launched))))))

(defn- ^{:stratum 0} transition-failure! [lost? {:keys [target] :as config} id events]
  (let [original operation/begin-provision!
        fault (fn [& args] (when lost? (apply original args)) nil)
        forbidden (fn [& _] (is false "no submission"))
        settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                        :start! forbidden :observe! forbidden :probe! forbidden)]
    (with-redefs [operation/begin-provision! fault]
      (is (= (if lost? :failed :unconfirmed) (worker/acquire! settings id))))
    (is (= :failed (worker/recover! settings id)))
    (is (= :blocked (worker/acquire! settings id)))
    (is (= "failed" (get-in (events) [3 "payload" "to"])))))

(defn- ^{:stratum 0} late-failure! [phase error {:keys [ports target fence] :as config} id _]
  (let [calls (atom 0)
        fail! (fn [& _]
                (when (= :bare error)
                  (.interrupt (Thread/currentThread))
                  (throw (InterruptedException.)))
                (throw (java.util.concurrent.ExecutionException. error)))
        context! (fn [_] (if (= phase (swap! calls inc)) (fail!) fx/context))
        launch! (fn [_ _] (if (= phase :start) (fail!) :handle))
        observe! (fn [_] (when (= phase :observe) (fail!)))
        settings (assoc config :current! context! :resolve! (partial w/plan target)
                        :start! launch! :observe! observe! :probe! fail!)
        run! (if (= phase :probe) #(worker/recover! settings id) #(worker/acquire! settings id))]
    (when (= phase :probe) (is (= :unconfirmed (worker/acquire! settings id))))
    (if (instance? Error error)
      (is (thrown-with-msg? AssertionError #"late" (run!)))
      (let [result (run!)
            interrupted? (Thread/interrupted)]
        (is interrupted?)
        (is (= :unconfirmed result))))
    (when (and (= :bare error) (#{:start :observe} phase))
      (is (= :unknown-outcome (:effect/state (effect/read-record (str (:directory ports) "/effects") id)))))
    (is (not (.isLocked fence)))))

(defn- ^{:stratum 0} crash! [{:keys [ports target] :as config} id events]
  (let [forbidden (fn [& _] (is false "no provider call"))
        settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                        :start! forbidden :observe! forbidden :probe! forbidden)]
    (is (= :unconfirmed (checks/crash! false #(worker/acquire! settings id))))
    (is (= :committing (:effect/state (effect/read-record (str (:directory ports) "/effects") id))))
    (is (= 2 (count (events))))
    (is (= :unconfirmed (worker/recover! (assoc-in settings [:journal :expected] (:expected ports)) id)))
    (is (= :failed (worker/recover! settings id)))
    (is (= :failed (worker/recover! settings id)))
    (is (= "failed" (get-in (events) [3 "payload" "to"])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-unwind-before-propagating-callback-failures
  (w/exercise! crash!)
  (doseq [phase [2 3 :start :observe :probe]
          error [(AssertionError. "late") (InterruptedException.) :bare]]
    (w/exercise! (partial late-failure! phase error))))

(deftest ^{:stratum 1} test-recover-the-original-admission-time
  (let [admitted (.minusSeconds w/epoch 10)]
    (w/scenario! admitted (partial delayed! admitted))))

(deftest ^{:stratum 1} test-recover-from-recording-failures-before-dispatch
  (doseq [lost? [false true]] (w/exercise! (partial transition-failure! lost?)))
  (doseq [record! [#'operation/start-create! #'operation/record-provision-allow!]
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
  (doseq [scenario [:stopped :replaced :new-revision :withdrawn :policy-change :plan-change :expired :lost :crash-after :success]]
    (w/exercise! (partial handoff! scenario))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-preserve-fatal-worker-failures
  (w/exercise! fatal!))

(comment (test-recover-the-original-admission-time))
