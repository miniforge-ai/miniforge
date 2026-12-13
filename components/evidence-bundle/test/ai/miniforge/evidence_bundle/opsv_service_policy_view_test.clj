;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-service-policy-view-test
  (:require [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.evidence-bundle.opsv-test-fixtures :as fixture]
            [ai.miniforge.event-stream.interface :as events]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} service "catalog")

(def ^{:stratum 0 :private true} other-service "payments")

(def ^{:stratum 0 :private true} environments ["staging"])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} planned [id target]
  (let [stream (events/create-event-stream {:sinks []})
        payload (assoc (select-keys fixture/opsv-evidence [:opsv/experiment-pack-hash :opsv/risk-score])
                       :opsv/targets {:services [target] :environments environments})]
    (assoc (events/experiment-planned stream fixture/workflow-id fixture/canonical-bundle-id payload)
           :event/id id)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-linked-planning-event-scopes-the-sealed-view-without-claiming-deployment
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        view (evidence/opsv-service-policy-state service bundle [event event])]
    (is (= service (:policy-state/service view)))
    (is (= environments (:policy-state/environments view)))
    (is (= (evidence/opsv-policy-state bundle) (dissoc view :policy-state/service :policy-state/environments)))
    (is (= :verified (get-in view [:policy-state/candidates 0 :policy-candidate/status])))
    (is (= :unknown (:policy-state/current view)))
    (is (nil? (evidence/opsv-service-policy-state other-service bundle [event])))))

(deftest ^{:stratum 2} test-rejects-foreign-invalid-or-conflicting-planning-provenance
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        conflicting (planned (second fixture/event-ids) other-service)]
    (doseq [replay [[]
                    [(assoc event :workflow/id (random-uuid))]
                    [(assoc event :opsv/evidence-bundle-id (random-uuid))]
                    [(assoc event :event/id (random-uuid))]
                    [(assoc event :opsv/experiment-pack-hash "sha256:other-pack")]
                    [(dissoc event :event/sequence-number)]
                    [event conflicting]]]
      (is (nil? (evidence/opsv-service-policy-state service bundle replay)) (pr-str replay)))
    (is (nil? (evidence/opsv-service-policy-state service (dissoc bundle :evidence/content-hash) [event])))))

(deftest ^{:stratum 2} test-multi-service-run-verdict-does-not-become-a-per-service-verdict
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        targets [service other-service]
        event (assoc-in (planned (first fixture/event-ids) service) [:opsv/targets :services] targets)]
    (doseq [target targets]
      (let [view (evidence/opsv-service-policy-state target bundle [event])]
        (is (= target (:policy-state/service view)))
        (is (= [:proposed] (mapv :policy-candidate/status (:policy-state/candidates view))))))))

(comment (clojure.test/run-tests 'ai.miniforge.evidence-bundle.opsv-service-policy-view-test))
