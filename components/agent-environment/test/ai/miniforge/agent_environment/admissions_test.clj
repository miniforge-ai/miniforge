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
(ns ai.miniforge.agent-environment.admissions-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} file-path
  "A file the tests write into an environment and copy out."
  "/work/out.txt")

(def ^{:stratum 0} missing-path
  "A path no test writes, so copying it out fails."
  "/work/missing.txt")

(def ^{:stratum 0} ledger-down :anomalies.agent-environment/ledger-unavailable)

(def ^{:stratum 0} unseen-exec
  "A provider's answer when its client gave up on an exec that may have started."
  (anomaly/anomaly :timeout "exec deadline passed" {:call/may-still-run? true}))

(def ^{:stratum 0} unseen-read
  "A provider's answer when its client gave up on a read that may have started."
  (anomaly/anomaly :timeout "read deadline passed" {:call/may-still-run? true}))

(def ^{:stratum 0} unconfirmed-stop
  "A provider's answer to a stop it could not confirm."
  {:cancel/steps [(receipt/step :step/workload-stopped :outcome/uncertain)]})

(def ^{:stratum 0} failed-exec
  "What a provider answers for an exec that failed in the environment."
  (anomaly/anomaly :fault "exec failed" {}))

(def ^{:stratum 0} refused-exec
  "What a provider answers for an exec it refuses."
  (anomaly/anomaly :conflict "exec refused" {}))

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} acquired
  [w]
  (:environment/lease (fx/acquire w (:a w) (fx/request w (:a w)))))

(defn- ^{:stratum 0} stored
  "`lease`'s entry as `w`'s ledger holds it."
  [w lease]
  (:ledger/entry (store/read-entry (:inner w) (lease/lease-key lease))))

(defn- ^{:stratum 0} ended-under!
  "End every call `lease`'s entry shows in flight, as each call returning would."
  [w lease]
  (let [k (lease/lease-key lease)
        {:ledger/keys [entry revision]} (store/read-entry (:inner w) k)]
    (store/write-entry! (:inner w) k revision (dissoc entry :entry/admissions))))

(defn- ^{:stratum 0} marked-under!
  "Mark every call `lease`'s entry shows in flight as returned with its end
   unseen, as each call timing out would."
  [w lease]
  (let [k (lease/lease-key lease)
        {:ledger/keys [entry revision]} (store/read-entry (:inner w) k)
        marked (update-vals (:entry/admissions entry) #(assoc % :admission/end-unseen? true))]
    (store/write-entry! (:inner w) k revision (assoc entry :entry/admissions marked))))

(defn- ^{:stratum 0} nth-call-answers
  "A provider hook that answers its `n`th call with `answer` and lets the
   provider answer every other."
  [n answer]
  (let [calls (atom 0)]
    (fn [] (when (= n (swap! calls inc)) answer))))

(defn- ^{:stratum 0} once-then
  "Clear the `op` hook, then run `f`; nil, so the provider still answers."
  [w op f]
  (swap! (:hooks w) dissoc op)
  (f)
  nil)

(defn- ^{:stratum 0} cancelled-into!
  "Cancel `lease`, keep the result in `cancelled`, and leave `w`'s ledger readable."
  [w lease cancelled]
  (reset! cancelled (env/cancel! (:c w) (:a w) lease))
  (swap! (:faults w) assoc :reads? true))

(defn- ^{:stratum 0} provider-calls [w] (select-keys @(:calls w) [:exec! :write-file! :read-file]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} during!
  "Run `f` inside the provider's next `op` call, before it answers."
  [w op f]
  (swap! (:hooks w) assoc op (partial once-then w op f)))

(defn- ^{:stratum 1} marking-on-next-read!
  "As a stop that returned before the calls in flight timed out: they are
   marked as their end unseen just before the cancel next reads the ledger."
  [w lease]
  (swap! (:faults w) assoc :before-read (partial marked-under! w lease)))

(defn- ^{:stratum 1} stopped-ending-calls!
  "As a provider stop that ends every running call would, then leave `w`'s
   ledger readable or not."
  [w lease reads?]
  (ended-under! w lease)
  (swap! (:faults w) assoc :reads? reads?))

(defn- ^{:stratum 1} in-flight
  "The operations of the calls `lease`'s entry shows in flight."
  [w lease]
  (mapv :admission/operation (vals (:entry/admissions (stored w lease)))))

(deftest ^{:stratum 1} test-a-call-the-ledger-cannot-record-reaches-no-provider
  (let [w (outage-world)
        lease (acquired w)]
    (swap! (:faults w) assoc :writes 0)
    (is (= ledger-down (reason (env/exec! (:c w) (:a w) lease fx/probe-command))))
    (is (= ledger-down (reason (env/write-file! (:c w) (:a w) lease file-path "contents"))))
    (is (= ledger-down (reason (env/read-file (:c w) (:a w) lease file-path))))
    (is (= ledger-down (reason (env/persist-artifacts! (:c w) (:a w) lease [file-path]))))
    (is (= {} (provider-calls w)))))

(deftest ^{:stratum 1} test-a-failed-calls-receipt-says-the-ledger-did-not-record-its-end
  (doseq [[label operation hooks call outcome]
          [["an exec" :environment/exec {:exec! (constantly failed-exec)}
            #(env/exec! (:c %1) (:a %1) %2 fx/probe-command) :outcome/failed]
           ["an exec refused by the provider" :environment/exec {:exec! (constantly refused-exec)}
            #(env/exec! (:c %1) (:a %1) %2 fx/probe-command) :outcome/refused]
           ["an exec whose end was unseen" :environment/exec {:exec! (constantly unseen-exec)}
            #(env/exec! (:c %1) (:a %1) %2 fx/probe-command) :outcome/failed]
           ["a write" :environment/copy {:write-file! (constantly failed-exec)}
            #(env/write-file! (:c %1) (:a %1) %2 file-path "contents") :outcome/failed]
           ["a read" :environment/copy {}
            #(env/read-file (:c %1) (:a %1) %2 missing-path) :outcome/failed]
           ["a persist" :environment/persist-artifacts {}
            #(env/persist-artifacts! (:c %1) (:a %1) %2 [missing-path]) :outcome/failed]]]
    (testing (str "given " label " that failed, and a ledger that refuses only the write after it → the same "
                  "result, outcome and reason as when it is recorded, with one uncertain step more")
      (let [[recorded unrecorded]
            (for [writes [nil 1]]
              (let [w (outage-world)
                    lease (acquired w)]
                (reset! (:hooks w) hooks)
                (swap! (:faults w) assoc :writes writes)
                (let [result (call w lease)
                      receipt (peek (faults/receipts-of w operation))]
                  (is (m/validate env/Receipt receipt))
                  [(dissoc result :anomaly/at) (select-keys receipt [:receipt/outcome :receipt/reason :receipt/steps])])))]
        (is (= outcome (:receipt/outcome (second recorded))))
        (is (= (update-in recorded [1 :receipt/steps] conj (receipt/step :step/call-end-recorded :outcome/uncertain))
               unrecorded))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-cancel-confirms-only-what-it-reads
  (doseq [[reads? outcome] [[true :outcome/applied] [false :outcome/uncertain]]]
    (testing (str "given the provider's stop ended a running exec, the entry readable: " reads? " → " outcome)
      (let [w (outage-world)
            lease (acquired w)
            cancelled (atom nil)]
        (during! w :cancel! (partial stopped-ending-calls! w lease reads?))
        (during! w :exec! (partial cancelled-into! w lease cancelled))
        (env/exec! (:c w) (:a w) lease fx/probe-command)
        (is (= outcome (:call/outcome @cancelled)))))))

(deftest ^{:stratum 2} test-a-cancel-does-not-wait-on-calls-it-still-admits
  (let [w (outage-world)
        lease (acquired w)
        cancelled (atom nil)]
    (env/write-file! (:c w) (:a w) lease file-path "contents")
    (during! w :read-file (partial cancelled-into! w lease cancelled))
    (is (vector? (env/persist-artifacts! (:c w) (:a w) lease [file-path])))
    (is (= :outcome/applied (:call/outcome @cancelled)))
    (is (not (contains? (stored w lease) :entry/admissions)))))

(deftest ^{:stratum 2} test-a-cancel-that-lands-first-refuses-the-call
  (let [w (outage-world)
        lease (acquired w)
        rival (faults/controller-over w (:inner w))]
    (swap! (:faults w) assoc :before-write #(env/cancel! rival (:a w) lease))
    (is (= :anomalies.agent-environment/environment-cancelled (reason (env/exec! (:c w) (:a w) lease fx/probe-command))))
    (is (= {} (provider-calls w)))
    (is (= [] (in-flight w lease)))))

(deftest ^{:stratum 2} test-a-call-the-ledger-cannot-clear-stays-in-flight
  (let [w (outage-world)
        lease (acquired w)]
    (swap! (:faults w) assoc :writes 1)
    (is (= ledger-down (reason (env/exec! (:c w) (:a w) lease fx/probe-command))))
    (swap! (:faults w) assoc :writes nil)
    (is (= {:exec! 1} (provider-calls w)))
    (is (= [[:outcome/applied ledger-down]]
           (mapv (juxt :receipt/outcome :receipt/reason) (faults/receipts-of w :environment/exec))))
    (is (= [:environment/exec] (in-flight w lease)))
    (testing "given a cancel → uncertain, since that call may still run"
      (is (= :outcome/uncertain (:call/outcome (env/cancel! (:c w) (:a w) lease)))))
    (testing "given a verified release → the call ended with the environment"
      (is (= :outcome/applied (:call/outcome (env/release! (:c w) (:a w) lease))))
      (is (= [] (in-flight w lease))))))

(deftest ^{:stratum 2} test-a-failed-call-keeps-its-failure-when-the-ledger-cannot-clear-it
  (let [w (outage-world)
        lease (acquired w)]
    (swap! (:hooks w) assoc :exec! (constantly failed-exec))
    (swap! (:faults w) assoc :writes 1)
    (is (= failed-exec (env/exec! (:c w) (:a w) lease fx/probe-command)))
    (testing "given a persist of a path the environment lacks → its own failure, not the ledger's"
      (swap! (:faults w) assoc :writes 1)
      (is (= :not-found (:anomaly/type (env/persist-artifacts! (:c w) (:a w) lease [missing-path])))))
    (is (= #{:environment/exec :environment/persist-artifacts} (set (in-flight w lease))))))

(deftest ^{:stratum 2} test-a-call-admitted-just-before-expiry-runs-and-clears
  (let [w (outage-world)
        lease (acquired w)
        clock (atom (Instant/now))
        c (faults/restarted w #(deref clock))]
    (swap! (:faults w) assoc :before-write #(reset! clock (.plusSeconds ^Instant (:expires-at w) 1)))
    (env/exec! c (:a w) lease fx/probe-command)
    (is (= {:exec! 1} (provider-calls w)))
    (is (= [] (in-flight w lease)))))

(deftest ^{:stratum 2} test-a-cancel-while-a-call-runs-is-uncertain-until-it-ends
  (let [w (outage-world)
        lease (acquired w)
        cancelled (atom nil)]
    (during! w :exec! (partial cancelled-into! w lease cancelled))
    (env/exec! (:c w) (:a w) lease fx/probe-command)
    (is (= :outcome/uncertain (:call/outcome @cancelled)))
    (is (= [:step/admitted-calls-ended :outcome/uncertain]
           ((juxt :step/name :step/outcome) (peek (:receipt/steps (first (faults/receipts-of w :environment/cancel)))))))
    (testing "given the call ended → a retried cancel confirms the stop"
      (is (= [] (in-flight w lease)))
      (is (= :outcome/applied (:call/outcome (env/cancel! (:c w) (:a w) lease)))))))

(deftest ^{:stratum 2} test-a-call-whose-end-was-unseen-stays-in-flight-until-a-confirmed-stop
  (let [w (outage-world)
        lease (acquired w)]
    (swap! (:hooks w) assoc :exec! (constantly unseen-exec))
    (is (= unseen-exec (env/exec! (:c w) (:a w) lease fx/probe-command)))
    (is (= [:environment/exec] (in-flight w lease)))
    (testing "given a stop the provider cannot confirm → uncertain, the call still in flight"
      (swap! (:hooks w) assoc :cancel! (constantly unconfirmed-stop))
      (is (= :outcome/uncertain (:call/outcome (env/cancel! (:c w) (:a w) lease))))
      (is (= [:environment/exec] (in-flight w lease))))
    (testing "given a confirmed stop → applied, and the call ended with it"
      (swap! (:hooks w) dissoc :cancel!)
      (is (= :outcome/applied (:call/outcome (env/cancel! (:c w) (:a w) lease))))
      (is (= [] (in-flight w lease))))))

(deftest ^{:stratum 2} test-a-persist-whose-read-may-still-run-stays-in-flight
  (testing "given its only path's read marked → that failure, the persist still in flight"
    (let [w (outage-world)
          lease (acquired w)]
      (swap! (:hooks w) assoc :read-file (constantly unseen-read))
      (is (= unseen-read (env/persist-artifacts! (:c w) (:a w) lease [file-path])))
      (is (= [:environment/persist-artifacts] (in-flight w lease)))))
  (testing "given a marked read behind an ordinary failure → the first failure, the persist still in flight"
    (let [w (outage-world)
          lease (acquired w)]
      (swap! (:hooks w) assoc :read-file (nth-call-answers 2 unseen-read))
      (is (= :not-found (:anomaly/type (env/persist-artifacts! (:c w) (:a w) lease [missing-path file-path]))))
      (is (= [:environment/persist-artifacts] (in-flight w lease)))))
  (testing "given only that persist in flight and a confirmed stop → the cancel applied, the persist ended"
    (let [w (outage-world)
          lease (acquired w)]
      (swap! (:hooks w) assoc :read-file (constantly unseen-read))
      (env/persist-artifacts! (:c w) (:a w) lease [file-path])
      (is (= :outcome/applied (:call/outcome (env/cancel! (:c w) (:a w) lease))))
      (is (= [] (in-flight w lease))))))

(deftest ^{:stratum 2} test-a-call-marked-only-after-the-stop-keeps-the-cancel-uncertain
  (let [w (outage-world)
        lease (acquired w)
        cancelled (atom nil)]
    (during! w :cancel! (partial marking-on-next-read! w lease))
    (during! w :exec! (partial cancelled-into! w lease cancelled))
    (env/exec! (:c w) (:a w) lease fx/probe-command)
    (is (= :outcome/uncertain (:call/outcome @cancelled)))))
