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
(ns ai.miniforge.sandbox-lifecycle.applied
  "Compare a normalized three-container inventory with its approved budget.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} roles #{:workload :api :db})

(def ^{:private true :stratum 0} millicores-per-core
  "CPU quota divided by period is in cores. Cross-multiply to compare exact millicores."
  1000)

(def ^{:private true :stratum 0} bytes-per-mib
  "The approved memory budget uses binary mebibytes and the runtime reports bytes."
  (* 1024 1024))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exact? [budgets {:keys [name requests limits quota-us period-us memory-bytes]}]
  (and (= (get budgets name) requests limits)
       (= (*' millicores-per-core quota-us) (*' period-us (:limits/cpu-millicores limits)))
       (= memory-bytes (*' bytes-per-mib (:limits/memory-mib limits)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches? [expected actual]
  (let [budgets (:limits expected)
        inventory (:containers actual)]
    (and (= (:scope expected) (:scope actual))
         (= (:total expected) (apply merge-with +' (vals budgets)))
         (= roles (set (map :name inventory)))
         (= (count roles) (count (set (map :id inventory))))
         (every? (partial exact? budgets) inventory))))
