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
(ns ai.miniforge.sandbox-http.handoff
  "Confirm a local create at each authority check."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation])
  (:import (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} under-fence! [^ReentrantLock fence run!]
  (let [result (volatile! nil)]
    (.lockInterruptibly fence)
    (cleanup/finish! #(vreset! result (run!)) #(.unlock fence))
    @result))

(defn- ^{:stratum 0} eligible? [target plan]
  (and (response/plain? plan) (= target (:target plan)) (= :allow (:policy plan))
       (= #{:target :policy :expires-at :environment} (set (keys plan)))
       (response/plain? (:environment plan))
       (not (contains? (:environment plan) :environment/placement-id))))

(defn ^{:stratum 0} begin! [{:keys [journal ports]} facts]
  (and (= {:ledger/revision 3}
          (operation/begin-provision! journal facts (:request facts) ((:clock ports))))
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} initial-revision! [journal facts requested-at clock]
  (let [at (some-> requested-at Instant/parse)]
    (:ledger/revision (operation/start-create! journal facts at (clock)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare! [{:keys [ports journal]} {:keys [operation-id context request] :as live}]
  (let [clock (:clock ports)
        {:keys [facts requested-at]} (admission/create-observation! ports context request operation-id)
        attempt (:request facts)
        revision (when (= operation-id (:operation facts)) (initial-revision! journal facts requested-at clock))
        prepared (when (#{1 2} revision)
                   (admission/prepare-provision! ports live {:facts facts :journal (:expected journal)}))]
    ;; Refusal before claim leaves the original operation admitted.
    (when (and (= operation-id (:operation-id prepared))
               (= {:ledger/revision 2} (operation/record-provision-allow! journal facts attempt (clock))))
      {:prepared prepared :facts facts})))

(defn- ^{:stratum 1} candidate! [{:keys [ports tenant target current! resolve!] :as config} id original]
  (let [context (current! id)]
    (when (and (response/plain? context) (= tenant (get-in context [:principal :principal/tenant-id])))
      ;; During commit the issuer holds the store permit. It rechecks
      ;; the original intent under the live fence before each handoff.
      (let [basis (or original (admission/provision-input! ports context id))
            plan (when (= id (:operation-id basis)) (resolve! basis))]
        (when (and (eligible? target plan) (= :clear (cancel/state! config id)))
          {:basis basis :live (assoc plan :operation-id id :request (:request basis) :context context)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize! [config id]
  (let [clear? (= :clear (cancel/state! config id))
        {:keys [basis live]} (when clear? (candidate! config id nil))]
    (when live (some-> (prepare! config live) (assoc :basis basis)))))

(defn ^{:stratum 2} inspect! [config id {:keys [basis facts]} launch? check!]
  (let [ready? (and (= :clear (cancel/state! config id)) (or (not launch?) (begin! config facts)))
        live (when (and ready? (not (.isInterrupted (Thread/currentThread))))
               (:live (candidate! config id basis)))]
    (check! live)))

(comment (eligible? (random-uuid) {}))
