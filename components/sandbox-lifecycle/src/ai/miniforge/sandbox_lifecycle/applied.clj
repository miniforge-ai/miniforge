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

(defn- ^{:stratum 0} exact? [budgets {:keys [name requests limits quota-us period-us memory-bytes]}]
  (and (= (get budgets name) requests limits)
       (= (*' 1000 quota-us) (*' period-us (:limits/cpu-millicores limits)))
       (= memory-bytes (*' 1048576 (:limits/memory-mib limits)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [expected actual]
  (and (= (:scope expected) (:scope actual))
       (let [budgets (:limits expected)
             inventory (:containers actual)]
         (and (= (:total expected) (apply merge-with +' (vals budgets)))
              (= roles (set (map :name inventory)))
              (= 3 (count (set (map :id inventory))))
              (every? (partial exact? budgets) inventory)))))
