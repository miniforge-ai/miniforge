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
(ns ai.miniforge.sandbox-http.worker
  "API surface class 1. One trusted local create handoff."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-http.worker-callbacks :as callbacks]
   [ai.miniforge.sandbox-lifecycle.interface.acquisition :as settlement]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unconfirmed [throwable]
  (let [fatal (cleanup/fatal-cause throwable)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
  :unconfirmed)

(defn- ^{:stratum 0} receipt-for [result]
  (let [lease (get-in result [:observation :lease])
        receipt (select-keys result [:operation-id :outcome])]
    (cond-> receipt
      lease (assoc :environment-id (:lease/task-id lease) :generation (:lease/generation lease)))))

(defn- ^{:stratum 0} settle! [{:keys [journal ports] :as config} facts receipt]
  ;; A claim can fail before the launch inspection records its transition.
  ;; Only a confirmed, unsent failure may complete that missing prefix.
  (when (= :failed (:outcome receipt)) (handoff/begin! config facts))
  (settlement/record! journal facts (:request facts) receipt ((:clock ports))))

(defn- ^{:stratum 0} dispatch! [{:keys [fence] :as config} id]
  (let [initial (handoff/under-fence! fence #(handoff/initialize! config id))]
    (if-let [prepared (:prepared initial)]
      (let [result (callbacks/commit! config id initial prepared)]
        (if (#{:succeeded :failed} (:effect/state result))
          (:facts initial)
          :unconfirmed))
      :blocked)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish! [{:keys [ports tenant target fence] :as config} facts probe!]
  (let [id (:operation facts)
        locator {:operation-id id :tenant tenant :target target}
        ;; Dispatch takes operation ownership before entering the service
        ;; fence. Release that ownership before locking for publication.
        result (callbacks/recover-owned! ports locator probe!)
        receipt (receipt-for result)]
    (if (and (= id (:operation-id result))
             (= {:ledger/revision 4}
                (handoff/under-fence! fence #(settle! config facts receipt))))
      (:outcome result)
      :unconfirmed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover!
  "Reconcile an earlier submission using the original protected admission
   facts and an independent read-only observer. Never perform a new launch."
  [config facts]
  (try+
    (let [{:keys [ports journal tenant target fence probe!]} (when (response/plain? config) config)]
      (if (and (response/plain? facts) (uuid? (:operation facts)) (uuid? tenant) (= tenant (:tenant facts))
               (uuid? target) (response/plain? ports) (response/plain? journal) (fn? probe!)
               (instance? ReentrantLock fence) (not (.isHeldByCurrentThread ^ReentrantLock fence)))
        (publish! config facts probe!)
        :unconfirmed))
    (catch Object _ (unconfirmed (:throwable &throw-context)))))

(defn ^{:stratum 2} acquire!
  "Run outside the local service lock. Supply the same authority fence as
   request handling. current! returns the live context only for an active
   session and unstopped operation. resolve! must revalidate the pinned plan
   and deadline. start! receives the grant ID and proposal. Hand off
   synchronously and observe independently. Reconcile any
   earlier submission before retry. No result permits execution or access."
  [config id]
  (try+
    (let [{:keys [ports journal fence tenant target current! resolve! start! observe!]}
          (when (response/plain? config) config)]
      (if (and (uuid? id) (uuid? tenant) (uuid? target)
               (response/plain? ports) (response/plain? journal)
               (instance? ReentrantLock fence) (not (.isHeldByCurrentThread ^ReentrantLock fence))
               (every? fn? [current! resolve! start! observe! (:clock ports)]))
        (let [result (dispatch! config id)]
          (if (map? result) (publish! config result (constantly nil)) result))
        :blocked))
    (catch Object _ (unconfirmed (:throwable &throw-context)))))

(comment (acquire! {} nil))
