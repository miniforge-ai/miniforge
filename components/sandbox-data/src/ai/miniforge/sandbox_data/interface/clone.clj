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
(ns ai.miniforge.sandbox-data.interface.clone
  "API surface class 1. Deliver the approved orders baseline on an independent lease."
  (:require
   [ai.miniforge.sandbox-data.cloning :as cloning]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.delivery :as delivery]
   [ai.miniforge.sandbox-data.seeding :as seeding]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid?
  (let [plain [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
        side [:and plain
              [:map {:closed true}
               [:ticket [:fn seeding/ticket?]] [:storage-id :uuid]
               [:credential-digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]]
        port [:and plain [:map [:ledger :any] [:expected plain]]]]
    (m/validator
     [:tuple
      [:and plain [:map [:operation :uuid] [:source port] [:destination port] [:authorized? fn?]]]
      [:and plain [:map {:closed true} [:source side] [:destination side] [:revision pos-int?]
                   [:project [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [ports request plan action call!]
  (if (and (valid? [ports request]) (cloning/separate? ports request))
    (let [authorized? (fn [op _] ((:authorized? ports) op request))
          source (assoc (:source ports) :authorized? authorized?)
          target (assoc (:destination ports) :authorized? authorized?)]
      (delivery/invoke! target (get-in request [:destination :ticket]) plan action call!
                        (fn [job send!]
                          (when-let [origin (seeding/prepare source (get-in request [:source :ticket]) plan :read-source)]
                            (cloning/transfer! origin job ports request send!)))))
    (dataset/unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver!
  "Hold both service fences. Supply a distinct clone operation UUID
   in the ports, authenticated seed tickets, pinned
   ledgers, the revalidated plan and independent storage and credential
   observations. Check both leases, resources, deadline and permissions
   on the full request in authorized? and again at destination handoff.
   Withhold access and reconcile after any submission."
  [ports request plan submit!]
  (invoke! ports request plan :seed submit!))

(defn ^{:stratum 2} reconcile!
  "Under the same fences recheck the clone against its original source
   and a fresh lease-bound destination read. No grant or new submission."
  [ports request plan read!]
  (invoke! ports request plan :read read!))
