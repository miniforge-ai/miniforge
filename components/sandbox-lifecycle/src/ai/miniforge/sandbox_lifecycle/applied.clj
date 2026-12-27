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
  "Compare a normalized three-container inventory with its approved budget."
  (:require [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} roles #{:workload :api :db})

(defn- ^{:stratum 0} exact? [budgets {:keys [name requests limits quota-us period-us memory-bytes]}]
  (and (= (get budgets name) requests limits)
       (= (*' 1000 quota-us) (*' period-us (:limits/cpu-millicores limits)))
       (= memory-bytes (*' 1048576 (:limits/memory-mib limits)))))

(defn- ^{:stratum 0} closed [& entries]
  [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
   (into [:map {:closed true}] entries)])

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [limits (closed [:limits/cpu-millicores pos-int?] [:limits/memory-mib pos-int?]
                       [:limits/ephemeral-storage-mib pos-int?])
        scope (closed [:target :uuid] [:tenant :uuid] [:operation :uuid] [:run :uuid]
                      [:environment :uuid] [:generation [:and :int [:= 1]]]
                      [:uid [:and [:string {:max 256}] [:re #"\A[A-Za-z0-9_-]+/[A-Za-z0-9_-]+\z"]]]
                      [:pod :uuid] [:challenge :uuid])
        container (closed [:name [:enum :workload :api :db]]
                          [:id [:and :string [:re #"\A[a-f0-9]{64}\z"]]]
                          [:requests limits] [:limits limits]
                          [:quota-us pos-int?] [:period-us pos-int?] [:memory-bytes pos-int?])]
    (m/validator
     [:tuple
      (closed [:scope scope] [:total limits]
              [:limits (closed [:workload limits] [:api limits] [:db limits])])
      (closed [:scope scope] [:containers [:vector {:min 3 :max 3} container]])])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches? [expected actual]
  (and (valid? [expected actual])
       (= (:scope expected) (:scope actual))
       (let [budgets (:limits expected)
             inventory (:containers actual)]
         (and (= (:total expected) (apply merge-with +' (vals budgets)))
              (= roles (set (map :name inventory)))
              (= 3 (count (set (map :id inventory))))
              (every? (partial exact? budgets) inventory)))))
