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
(ns ai.miniforge.sandbox-admission.reservation
  "Account for one level of siblings against a trusted root. No grant issuance or dispatch."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.account :as account]
   [ai.miniforge.sandbox-admission.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} transition [{:keys [claims settled] :as account} {:keys [operation] :as request} finish?]
  (cond
    (and (contains? claims operation) (not= request (claims operation))) (registry/refusal :conflict :conflict)
    (contains? settled operation) :settled
    (contains? claims operation) (if finish? (update account :settled conj operation) :existing)
    finish? (registry/refusal :not-found :refused)
    (some #(= (:grant request) (:grant %)) (vals claims)) (registry/refusal :conflict :conflict)
    :else (let [next-state (assoc-in account [:claims operation] request)]
            (if (account/within? next-state) next-state (registry/refusal :exhausted :exhausted)))))

(defn- ^{:stratum 0} consistent? [{:keys [claims settled] :as account} basis]
  (and (account/well-formed? account)
       (= basis (:pool account))
       (every? #(contains? claims %) settled)
       (every? (fn [[id c]] (and (account/matches-pool? basis c) (= id (:operation c)) (not= (:root basis) (:grant c)))) claims)
       (= (count claims) (count (set (map :grant (vals claims)))))
       (account/within? account)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} change! [db basis request finish?]
  (if (and (ledger/durable? db) (satisfies? store/ConfirmEntry db)
           (account/valid? [basis request]) (account/matches-pool? basis request) (not= (:grant request) (:root basis)))
    (let [key [:sandbox/reservations (:root basis)]]
      (anomaly/let-ok [row (registry/confirmed-read! db key)
                       current (if (= store/absent row)
                                 {:pool basis :claims {} :settled #{}}
                                 (:ledger/entry row))
                       result (if (consistent? current basis)
                                (transition current request finish?)
                                (registry/refusal :fault :unavailable))]
        (if (keyword? result)
          result
          (anomaly/let-ok [_ (store/write-entry! db key (:ledger/revision row) result)]
            (if finish? :settled :reserved)))))
    (registry/refusal :invalid-input :invalid)))
