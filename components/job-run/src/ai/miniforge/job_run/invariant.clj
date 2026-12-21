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
(ns ai.miniforge.job-run.invariant
  "Reads the model's invariants against a run. A condition is a map of
   facets: a dimension with the states it may be in, `:entered` with the
   states each named dimension must have entered at some point, or
   `:control` with a pattern some control of the run must match.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} entered?
  [run expected]
  (every? (fn [[dimension states]] (some (get-in run [:run/dimensions dimension :entered-at]) states))
          expected))

(defn- ^{:stratum 0} control-matches?
  [{:keys [states provider-backed?] :as pattern} control]
  (let [fields (dissoc pattern :states :provider-backed?)]
    (and (contains? states (:state control))
         (or (nil? provider-backed?) (= provider-backed? (contains? control :control-proof)))
         (= fields (select-keys control (keys fields))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} facet-holds?
  [run [facet expected]]
  (case facet
    :control (boolean (some (partial control-matches? expected) (vals (:run/controls run))))
    :entered (entered? run expected)
    (contains? expected (get-in run [:run/dimensions facet :state]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} kept?
  "True unless `run` matches the invariant's `:if` condition and not its
   `:then` condition."
  [run {condition :if required :then}]
  (or (not-every? (partial facet-holds? run) condition)
      (every? (partial facet-holds? run) required)))
