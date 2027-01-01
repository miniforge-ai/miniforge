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
(ns ai.miniforge.sandbox-http.baseline
  "API surface class 1. Local orders delivery and independent reconciliation."
  (:require
   [ai.miniforge.sandbox-data.interface.seed :as seed]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.orders-driver :as driver]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exchange! [{:keys [store] :as service} {:keys [binding plan] :as spec} action call!]
  (let [ticket (:ticket binding)
        check? (fn [op t] (and (= t ticket) (= op action) (some? (access/permitted? service spec action))))
        ports (assoc store :authorized? check?)
        result (case action
                 :seed (seed/deliver! ports ticket plan call!)
                 :read (seed/reconcile! ports ticket plan #(call! {:challenge %})))]
    (when (= 1 (get result (if (= :seed action) :revision :ledger/revision))) result)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} deliver!
  "With the service lock held, supply a pinned controller, authenticated
   initial binding, protected credentials directory, protected allocation
   pin and observed pod UID. live! revalidates the approved
   placement. allowed? receives the action, binding and pod UID. It must
   check current authority, storage and resource evidence. Withhold access and reconcile even after success."
  [service spec]
  (driver/invoke! service spec :seed (partial exchange! service spec :seed)))

(defn ^{:stratum 1} verify!
  "Perform an independent challenge read of the original seed under
   the same fence and live checks. Nil withholds the data verdict."
  [service spec]
  (driver/invoke! service spec :read (partial exchange! service spec :read)))

(comment (verify! {} {}))
