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
(ns ai.miniforge.sandbox-http.orders-clone
  "API surface class 1. Copy only the pinned baseline between independent allocations."
  (:require
   [ai.miniforge.sandbox-data.interface.clone :as clone]
   [ai.miniforge.sandbox-http.clone-access :as access]
   [ai.miniforge.sandbox-http.orders-driver :as driver]
   [ai.miniforge.sandbox-http.response :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exchange! [{:keys [source destination authorized? operation] :as pair} request action call!]
  (let [live? #(access/allocations? pair request action)
        ports {:operation operation :source (:store (:service source)) :destination (:store (:service destination))
               :authorized? (fn [op r] (and (= request r) (live?) (true? (authorized? operation op r)) (live?)))}
        plan (:plan (:spec destination))
        result (case action
                 :seed (clone/deliver! ports request plan call!)
                 :read (clone/reconcile! ports request plan #(call! {:challenge %})))]
    (when (= 1 (get result (if (= :seed action) :revision :ledger/revision))) result)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [{:keys [source destination] :as pair} request action]
  (let [{:keys [service spec]} destination]
    (when (and (response/plain? service) (response/plain? request)
               (= (:plan (:spec source)) (:plan spec))
               (not= (:pod (:spec source)) (:pod spec)))
      (let [bound (assoc service :authority pair :peer-fence (get-in source [:service :fence])
                         :allowed? (partial access/permitted? pair request))]
        (driver/invoke! bound spec action (partial exchange! pair request action))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver!
  "Hold both service fences. Authenticate both bindings, projects and
   observed storage identities independently. Require source read and
   destination create for this exact request. Supply the distinct clone
   :operation in the source journal. Bind authorized? to the operation
   UUID, action and request. Pin a positive :revision from the shared
   :authority-revision AtomicLong before either check. Under the service
   fences, advance it before any permission, storage or installation
   change on either side, even during callbacks, ledger writes and
   application handoff. Never reuse a revision.
   Pin :deadline to the earlier access expiry. Reconcile before access."
  [pair request]
  (invoke! pair request :seed))

(defn ^{:stratum 2} reconcile!
  "Under the same fences read the destination application on its own lease."
  [pair request]
  (invoke! pair request :read))

(comment (deliver! {} {}))
