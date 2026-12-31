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
(ns ai.miniforge.sandbox-admission.acquisition
  "Require an independent observation of the exact first acquisition."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} observed?
  (m/validator [:and [:fn #(and (map? %) (not (sorted? %)) (not (sorted? (:lease %))))]
                [:map {:closed true} [:lease environment/Lease] [:target :uuid] [:correlation :uuid]]]))

(defn ^{:stratum 0} claimable? [db tx worker]
  (let [key [:sandbox/worker (:effect/id tx)]
        row (registry/confirmed-read! db key)
        entry (when worker (assoc worker :grant-id (:effect/grant-id tx)))
        exact? #(= {:ledger/revision 1 :ledger/entry entry} %)]
    (cond
      (nil? worker) (= store/absent row)
      (not= :proposed (:effect/state tx)) false
      (= store/absent row) (and (= {:ledger/revision 1} (store/write-entry! db key nil entry))
                                (exact? (registry/confirmed-read! db key)))
      :else (exact? row))))

(defn ^{:stratum 0} unsent? [tx]
  (and (= :reconciled (:effect/state tx)) (false? (:effect/matched? tx))
       (= {:sandbox/unsent (:effect/id tx)} (:effect/observed tx))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acquisition [tx answer]
  (when (observed? answer)
    (let [{:sandbox/keys [target intent]} (:effect/proposal tx)
          lease (:lease answer)]
      ;; Standalone create allocates fresh run and task IDs. A successor cannot prove the first acquisition.
      (when (and (not (record? answer)) (not (record? lease))
                 (= target (:target answer)) (= (:correlation intent) (:correlation answer))
                 (= (:lease/tenant-id lease) (get-in intent [:actor :tenant]))
                 (= (:lease/run-id lease) (:environment-run intent))
                 (= (:lease/task-id lease) (:environment-task intent))
                 (= 1 (:lease/generation lease)))
        answer))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe [probe! expected before? tx]
  (when (= tx expected)
    (if (and before? (= :committing (:effect/state tx)) (true? (before?)))
      {:effect/observed {:sandbox/unsent (:effect/id tx)} :effect/matched? false}
      (when-let [answer (acquisition tx (probe! (:effect/proposal tx)))]
        {:effect/observed answer :effect/matched? true}))))
