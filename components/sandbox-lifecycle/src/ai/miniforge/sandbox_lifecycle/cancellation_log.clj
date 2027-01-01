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
(ns ai.miniforge.sandbox-lifecycle.cancellation-log
  "Atomically bind each tenant's cancellation keys and target operations."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.service :as service])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} held? [{:keys [fence]}]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} confirmed! [{:keys [db address custody expected]} row]
  (let [{:ledger/keys [entry revision]} row
        {:keys [requests signature]} entry]
    (when (and (pos-int? revision) (vector? requests) (= revision (inc (count requests)))
               (= entry {:requests requests :signature signature}) (map? signature)
               (signing/signed? custody [expected address revision requests] signature)
               (= row (store/confirm-entry! db address row)))
      requests)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publish! [{:keys [db address custody expected prior] :as state} requests]
  (let [n (count requests)
        revision (inc n)
        signature (signing/sign custody [expected address revision requests])
        entry {:requests requests :signature signature}
        proposed {:ledger/revision revision :ledger/entry entry}]
    (and (map? signature) (signing/signed? custody [expected address revision requests] signature)
         (held? state)
         (= {:ledger/revision revision} (if (pos? n)
                                          (store/replace-entry! db address prior entry)
                                          (store/write-entry! db address nil entry)))
         (= requests (confirmed! state proposed)) (held? state))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} access! [{:keys [tenant journal capacity] :as ports} use!]
  (if (and (held? ports) (uuid? tenant) (pos-int? capacity))
    (service/with-pinned!
      journal
      (fn [db]
        (let [address [:sandbox/cancellations-v1 tenant]
              state (assoc (select-keys journal [:expected :custody]) :address address :db db
                           :fence (:fence ports) :capacity capacity :tenant tenant)
              row (store/read-entry db address)
              requests (confirmed! state row)]
          (cond
            (not (held? state)) :unavailable
            (nil? use!) (and (= store/absent row) (publish! state []))
            requests (use! (assoc state :prior row) requests)
            :else :unavailable))))
    :unavailable))
