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
(ns ai.miniforge.worker-model.hosted-cancellation-record
  "The immutable cancellation fence on the leaf of a supervised placement chain."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.hosted-placement :as placement]
   [ai.miniforge.worker-model.hosted-placement-index :as index]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-for [id]
  [:worker-model/placement-stop id])

(defn ^{:stratum 0} marker [root root-id handoff]
  {:stop/root root :stop/root-id root-id
   :stop/placement-id (:placement/id handoff) :stop/worker-attempt (:placement/attempt handoff)
   :stop/admission (if (= :failed (:placement/outcome handoff)) :continuation-stopped :cancelled-outcome)
   :stop/target-digest (hash/content-hash
                        (select-keys handoff [:placement/id :placement/acting :placement/request
                                              :placement/lease :placement/binding]))})

(defn ^{:stratum 0} not-dispatched []
  (binding/refused :not-found :anomalies.job-control/not-dispatched))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} leaf-marker! [ledger marker handoff publish? stored new?]
  (let [key (key-for (:placement/id handoff))
        replay (assoc handoff :placement/stop-fence marker :placement/stop-admission :replay)]
    (cond
      (and (= 1 (:ledger/revision stored)) (= marker (:ledger/entry stored))) replay
      (anomaly/anomaly? stored)
      (anomaly/let-ok [resumed (control/resume-pending! ledger key marker)]
        (if (:ledger/revision resumed) replay stored))
      (= ledger/absent stored)
      (when publish?
        (anomaly/let-ok [_ (index/ensure-entry! ledger key marker)]
          (cond-> replay new? (assoc :placement/stop-admission :new))))
      :else (not-dispatched))))

(defn ^{:stratum 1} recover-outcome! [ledger root root-id handoff]
  (let [claimed (assoc handoff :placement/outcome :cancelled)
        admitted (marker root root-id claimed)
        entry {:placement/outcome :cancelled :placement/cancellation admitted}]
    (anomaly/let-ok [resumed (control/resume-pending! ledger [placement/prefix (:placement/id handoff) :outcome] entry)]
      (if (:ledger/revision resumed)
        (-> claimed (assoc :placement/cancellation admitted) (update :placement/unresolved disj :outcome))
        (credential/denied)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} claim-outcome! [ledger root root-id handoff mode stored continuation?]
  (let [{:placement/keys [id outcome state cancellation]} handoff
        admitted (marker root root-id handoff)]
    (cond
      (= :cancelled outcome)
      (if (= admitted cancellation)
        (leaf-marker! ledger admitted handoff true stored false)
        (not-dispatched))
      (and (= :failed outcome) (= :settled state) (or continuation? (not= ledger/absent stored)))
      (leaf-marker! ledger admitted handoff (= :fence mode) stored true)
      (#{:completed :failed} outcome) (not-dispatched)
      (and (= :read mode) (= ledger/absent stored)) nil
      (and (= :fence mode) (= :pending state) (nil? outcome) (= ledger/absent stored))
      (anomaly/let-ok [claimed (assoc handoff :placement/outcome :cancelled)
                       admitted (marker root root-id claimed)
                       _ (index/ensure-entry! ledger [placement/prefix id :outcome]
                                              {:placement/outcome :cancelled :placement/cancellation admitted})]
        (leaf-marker! ledger admitted (assoc claimed :placement/cancellation admitted) true stored true))
      :else (credential/denied))))

(comment (key-for "fixture"))
