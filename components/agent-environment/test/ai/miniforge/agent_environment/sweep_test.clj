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
(ns ai.miniforge.agent-environment.sweep-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults :refer [outage-world]]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nothing-found {:sweep/orphans [] :sweep/unobserved []})

(def ^{:stratum 0} stale-generation
  "The generation the paused owner reserved, and submits after the key moved on."
  1)

(def ^{:stratum 0} generation-after-the-rival
  "The next generation once the rival's generation 2 is released."
  3)

(def ^{:stratum 0} unobservable
  "A provider's answer when it cannot be asked what a namespace holds."
  (anomaly/anomaly :unavailable "cluster unreachable" {}))

(def ^{:stratum 0} unconfirmed-delete
  "A provider's answer to a delete it accepted but has not confirmed."
  {:deprovision/steps [{:step/name :step/namespace-deleted :step/outcome :outcome/uncertain}]})

(def ^{:stratum 0} invalid-generation
  "What the fake holds for a namespace labelled generation 0, which this
   contract never writes: its generations start at 1."
  {:uid "zero-generation" :generation 0 :ready? true :files {} :cancelled? false})

(defn- ^{:stratum 0} reason [result] (anomaly/subtype result))

(defn- ^{:stratum 0} live-count [w] (count (fake/live-namespaces (:fake w))))

(defn- ^{:stratum 0} orphan-outcomes [swept] (mapv (juxt :orphan/generation :orphan/outcome) (:sweep/orphans swept)))

(defn- ^{:stratum 0} rival-took-and-released!
  "As a rival controller past the owner's claim: reconcile `req`, provision
   its next generation, and release it."
  [w req]
  (swap! (:hooks w) dissoc :provision!)
  (let [late (faults/late-controller w)
        taken (:environment/lease (faults/reacquire w late req))]
    (env/release! late (:a w) taken)
    nil))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} left-an-orphan!
  "The owner of `req` passes its dispatch check and pauses; a rival takes
   the key past its claim and releases it; then the owner's provision lands
   under its old generation, which no entry owns."
  [w req]
  (swap! (:hooks w) assoc :provision! (partial rival-took-and-released! w req))
  (fx/acquire w (:a w) req))

(deftest ^{:stratum 1} test-a-sweep-keeps-every-environment-an-entry-owns
  (let [w (outage-world)
        cancelled (:environment/lease (fx/acquire w (:a w) (fx/request w (:a w))))]
    (fx/acquire w (:a w) (fx/request w (:a w)))
    (env/cancel! (:c w) (:a w) cancelled)
    (is (= nothing-found (env/sweep-orphans! (:c w) (:a w))))
    (is (= 2 (live-count w)))))

(deftest ^{:stratum 1} test-a-namespace-with-no-valid-generation-is-never-swept
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (env/release! (:c w) (:a w) (:environment/lease (fx/acquire w (:a w) req)))
    (swap! (:state (:fake w)) assoc (lease/namespace-name req) invalid-generation)
    (is (= nothing-found (env/sweep-orphans! (:c w) (:a w))))
    (is (= 1 (live-count w)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-late-submit-after-the-key-moved-on-is-swept
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (is (= :anomalies.agent-environment/claim-lost (reason (left-an-orphan! w req))))
    (is (= 1 (live-count w)))
    (is (= [[stale-generation :outcome/applied]] (orphan-outcomes (env/sweep-orphans! (:c w) (:a w)))))
    (is (zero? (live-count w)))
    (is (= [:outcome/applied] (fx/outcomes w :environment/sweep)))
    (is (every? #(m/validate schema/Receipt %) (faults/receipts-of w :environment/sweep)))
    (testing "given a second sweep → nothing left to delete"
      (is (= nothing-found (env/sweep-orphans! (:c w) (:a w)))))
    (testing "given the key acquired again → its next generation provisions"
      (is (= generation-after-the-rival (get-in (fx/acquire w (:a w) req) [:environment/lease :lease/generation]))))))

(deftest ^{:stratum 2} test-a-sweep-covers-only-its-own-tenant
  (let [w (outage-world)]
    (left-an-orphan! w (fx/request w (:a w)))
    (is (= nothing-found (env/sweep-orphans! (:c w) (:b w))))
    (is (= 1 (live-count w)))))

(deftest ^{:stratum 2} test-a-namespace-the-provider-cannot-observe-is-reported
  (let [w (outage-world)
        req (fx/request w (:a w))]
    (left-an-orphan! w req)
    (swap! (:hooks w) assoc :observe (constantly unobservable))
    (is (= {:sweep/orphans [] :sweep/unobserved [(lease/namespace-name req)]} (env/sweep-orphans! (:c w) (:a w))))
    (is (= 1 (live-count w)))))

(deftest ^{:stratum 2} test-an-unconfirmed-orphan-delete-is-uncertain-and-retried
  (let [w (outage-world)]
    (left-an-orphan! w (fx/request w (:a w)))
    (swap! (:hooks w) assoc :deprovision! (constantly unconfirmed-delete))
    (is (= [[stale-generation :outcome/uncertain]] (orphan-outcomes (env/sweep-orphans! (:c w) (:a w)))))
    (swap! (:hooks w) dissoc :deprovision!)
    (testing "given the next sweep → the delete is sent again and confirmed"
      (is (= [[stale-generation :outcome/applied]] (orphan-outcomes (env/sweep-orphans! (:c w) (:a w)))))
      (is (zero? (live-count w))))))
