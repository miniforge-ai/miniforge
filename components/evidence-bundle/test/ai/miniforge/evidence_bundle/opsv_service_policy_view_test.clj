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

(def ^{:stratum 0 :private true} failed-criterion
  {:criterion/id "latency" :criterion/passed? false :criterion/reason-code :above-limit
   :criterion/observed {:sample :private} :criterion/expected {:threshold :private}})

(def ^{:stratum 0 :private true} blank-name " ")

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
    (is (= [service] (evidence/opsv-run-services bundle (list event event))))
    (is (= service (:policy-state/service view)))
    (is (= environments (:policy-state/environments view)))
    (is (= (evidence/opsv-policy-state bundle) (dissoc view :policy-state/service :policy-state/environments)))
    (is (= :verified (get-in view [:policy-state/candidates 0 :policy-candidate/status])))
    (is (= :unknown (:policy-state/current view)))
    (is (nil? (evidence/opsv-service-policy-state other-service bundle [event])))))

(deftest ^{:stratum 2} test-rejects-foreign-or-invalid-planning-provenance
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)]
    (doseq [replay [[]
                    [(assoc event :workflow/id (random-uuid))]
                    [(assoc event :opsv/evidence-bundle-id (random-uuid))]
                    [(assoc event :event/id (random-uuid))]
                    [(assoc event :opsv/experiment-pack-hash "sha256:other-pack")]
                    [(dissoc event :event/sequence-number)]]]
      (is (nil? (evidence/opsv-run-services bundle replay)) (pr-str replay))
      (is (nil? (evidence/opsv-service-policy-state service bundle replay)) (pr-str replay)))
    (is (nil? (evidence/opsv-run-services (dissoc bundle :evidence/content-hash) [event])))
    (is (nil? (evidence/opsv-service-policy-state service (dissoc bundle :evidence/content-hash) [event])))))

(deftest ^{:stratum 2} test-valid-plans-for-one-pack-cannot-disagree-on-targets
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        [first-id second-id] fixture/event-ids
        first-plan (planned first-id service)
        second-plan (assoc (planned second-id other-service) :event/sequence-number 1)
        view #(evidence/opsv-service-policy-state %1 bundle %2)
        replay [first-plan second-plan]]
    (is (some? (view service [first-plan])))
    (is (some? (view other-service [second-plan])))
    (is (nil? (evidence/opsv-run-services bundle replay)))
    (doseq [target [service other-service]]
      (is (nil? (view target replay))))))

(deftest ^{:stratum 2} test-external-lookup-refuses-malformed-arguments-and-linked-plan-shapes
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        view #(evidence/opsv-service-policy-state %1 bundle %2)]
    (is (some? (view service (list event))))
    (is (nil? (evidence/opsv-run-services bundle event)))
    (is (nil? (evidence/opsv-run-services bundle [(assoc-in event [:opsv/targets :services] service)])))
    (is (nil? (view service event)))
    (is (nil? (view :catalog [event])))
    (is (nil? (view service [(assoc-in event [:opsv/targets :services] service)])))))

(deftest ^{:stratum 2} test-service-navigation-uses-lookup-names-without-narrowing-the-run-verdict
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) other-service)
        services [:opsv/targets :services]
        shared (assoc-in event services [other-service service other-service])
        with-blank (assoc-in event services [service blank-name])
        view (evidence/opsv-service-policy-state service bundle [with-blank])]
    (is (= [service other-service] (evidence/opsv-run-services bundle [shared shared])))
    (is (= [service] (evidence/opsv-run-services bundle [with-blank])))
    (is (nil? (evidence/opsv-service-policy-state blank-name bundle [with-blank])))
    (is (= :proposed (get-in view [:policy-state/candidates 0 :policy-candidate/status])))
    (is (= [] (evidence/opsv-run-services bundle [(assoc-in event services [])])))))

(deftest ^{:stratum 2} test-multi-service-run-verdict-does-not-become-a-per-service-verdict
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        targets [service other-service]
        event (assoc-in (planned (first fixture/event-ids) service) [:opsv/targets :services] targets)]
    (doseq [target targets]
      (let [view (evidence/opsv-service-policy-state target bundle [event])]
        (is (= target (:policy-state/service view)))
        (is (= [:proposed] (mapv :policy-candidate/status (:policy-state/candidates view))))))))

(deftest ^{:stratum 2} test-replay-requires-the-sealed-workflow-range-and-supported-event-version
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        view #(evidence/opsv-service-policy-state service bundle [%])
        compatible (-> event
                       (assoc :scope/type :workflow :event/version "1.5.0" :opsv/new-optional-field true)
                       (assoc-in [:opsv/targets :optional-metadata] {:enabled? true}))]
    (is (some? (view compatible)))
    (is (= [service] (evidence/opsv-run-services bundle [compatible])))
    (is (some? (view (assoc compatible :org/id nil :auth/context nil))))
    (is (some? (evidence/opsv-service-policy-state
                service bundle [event (assoc compatible :event/id (second fixture/event-ids) :event/sequence-number 1)])))
    (is (some? (view (dissoc event :scope/type))))
    (doseq [invalid [(assoc event :event/sequence-number -1)
                     (assoc event :event/sequence-number 2)
                     (assoc event :scope/type :repo)
                     (assoc event :event/version "2.0.0")
                     (assoc event :event/version "1.five.0")]]
      (is (nil? (evidence/opsv-run-services bundle [invalid])) (pr-str invalid))
      (is (nil? (view invalid)) (pr-str invalid)))))

(deftest ^{:stratum 2} test-conflicting-replay-records-for-one-event-id-cannot-verify-a-service
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)]
    (doseq [conflicting [(assoc event :opsv/experiment-pack-hash "sha256:other-pack")
                         (dissoc event :event/sequence-number)
                         (assoc event :event/sequence-number nil)
                         (assoc event :org/id (random-uuid))
                         (assoc event :opsv/unrecognized-field nil)
                         (assoc-in event [:opsv/targets :optional-metadata] nil)
                         (assoc event :event/type :future/other)]]
      (is (nil? (evidence/opsv-service-policy-state service bundle [event conflicting])) (pr-str conflicting)))))

(deftest ^{:stratum 2} test-optional-envelope-nil-does-not-create-a-conflicting-replay-copy
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (dissoc (planned (first fixture/event-ids) service) :scope/type)
        copy (assoc event :org/id nil :agent/id nil :auth/context nil :pr/id nil :scope/type nil)
        view (evidence/opsv-service-policy-state service bundle [event])]
    (is (some? view))
    (is (= view (evidence/opsv-service-policy-state service bundle [event copy])))
    (is (= view (evidence/opsv-service-policy-state service bundle [copy event])))))

(deftest ^{:stratum 2} test-retained-plan-rejects-malformed-optional-envelope-values
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        view #(evidence/opsv-service-policy-state service bundle [%])
        cross-references {:agent/id :agent/opsv :workflow/phase :verify
                          :pr/id (random-uuid) :chain/run-id (random-uuid)
                          :event/parent-id (random-uuid) :auth/context {}}]
    (is (some? (view (merge event cross-references))))
    (doseq [[field value] [[:agent/id service] [:workflow/phase 42]
                           [:pr/id service] [:chain/run-id :chain/fake] [:repo/id false]
                           [:event/parent-id true] [:auth/context []] [:org/id service]
                           [:timestamp (:event/timestamp event)]]]
      (is (nil? (view (assoc event field value))) (pr-str field)))))

(deftest ^{:stratum 2} test-a-distinct-earlier-pack-does-not-supply-the-final-targets
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        earlier (assoc (planned (first fixture/event-ids) other-service)
                       :opsv/experiment-pack-hash "sha256:earlier-pack")
        final-plan (assoc (planned (second fixture/event-ids) service) :event/sequence-number 1)
        replay [earlier final-plan]]
    (is (= [service] (evidence/opsv-run-services bundle replay)))
    (is (some? (evidence/opsv-service-policy-state service bundle replay)))
    (is (nil? (evidence/opsv-service-policy-state other-service bundle replay)))))

(deftest ^{:stratum 2} test-two-event-ids-cannot-occupy-one-sealed-workflow-position
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        earlier (assoc (planned (second fixture/event-ids) other-service)
                       :opsv/experiment-pack-hash "sha256:earlier-pack")
        unrecognized (assoc event :event/type :future/other :event/id (random-uuid) :scope/type :workflow)
        workflow (assoc unrecognized :event/type :workflow/started)
        implicit (dissoc workflow :scope/type)
        cross-reference (assoc implicit :event/type :pr.state/changed :pr/id (random-uuid))
        view #(evidence/opsv-service-policy-state service bundle %)]
    (is (nil? (view [event earlier])))
    (is (nil? (view [event unrecognized])))
    (is (nil? (view [event implicit])))
    (is (some? (view [event cross-reference])))
    (is (some? (view [event (assoc unrecognized :event/sequence-number 1)])))
    (is (some? (view [event (assoc unrecognized :workflow/id (random-uuid))])))
    (is (some? (view [event (assoc unrecognized :scope/type :repo)])))))

(deftest ^{:stratum 2} test-retained-chain-edge-position-is-not-reinterpreted-as-chain-scoped
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        stream (events/create-event-stream {:sinks []})
        legacy (events/create-envelope stream :chain.edge/completed fixture/workflow-id (:message event))
        current (assoc legacy :event/version "2.0.0" :scope/type :chain :chain/run-id (random-uuid))
        view #(evidence/opsv-service-policy-state service bundle [event %])]
    (is (nil? (view legacy)))
    (is (nil? (view (assoc legacy :scope/type :workflow))))
    (is (nil? (view (assoc legacy :agent/id nil :event/parent-id nil))))
    (is (some? (view (assoc legacy :event/sequence-number 1))))
    (is (some? (view current)))))

(deftest ^{:stratum 2} test-sealed-run-detail-links-the-failed-candidate-without-copying-measurements
  (let [section (-> fixture/opsv-evidence
                    (assoc-in [:opsv/verification :passed?] false)
                    (assoc-in [:opsv/verification :criteria-evaluation] [failed-criterion]))
        event (planned (first fixture/event-ids) service)
        detail (evidence/opsv-service-run-detail service (fixture/published-bundle section) [event])
        run (:run detail)
        candidate (get-in detail [:service :policy-state/candidates 0])
        verification (:opsv/verification run)]
    (is (= service (get-in detail [:service :policy-state/service])))
    (is (= environments (get-in detail [:service :policy-state/environments])))
    (is (= :unknown (get-in detail [:service :policy-state/current])))
    (is (= :failed (:policy-candidate/status candidate)))
    (is (= fixture/policy-artifact-id (:artifact-id candidate)))
    (is (= (get-in section [:opsv/policy-proposals 0 :policy-hash]) (:policy-hash candidate)))
    (is (= fixture/canonical-bundle-id (:evidence-bundle/id run)))
    (is (= fixture/workflow-id (:evidence-bundle/workflow-id run)))
    (doseq [field [:opsv/experiment-pack-id :opsv/experiment-pack-hash :opsv/experiment-pack-artifact-id
                   :opsv/event-refs :opsv/artifact-refs :opsv/diff-artifact-refs :opsv/convergence-iterations]]
      (is (= (get section field) (get run field)) field))
    (is (false? (:passed? verification)))
    (is (= (get-in section [:opsv/verification :confidence]) (:confidence verification)))
    (is (= [(dissoc failed-criterion :criterion/observed :criterion/expected)] (:criteria-evaluation verification)))
    (is (not (contains? verification :caveats)))
    (is (empty? (select-keys run [:opsv/actuation :opsv/grant-refs :opsv/environment-fingerprint :opsv/policy-proposals])))
    (is (empty? (select-keys candidate [:scaling :resources])))))

(deftest ^{:stratum 2} test-run-detail-refuses-ambiguous-or-unsealed-sources-and-isolates-run-verification
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        event (planned (first fixture/event-ids) service)
        shared (update-in event [:opsv/targets :services] conj other-service)
        detail (evidence/opsv-service-run-detail service bundle [shared])]
    (is (= :verified (get-in (evidence/opsv-service-run-detail service bundle [event])
                             [:service :policy-state/candidates 0 :policy-candidate/status])))
    (is (true? (get-in detail [:run :opsv/verification :passed?])))
    (is (= :proposed (get-in detail [:service :policy-state/candidates 0 :policy-candidate/status])))
    (is (nil? (evidence/opsv-service-run-detail service bundle [event shared])))
    (is (nil? (evidence/opsv-service-run-detail other-service bundle [event])))
    (is (nil? (evidence/opsv-service-run-detail service (dissoc bundle :evidence/content-hash) [event])))))

(comment (clojure.test/run-tests 'ai.miniforge.evidence-bundle.opsv-service-policy-view-test))
