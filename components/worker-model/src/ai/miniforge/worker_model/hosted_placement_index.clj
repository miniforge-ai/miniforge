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
(ns ai.miniforge.worker-model.hosted-placement-index
  "A durable, exact run/attempt index for supervised placement recovery."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.hosted-placement :as placement]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prefix :worker-model/supervised-placement)

(def ^{:stratum 0} phases [:intent :lease :credential :restored :closing :outcome :settled])

(defn- ^{:stratum 0} id-of [intent]
  (get-in intent [:placement/request :environment/placement-id]))

(defn ^{:stratum 0} ensure-entry! [ledger key entry]
  (let [existing (ledger/read-entry ledger key)]
    (cond
      (= entry (:ledger/entry existing)) true
      (anomaly/anomaly? existing)
      (if (:ledger/revision (control/resume-pending! ledger key entry)) true existing)
      (:ledger/revision existing) (credential/denied)
      :else (let [written (ledger/write-entry! ledger key nil entry)]
              (if (:ledger/revision written) true (or written (credential/denied)))))))

(defn ^{:stratum 0} plan-intent [acting request attempt config spend-id {:keys [prompt profile gateway-url]}]
  (assoc (placement/placement-intent acting request attempt config spend-id)
         :placement/prompt-digest (hash/content-hash prompt)
         :placement/launch-digest (hash/content-hash [profile gateway-url])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} index-key [run-id attempt]
  [prefix run-id attempt])

(defn- ^{:stratum 1} exact-index? [run-id attempt intent]
  (and (string? (id-of intent)) (= run-id (get-in intent [:placement/request :environment/run-id]))
       (= attempt (:placement/attempt intent))))

(defn ^{:stratum 1} read-placement [ledger intent]
  (let [id (id-of intent)
        rows (mapv (fn [phase]
                     (let [key [placement/prefix id phase]
                           row (ledger/read-entry ledger key)]
                       (if (anomaly/anomaly? row) {:ledger/key key :ledger/anomaly row}
                           (assoc row :ledger/key key))))
                   phases)]
    (merge intent (placement/placement-row [id rows]))))

(defn ^{:stratum 1} ensure-intent! [ledger intent]
  (let [key [placement/prefix (id-of intent) :intent]
        stored (ledger/read-entry ledger key)]
    (if (true? (get-in stored [:ledger/entry :placement/no-acquisition?]))
      true
      (ensure-entry! ledger key intent))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} begin! [{:keys [authority-ledger] :as options} acting request attempt config spend-id launch]
  (let [intent (plan-intent acting request attempt config spend-id launch)
        id (id-of intent)
        key (index-key (:environment/run-id request) attempt)]
    (placement/with-placement! options id
      #(anomaly/let-ok [_ (ensure-entry! authority-ledger key intent)
                        _ (ensure-entry! authority-ledger [placement/prefix id :intent] intent)]
         {:placement/id id :placement/request (:placement/request intent)}))))

(defn ^{:stratum 2} lookup! [{:keys [authority-ledger] :as options} run-id attempt]
  (let [stored (ledger/read-entry authority-ledger (index-key run-id attempt))
        intent (:ledger/entry stored)]
    (cond
      (anomaly/anomaly? stored) {:placement/lookup-required? true}
      (nil? (:ledger/revision stored)) {:placement/absent? true}
      (not (exact-index? run-id attempt intent)) (credential/denied)
      :else
      (placement/with-placement! options (id-of intent)
        #(anomaly/let-ok [_ (ensure-intent! authority-ledger intent)]
           (read-placement authority-ledger intent))))))

(comment (index-key (random-uuid) 1))
