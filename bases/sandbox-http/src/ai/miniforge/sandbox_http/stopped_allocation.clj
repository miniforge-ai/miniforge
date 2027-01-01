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
(ns ai.miniforge.sandbox-http.stopped-allocation
  "API surface class 1. Confirm absence of a cancelled create from protected evidence."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.removal :as removal]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-http.worker-callbacks :as callbacks]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stopped? [config id]
  (= :requested (cancel/state! config id)))

(defn- ^{:stratum 0} original [{:keys [tenant target acting]} id {:keys [operation-id outcome observation owner]}]
  (let [lease (:lease observation)]
    (when (and (= :acquired outcome) (= id operation-id) (= target (:target observation))
               (= tenant (:acting/tenant-id acting) (:lease/tenant-id lease))
               (uuid? owner) (= owner (:acting/principal-id acting)))
      {:operation id :installation target :owner owner :lease lease :environment (:lease/task-id lease)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} inspect! [{:keys [placement! inventory!] :as config} id object phase facts]
  (when (stopped? config id)
    (let [installed (placement! id)
          query {:target object :challenge (random-uuid)}]
      (when (and (response/plain? installed) (= object (:object installed)) (stopped? config id))
        (let [result (removal/observe! installed inventory! query)
              at (when (and (= :settle phase) (= :absent (:status result)) (stopped? config id))
                   ((get-in config [:ports :clock])))]
          (when (and (= :absent (:status result)) (stopped? config id)
                     (= installed (placement! id)) (stopped? config id))
            (case phase
              :inspect {:target object :cleanup :confirmed :observation (:observation result)}
              :settle (cancel/settle-removed! config facts (:environment object) (:observation result) at))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile!
  "Trusted reconciliation only. Call outside the service lock after
   independent removal. Reopen the original protected create. Supply a
   read-only recovery probe, original acting context, protected placement
   lookup by operation and an independent inventory reader as in removal.
   Use the same service lock through all placement changes. Keep the
   result private. Use :inspect to withhold journal publication or
   :settle to record confirmed removal and finish both histories.
   A missing result leaves cleanup uncertain."
  [config id phase]
  (try+
    (let [{:keys [fence tenant target probe! placement! inventory! acting]} (when (response/plain? config) config)]
      (when (and (#{:inspect :settle} phase) (uuid? id) (uuid? target) (uuid? tenant)
                 (response/plain? acting) (every? fn? [probe! placement! inventory!])
                 (instance? ReentrantLock fence) (not (.isHeldByCurrentThread ^ReentrantLock fence))
                 (handoff/under-fence! fence #(stopped? config id)))
        (let [locator {:operation-id id :tenant tenant :target target}
              recovered (callbacks/recover-owned! config locator probe!)]
          (when-let [object (original config id recovered)]
            (handoff/under-fence! fence #(inspect! config id object phase (:facts recovered)))))))
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))))

(comment (reconcile! {} nil :inspect))
