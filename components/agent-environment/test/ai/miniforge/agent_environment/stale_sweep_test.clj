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
(ns ai.miniforge.agent-environment.stale-sweep-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} first-generation
  "The generation a key's first reservation takes."
  1)

(def ^{:stratum 0} unreachable
  "A provider's answer when it cannot be asked what a namespace holds."
  (anomaly/anomaly :unavailable "cluster unreachable" {}))

(def ^{:stratum 0} invalid-generation
  "What the fake holds for a namespace labelled generation 0, which this
   contract never writes: its generations start at 1."
  {:uid "zero-generation" :generation 0 :ready? true :files {} :cancelled? false})

(defn- ^{:stratum 0} settled-states [swept] (mapv :stale/state (:sweep/settled swept)))

(defn- ^{:stratum 0} state-of [w req] (:entry/state (ledger/entry (:inner w) (lease/request-key req))))

(defn- ^{:stratum 0} live-count [w] (count (fake/live-namespaces (:fake w))))

(defn- ^{:stratum 0} reserved!
  "A reservation for `req` whose controller stopped before provisioning."
  [w req]
  (controller/claim! (:c w) req (faults/grant-id w)))

(defn- ^{:stratum 0} provisioned-unrecorded!
  "An acquisition of `req` whose provision ran but whose outcome the ledger
   never recorded, as when the response was lost."
  [w req]
  (swap! (:faults w) assoc :writes 1)
  (fx/acquire w (:a w) req)
  (swap! (:faults w) assoc :writes nil))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cleanup-left-uncertain!
  "A key whose environment exists but whose entry was left cleanup-uncertain."
  [w req]
  (let [target {:target/namespace (lease/namespace-name req) :target/uid nil :target/generation first-generation}]
    (reserved! w req)
    (protocol/provision! (:fake w) target req)
    (controller/settle-provision! (:c w) req first-generation :state/cleanup-uncertain nil)))

(deftest ^{:stratum 1} test-a-lost-provision-response-is-adopted-without-a-replay
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (provisioned-unrecorded! w req)
    (is (= [:state/provisioned] (settled-states (env/reconcile-stale! (faults/late-controller w) (:a w)))))
    (testing "given the requester's replay → the adopted environment, with no second provision"
      (is (some? (:environment/lease (faults/reacquire w (faults/late-controller w) req))))
      (is (= 1 (:provision! @(:calls w))))
      (is (= 1 (live-count w))))))

(deftest ^{:stratum 1} test-a-reservation-nothing-was-made-for-is-released
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (reserved! w req)
    (is (= [:state/released] (settled-states (env/reconcile-stale! (faults/late-controller w) (:a w)))))
    (is (nil? (:provision! @(:calls w))))))

(deftest ^{:stratum 1} test-a-claim-still-held-is-left-to-its-owner
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (reserved! w req)
    (is (= {:sweep/settled []} (env/reconcile-stale! (:c w) (:a w))))
    (is (= :state/provisioning (state-of w req)))))

(deftest ^{:stratum 1} test-a-stale-sweep-covers-only-its-own-tenant
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (reserved! w req)
    (is (= {:sweep/settled []} (env/reconcile-stale! (faults/late-controller w) (:b w))))
    (is (= :state/provisioning (state-of w req)))))

(deftest ^{:stratum 1} test-an-entry-the-provider-cannot-answer-for-is-reported-and-left
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (reserved! w req)
    (swap! (:hooks w) assoc :observe (constantly unreachable))
    (is (= [:unavailable] (mapv (comp :anomaly/type :stale/anomaly) (:sweep/settled (env/reconcile-stale! (faults/late-controller w) (:a w))))))
    (is (= :state/provisioning (state-of w req)))))

(deftest ^{:stratum 1} test-a-namespace-with-no-valid-generation-is-never-deleted
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (reserved! w req)
    (swap! (:state (:fake w)) assoc (lease/namespace-name req) invalid-generation)
    (is (= [:state/released] (settled-states (env/reconcile-stale! (faults/late-controller w) (:a w)))))
    (is (= 1 (live-count w)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-uncertain-cleanup-is-deleted-and-released
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (cleanup-left-uncertain! w req)
    (is (= [:state/released] (settled-states (env/reconcile-stale! (:c w) (:a w)))))
    (is (zero? (live-count w)))
    (is (= :state/released (state-of w req)))))
