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
(ns ai.miniforge.job-run.transition-test
  "Each machine allows exactly the transitions `transitions` restates by
   hand; a refusal names the transition. Admission, runs and events are
   checked at the interface, and a recorded event moves the revision and history."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-run.model :as model]
   [ai.miniforge.job-run.refusal :as refusal]
   [ai.miniforge.job-run.transition :as transition]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} transitions
  "The bundled model's edges, restated so a change to the model fails here."
  {:execution   {:admitted #{:running :failed :cancelled} :running #{:completed :failed :cancelled}}
   :environment {:none #{:acquiring} :acquiring #{:ready :releasing :released :uncertain}
                 :ready #{:releasing} :releasing #{:released :uncertain} :uncertain #{:releasing}}
   :domain      {:none #{:candidate} :candidate #{:validated :rejected} :validated #{:accepted :rejected}
                 :accepted #{:published}}
   :delivery    {:none #{:pending} :pending #{:delivered :failed} :failed #{:pending}}
   :control     {:queued #{:applied :refused} :applied #{:verified}}})

(defn ^{:stratum 0} moved-state
  "The state `dimension`, or a cancel control, reaches from `from` on an
   event entering `to`, invariants aside; or the refusal."
  [dimension from to]
  (let [control? (= :control dimension)
        control-id (get-in f/controls [:cancel :event/control-id])
        path (if control? [:run/controls control-id] [:run/dimensions dimension])
        instance (cond-> {:state from :entered-at {from f/t0}} control? (assoc :kind :cancel))
        event (cond-> (f/event dimension to) control? (assoc :event/control-id control-id))
        run (transition/transition (assoc model/model :invariants [])
                                   (assoc-in (job-run/admit f/admission) path instance) event)]
    (if (anomaly/anomaly? run) run (get-in run (conj path :state)))))

(deftest ^{:stratum 0} test-admission
  (testing "given an admission → each dimension in its initial state, revision 0, no controls"
    (let [run (job-run/admit f/admission)]
      (is (= {:execution :admitted :environment :none :domain :none :delivery :none}
             (update-vals (:run/dimensions run) :state)))
      (is (= [0 0 {}] [(:run/revision run) (:run/attempt run) (:run/controls run)]))))
  (testing "given an admission naming a tenant or missing its policy revision → invalid"
    (doseq [bad [(assoc f/admission :run/tenant "tenant-a") (dissoc f/admission :run/policy-revision)]]
      (is (= :invalid-input (:anomaly/type (job-run/admit bad))))))
  (testing "given the exported Admission schema → it accepts what admit accepts and refuses what it refuses"
    (is (m/validate job-run/Admission f/admission))
    (is (not-any? #(m/validate job-run/Admission %) [{} (assoc f/admission :run/tenant "tenant-a") (dissoc f/admission :run/policy-revision)]))))

(deftest ^{:stratum 0} test-events-are-checked
  (testing "given an event whose fields do not fit what it enters → invalid"
    (doseq [bad [(f/event :domain :candidate) (f/event :execution :running :event/candidate-hash f/digest)
                 (f/event :control :applied) (dissoc (f/queue :cancel) :event/kind)
                 (f/control :cancel :applied :event/decision :approve) (f/event :tenant :running)
                 (dissoc (f/queue :approve) :event/decision) (f/queue :cancel :event/decision :approve)
                 (f/event :execution :running :event/at "2026-12-11T09:00:00Z")]]
      (is (= :invalid-input (:anomaly/type (job-run/transition (job-run/admit f/admission) bad))) (pr-str bad))))
  (testing "given a run missing its revision, in a state its dimension lacks, or with a control not queued → invalid"
    (doseq [bad [(dissoc (job-run/admit f/admission) :run/revision)
                 (assoc-in (job-run/admit f/admission) [:run/dimensions :execution :state] :queued)
                 (assoc-in (f/run-through [(f/queue :approve)])
                           [:run/controls (get-in f/controls [:approve :event/control-id]) :entered-at] {})]]
      (is (= :invalid-input (:anomaly/type (job-run/transition bad (f/queue :cancel)))))))
  (testing "given a dimension without the time it entered its current state → invalid, naming it"
    (let [refused (job-run/transition (update-in (f/run-through [(f/event :execution :running)])
                                                 [:run/dimensions :execution :entered-at] dissoc :running)
                                      (f/queue :cancel))]
      (is (= :invalid-input (:anomaly/type refused)))
      (is (str/includes? (pr-str (:anomaly/data refused)) (refusal/t :schema.job-run/state-entered)))))
  (testing "given an approval control without its decision, or a cancel with one → invalid, naming the mismatch"
    (let [{:keys [approve cancel]} (update-vals f/controls :event/control-id)
          approval (update-in (f/run-through [(f/queue :approve)]) [:run/controls approve] dissoc :decision)
          cancelled (assoc-in (f/run-through [(f/queue :cancel)]) [:run/controls cancel :decision] :approve)]
      (doseq [[run event] [[approval (f/control :approve :applied)] [cancelled (f/control :cancel :refused)]]]
        (let [refused (job-run/transition run event)]
          (is (= :invalid-input (:anomaly/type refused)))
          (is (str/includes? (pr-str (:anomaly/data refused)) (refusal/t :schema.job-run/control-decision)))))))
  (testing "given the exported Event schema → it refuses events transition refuses and accepts fitting ones"
    (is (not-any? #(m/validate job-run/Event %) [(f/event :domain :candidate) (f/event :control :applied) (f/event :tenant :running)]))
    (is (every? #(m/validate job-run/Event %) [f/candidate (f/queue :cancel) (f/event :execution :running)]))))

(deftest ^{:stratum 0} test-controls-are-addressed-by-id
  (let [queued (f/run-through [(f/queue :cancel)])]
    (testing "given a control the run lacks → not found"
      (is (= :anomalies.job-run/unknown-control
             (anomaly/subtype (job-run/transition queued (f/control :approve :applied))))))
    (testing "given a control id queued twice → refused"
      (is (= :anomalies.job-run/transition-refused (anomaly/subtype (job-run/transition queued (f/queue :cancel))))))))

(deftest ^{:stratum 0} test-recorded-events
  (testing "given a start and a candidate → revision 2, one attempt, the candidate's hash kept"
    (let [run (f/run-through [(f/event :execution :running) f/candidate])]
      (is (= [2 1 f/digest] [(:run/revision run) (:run/attempt run) (:run/candidate-hash run)]))))
  (testing "given other events → another history hash"
    (let [hash-of (comp :run/history-hash f/run-through)]
      (is (= 3 (count (set (map hash-of [[] [(f/event :execution :running)] [(f/event :execution :failed)]])))))))
  (testing "given *print-namespace-maps* bound true or false → the same admission and replayed history hashes"
    (let [hashes #(binding [*print-namespace-maps* %]
                    (mapv :run/history-hash [(job-run/admit f/admission) (f/run-through (:published f/paths))]))]
      (is (= (hashes true) (hashes false)))))
  (testing "given each event of a path → next-history-hash gives the hash transition records"
    (let [runs (reductions job-run/transition (job-run/admit f/admission) (:published f/paths))]
      (is (= (map :run/history-hash (rest runs))
             (map job-run/next-history-hash (map :run/history-hash runs) (:published f/paths)))))))

(deftest ^{:stratum 0} test-a-model-fault-reaches-the-caller
  (testing "given a model that did not load → admitting and moving a run return its :fault"
    (let [fault (model/compile-model (assoc-in model/definition [:dimensions :domain :fsm/initial] :draft))]
      (is (= [:fault :fault] (map :anomaly/type [(transition/admit fault f/admission)
                                                 (transition/transition fault (job-run/admit f/admission)
                                                                        (f/event :execution :running))]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-every-transition
  (doseq [[dimension states] contract/run-states
          from states
          to states
          :let [allowed? (contains? (get-in transitions [dimension from]) to)
                reached (moved-state dimension from to)]]
    (testing (str "given " dimension " in " from " → " to (if allowed? " is taken" " is refused"))
      (if allowed?
        (is (= to reached))
        (is (= [:anomalies.job-run/transition-refused from]
               [(anomaly/subtype reached) (get-in reached [:anomaly/data :from])]))))))
