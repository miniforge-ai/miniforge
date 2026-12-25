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
(ns ai.miniforge.sandbox-definition.plan
  "Resolve logical requirements. Live preflight remains mandatory at admission."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.sandbox-definition.catalog :as catalog]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} supported?
  (m/validator
   [:map {:closed true}
    [:capabilities environment/Capabilities]
    [:policy-revision pos-int?]
    [:verified-isolation [:set (into [:enum] environment/isolation-levels)]]
    [:egress [:enum :none :restricted]]
    [:service-graph? [:= true]]
    [:preview? :boolean] [:access [:= :private]]]))

(defn- ^{:stratum 0} translate-limits [{:keys [cpu-millicores memory-mib storage-mib]}]
  {:limits/cpu-millicores cpu-millicores
   :limits/memory-mib memory-mib
   :limits/ephemeral-storage-mib storage-mib})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-inputs [{:keys [definition digest order]} registry target]
  (let [{:keys [isolation limits egress preview]} definition
        requested (translate-limits limits)
        {:keys [capabilities verified-isolation policy-revision]} target]
    (when (and (supported? target)
               (contains? verified-isolation isolation)
               (contains? (:capabilities/isolation capabilities) isolation)
               (every? (fn [[k n]] (<= n (get-in capabilities [:capabilities/max-limits k]))) requested)
               (or (= :disabled preview) (:preview? target)))
      (when-let [pins (catalog/pins registry definition)]
        (-> (select-keys definition [:id :version :services :readiness :data :isolation :preview :lifetime-seconds])
            (assoc :limits requested :order order :pins pins :definition-digest digest
                   :provider (:capabilities/provider capabilities) :policy-revision policy-revision
                   :access (:access target) :egress (if (= egress :none) :none (:egress target))))))))
