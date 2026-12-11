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
(ns ai.miniforge.job-run.property-test
  "Seeded random walks over every event, allowed or not, from an admitted, a
   validated and an accepted run reach every state and no run that breaks an
   invariant, as restated here by hand. Every run they reach is a `Run` and
   projects onto a `Job`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-run.schema :as schema]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m])
  (:import
   [java.util Random]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} walks 300)

(def ^{:stratum 0} steps-per-walk 80)

(def ^{:stratum 0} seed 2508)

(def ^{:stratum 0} took-effect #{:applied :verified})

(def ^{:stratum 0} job? (m/validator contract/Job))

(def ^{:stratum 0} run? (m/validator schema/Run))

(def ^{:stratum 0} events
  "An event entering each state of each dimension and of each fixture control."
  (vec (concat (for [[dimension states] (dissoc contract/run-states :control) to states]
                 (cond-> (f/event dimension to) (= :candidate to) (assoc :event/candidate-hash f/digest)))
               (for [control (keys f/controls) to (:control contract/run-states)]
                 (if (= :queued to) (f/queue control) (f/control control to))))))

(def ^{:stratum 0} starts
  "Where walks begin, in turn: deep states are rare on a walk from admission."
  [(job-run/admit f/admission) (f/run-through (:validated f/paths)) (f/run-through (:accepted f/paths))])

(defn ^{:stratum 0} state
  [run dimension]
  (get-in run [:run/dimensions dimension :state]))

(defn ^{:stratum 0} has-control?
  [run kind decision states]
  (boolean (some #(and (= [kind decision] ((juxt :kind :decision) %)) (contains? states (:state %)))
                 (vals (:run/controls run)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} broken
  "The invariants `run` breaks, judged without the model, plus the two
   orders the machines keep: validated before accepted, applied before verified."
  [run]
  (let [[execution environment domain delivery] (map (partial state run) [:execution :environment :domain :delivery])
        accepted? (contains? #{:accepted :published} domain)
        judged? (contains? #{:validated :accepted :published} domain)
        decided? (partial has-control? run :acceptance-decision)
        cancel-applied? (has-control? run :cancel nil took-effect)
        started-at (get-in run [:run/dimensions :execution :entered-at :running])
        validated-at (get-in run [:run/dimensions :domain :entered-at :validated])
        skipped-apply? (some #(and (= :verified (:state %)) (not (get-in % [:entered-at :applied])))
                             (vals (:run/controls run)))]
    (->> {:acquisition-holds-admission      (and (not= :admitted execution) (= :acquiring environment))
          :candidate-needs-a-started-run    (and (not= :none domain) (nil? started-at))
          :judgment-needs-a-completed-run   (and judged? (not= :completed execution))
          :acceptance-needs-an-approval     (and accepted? (not (decided? :approve #{:queued :applied :verified})))
          :delivery-needs-acceptance        (and (not= :none delivery) (not accepted?))
          :publication-needs-delivery       (and (= :published domain) (not= :delivered delivery))
          :applied-cancel-means-cancelled   (and cancel-applied? (not= :cancelled execution))
          :applied-approval-means-accepted  (and (decided? :approve took-effect) (not accepted?))
          :applied-rejection-means-rejected (and (decided? :reject took-effect) (not= :rejected domain))
          :accepted-without-validation      (and accepted? (nil? validated-at))
          :verified-without-applying        skipped-apply?}
         (keep (fn [[id broken?]] (when broken? id)))
         set)))

(defn ^{:stratum 1} walk
  "The runs the walk seeded with `walk-seed` passes through. Each step sends
   a random event; a refused one leaves the run as it was."
  [walk-seed]
  (let [rng (Random. walk-seed)
        step (fn [run _]
               (let [next-run (job-run/transition run (nth events (.nextInt rng (count events))))]
                 (if (anomaly/anomaly? next-run) run next-run)))]
    (reductions step (nth starts (mod walk-seed (count starts))) (range steps-per-walk))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-no-walk-breaks-an-invariant
  (let [runs (into [] (mapcat walk) (range seed (+ seed walks)))]
    (testing "given every run the walks reach → no invariant broken, each a Run and a Job"
      (is (= [] (into [] (comp (map broken) (remove empty?) (take 1)) runs)))
      (is (every? run? runs))
      (is (every? (comp job? job-run/job) runs)))
    (testing "given the walks → every state of every dimension and of a control reached"
      (doseq [dimension [:execution :environment :domain :delivery]]
        (is (= (set (contract/run-states dimension)) (set (map #(state % dimension) runs))) (str dimension)))
      (is (= (set (:control contract/run-states)) (set (mapcat #(map :state (vals (:run/controls %))) runs)))))))
