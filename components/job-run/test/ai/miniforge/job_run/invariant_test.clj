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
(ns ai.miniforge.job-run.invariant-test
  "Each invariant refuses the event that would break it and names itself;
   the order the invariants ask for is taken. Accepting needs validating,
   and verifying a control needs applying it, by the machines' edges, which
   `transition-test` checks."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.fixtures :as f]
   [ai.miniforge.job-run.interface :as job-run]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} breaches
  "Per invariant: events a run takes, then one that would break it."
  (let [{:keys [validated accepted]} f/paths
        running [(f/event :execution :running)]]
    [[:acquisition-holds-admission      [(f/event :environment :acquiring)] (f/event :execution :running)]
     [:candidate-needs-a-started-run    [] f/candidate]
     [:candidate-needs-a-started-run    [(f/event :execution :failed)] f/candidate]
     [:candidate-needs-a-started-run    [(f/event :execution :cancelled)] f/candidate]
     [:judgment-needs-a-completed-run   (conj running f/candidate) (f/event :domain :validated)]
     [:acceptance-needs-an-approval     (conj validated (f/queue :reject)) (f/event :domain :accepted)]
     [:delivery-needs-acceptance        validated (f/event :delivery :pending)]
     [:publication-needs-delivery       accepted (f/event :domain :published)]
     [:applied-cancel-means-cancelled   (conj running (f/queue :cancel)) (f/control :cancel :applied)]
     [:applied-approval-means-accepted  (conj validated (f/queue :approve)) (f/control :approve :applied)]
     [:applied-rejection-means-rejected (conj validated (f/queue :reject)) (f/control :reject :applied)]]))

(deftest ^{:stratum 0} test-the-order-the-invariants-ask-for
  (testing "given a candidate through approval, delivery and publication → published"
    (is (= :published (get-in (f/run-through (:published f/paths)) [:run/dimensions :domain :state]))))
  (testing "given a cancel applied after the execution is cancelled → applied, then verified"
    (let [events [(f/event :environment :acquiring) (f/queue :cancel) (f/event :environment :releasing)
                  (f/event :execution :cancelled) (f/control :cancel :applied) (f/control :cancel :verified)]]
      (is (= [:verified] (map :state (vals (:run/controls (f/run-through events))))))))
  (testing "given a rejection applied after the candidate is rejected → applied"
    (let [events (conj (:validated f/paths) (f/queue :reject) (f/event :domain :rejected) (f/control :reject :applied))]
      (is (not (anomaly/anomaly? (f/run-through events)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-invariant-refuses-its-breach
  (doseq [[id events event] breaches]
    (testing (str "given " (pr-str (map :event/to events)) " then a run that would break " id " → refused, naming it")
      (let [refused (job-run/transition (f/run-through events) event)]
        (is (= :anomalies.job-run/invariant-broken (anomaly/subtype refused)))
        (is (some #{id} (get-in refused [:anomaly/data :invariants])))))))
