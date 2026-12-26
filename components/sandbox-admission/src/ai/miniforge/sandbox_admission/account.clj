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
(ns ai.miniforge.sandbox-admission.account
  "The protected reservation ledger shape and exact aggregate ceilings."
  (:require
   [ai.miniforge.sandbox-admission.intent :as intent]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} units
  [:map {:closed true} [:microusd nat-int?] [:slots pos-int?] [:count pos-int?]])

(defn ^{:stratum 0} seal [state]
  (assoc state :checksum (intent/fingerprint :reservation (dissoc state :checksum))))

(defn- ^{:stratum 0} used [{:keys [claims settled]}]
  (reduce-kv (fn [total id {:keys [units]}]
               (merge-with +' total (if (contains? settled id) (dissoc units :slots) units)))
             {:slots 0 :microusd 0 :count 0} claims))

(def ^{:stratum 0} claim-limit
  "Maximum retained claims in one local account snapshot, including settled allocations."
  64)

(defn ^{:stratum 0} matches-pool? [pool child]
  (= (dissoc pool :units) (select-keys child [:root :tenant :project])))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} pool
  [:map {:closed true} [:root :uuid] [:tenant :uuid] [:project :uuid] [:units units]])

(def ^{:private true :stratum 1} claim
  [:map {:closed true} [:root :uuid] [:tenant :uuid] [:project :uuid]
   [:operation :uuid] [:grant :uuid] [:principal :uuid] [:session :uuid]
   [:intent [:and :string [:re #"\A[0-9a-f]{64}\z"]]] [:units units]])

(defn ^{:stratum 1} within? [account]
  (let [limits (get-in account [:pool :units])]
    (and (<= (count (:claims account)) claim-limit)
         (every? (fn [[axis total]] (<= total (limits axis))) (used account)))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} valid?
  (m/validator [:and [:tuple pool claim]
                [:fn (fn [[basis request]]
                       (not-any? record? [basis request (:units basis) (:units request)]))]]))

(def ^{:stratum 2} well-formed?
  (m/validator [:map {:closed true} [:checksum :string] [:pool pool] [:claims [:map-of :uuid claim]] [:settled [:set :uuid]]]))
