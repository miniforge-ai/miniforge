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
(ns ai.miniforge.agent-environment.authority-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} work-path "/tmp/authority-probe.txt")

(def ^{:stratum 0} provider-calls
  "Provider calls that act inside an environment or remove it."
  [:exec! :write-file! :read-file :cancel! :deprovision!])

(def ^{:stratum 0} lookup-down
  "What a grant authority that cannot answer returns."
  (anomaly/anomaly :unavailable "grant store down" {}))

(def ^{:stratum 0} single-use
  "A count ceiling of one: a recheck that consumed uses would refuse the second call."
  {:constraint/max-count 1})

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} colleague
  "Another principal of `acting`'s tenant."
  [acting]
  (assoc acting :acting/principal-id (random-uuid)))

(defn- ^{:stratum 0} acquired
  "Acquire an environment for tenant a of `w` under its usual grant; its lease."
  [w]
  (:environment/lease (fx/acquire w (:a w) (fx/request w (:a w)))))

(defn- ^{:stratum 0} stored-entry [w lease]
  (:ledger/entry (store/read-entry (:inner w) (lease/lease-key lease))))

(defn- ^{:stratum 0} revoke!
  [w grant-id]
  (swap! (:grants w) update grant-id grant/revoke :revocation/operator))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} calls [w] (select-keys @(:calls w) provider-calls))

(defn- ^{:stratum 1} work-calls
  "Exec, copy in, copy out and export through `c` as `acting` under `lease`."
  [c acting lease]
  [(env/exec! c acting lease fx/probe-command)
   (env/write-file! c acting lease work-path "text")
   (env/read-file c acting lease work-path)
   (env/persist-artifacts! c acting lease [work-path])])

(defn- ^{:stratum 1} single-use-grant!
  "Issue tenant a of `w` a provision grant with a count ceiling of one,
   recorded in `w`'s grant authority."
  [w]
  (let [acting (:a w)
        issued (grant/issue {:principal (str (:acting/principal-id acting))
                             :effect-class :effect/provision
                             :scope {:environment/tenant-id (:acting/tenant-id acting) :environment/run-id (:run-id w)}
                             :constraints single-use
                             :expires-at (:expires-at w)}
                            (:now w))]
    (swap! (:grants w) assoc (:grant/id issued) issued)
    issued))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-copied-lease-admits-nothing-for-another-principal
  (let [w (outage-world)
        lease (acquired w)
        other (colleague (:a w))
        before (calls w)]
    (testing "given another principal of the same tenant holding the lease → every call refused, no provider call"
      (doseq [result (conj (work-calls (:c w) other lease)
                           (env/readiness (:c w) other lease)
                           (env/cancel! (:c w) other lease)
                           (env/release! (:c w) other lease))]
        (is (= :anomalies.agent-environment/foreign-principal (reason result))))
      (is (= before (calls w))))
    (testing "given the principal that acquired it → its exec runs"
      (is (= 0 (:exec/exit (env/exec! (:c w) (:a w) lease fx/probe-command)))))))

(deftest ^{:stratum 2} test-a-revoked-grant-stops-work-but-not-cancel-or-release
  (let [w (outage-world)
        lease (acquired w)
        queued #(env/exec! (:c w) (:a w) lease fx/probe-command)]
    (revoke! w (:entry/grant-id (stored-entry w lease)))
    (let [before (calls w)]
      (testing "given the acquire's grant revoked → exec, copy and export refused with no provider call, a call queued before included"
        (doseq [result (conj (work-calls (:c w) (:a w) lease) (queued))]
          (is (= :anomalies.agent-environment/grant-inactive (reason result))))
        (is (= before (calls w)))))
    (testing "given the same revocation → cancel and release still run, so the work can be stopped"
      (is (= :outcome/applied (:call/outcome (env/cancel! (:c w) (:a w) lease))))
      (is (= :outcome/applied (:call/outcome (env/release! (:c w) (:a w) lease)))))))

(deftest ^{:stratum 2} test-rechecks-never-drain-a-single-use-grant
  (let [w (outage-world)
        issued (single-use-grant! w)
        lease (:environment/lease (env/acquire! (:c w) (:a w) issued (fx/request w (:a w))))]
    (is (= (:grant/id issued) (:entry/grant-id (stored-entry w lease))))
    (testing "given a grant with a count ceiling of one → every call still authorized"
      (is (= 0 (:exec/exit (env/exec! (:c w) (:a w) lease fx/probe-command))))
      (is (= 0 (:exec/exit (env/exec! (:c w) (:a w) lease fx/probe-command)))))))

(deftest ^{:stratum 2} test-an-unreadable-grant-authority-refuses-before-dispatch
  (let [w (outage-world)
        lease (acquired w)
        blind (faults/controller-over w (get-in w [:c :controller/ledger]) {:current-grant (constantly lookup-down)})
        before (calls w)
        result (env/exec! blind (:a w) lease fx/probe-command)]
    (is (= :anomalies.agent-environment/grant-unavailable (reason result)))
    (is (= :unavailable (:anomaly/type result)))
    (is (= before (calls w)))))
