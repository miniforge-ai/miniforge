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
(ns ai.miniforge.job-store.conformance-scenario
  "Submissions, events and the check record `conformance` uses."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import
   [java.time Instant]
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t0 (Instant/parse "2026-12-11T09:00:00Z"))

(def ^{:stratum 0} digests {:a (apply str (repeat 64 "a")) :b (apply str (repeat 64 "b"))})

(defn ^{:stratum 0} id [n] (UUID. 2508 n))

(defn ^{:stratum 0} check [check-id expected actual]
  {:check/id check-id :check/passed? (= expected actual) :check/expected expected :check/actual actual})

(defn ^{:stratum 0} outcome
  "`(f result)`, or `[:refused subtype]` when `result` is an anomaly."
  [f result]
  (if (anomaly/anomaly? result) [:refused (anomaly/subtype result)] (f result)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admission [n]
  {:run/id (id n) :run/workflow {:id "widget-fix" :version "1.2.0"} :run/created-at t0
   :run/policy-revision "bundle-42"})

(defn ^{:stratum 1} event [dimension to & {:as fields}]
  (merge {:event/dimension dimension :event/to to :event/at t0} fields))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submission [scope k digest n]
  {:submission/scope scope :submission/idempotency-key k :submission/request-digest (digests digest)
   :submission/admission (admission n)})

(def ^{:stratum 2} path
  "Events from admission to a validated candidate."
  [(event :execution :running) (event :domain :candidate :event/candidate-hash (digests :a))
   (event :execution :completed) (event :domain :validated)])

(def ^{:stratum 2} cancel (event :control :queued :event/control-id (id 99) :event/kind :cancel))
