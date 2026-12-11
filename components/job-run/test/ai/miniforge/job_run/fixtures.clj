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
(ns ai.miniforge.job-run.fixtures
  "Admissions, events and runs for the job-run tests."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t0 (Instant/parse "2026-12-11T09:00:00Z"))

(def ^{:stratum 0} digest (apply str (repeat 64 "c")))

(def ^{:stratum 0} controls
  "The controls the tests queue, by name."
  {:cancel  {:event/control-id #uuid "1b4e28ba-2fa1-11d2-883f-0016d3cca427" :event/kind :cancel}
   :approve {:event/control-id #uuid "6fa459ea-ee8a-3ca4-894e-db77e160355e"
             :event/kind :acceptance-decision :event/decision :approve}
   :reject  {:event/control-id #uuid "16fd2706-8baf-433b-82eb-8c7fada847da"
             :event/kind :acceptance-decision :event/decision :reject}})

(defn- ^{:stratum 0} step
  [run e]
  (let [next-run (job-run/transition run e)]
    (if (anomaly/anomaly? next-run) (reduced next-run) next-run)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} at
  [seconds]
  (.plusSeconds ^Instant t0 seconds))

(def ^{:stratum 1} admission
  {:run/id              #uuid "0f8fad5b-d9cb-469f-a165-70867728950e"
   :run/workflow        {:id "widget-fix" :version "1.2.0"}
   :run/created-at      t0
   :run/policy-revision "bundle-42"})

(defn ^{:stratum 1} event
  "An event entering `to` in `dimension` at `t0`, with `fields` merged in."
  [dimension to & {:as fields}]
  (merge {:event/dimension dimension :event/to to :event/at t0} fields))

(defn ^{:stratum 1} queue
  "An event queueing the named control."
  [control & {:as fields}]
  (merge {:event/dimension :control :event/to :queued :event/at t0} (get controls control) fields))

(def ^{:stratum 1} candidate
  {:event/dimension :domain :event/to :candidate :event/at t0 :event/candidate-hash digest})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} control
  "An event moving the named control to `to`."
  [control to & {:as fields}]
  (merge (event :control to) (select-keys (get controls control) [:event/control-id]) fields))

(defn ^{:stratum 2} run-through
  "The run `events` lead to from the admission, or the first refusal."
  [events]
  (reduce step (job-run/admit admission) events))

(def ^{:stratum 2} paths
  "Events from admission to a validated, an accepted and a published candidate."
  (let [validated [(event :execution :running) candidate (event :execution :completed) (event :domain :validated)]
        accepted (conj validated (queue :approve) (event :domain :accepted))]
    {:validated validated
     :accepted accepted
     :published (conj accepted (event :delivery :pending) (event :delivery :delivered) (event :domain :published))}))
