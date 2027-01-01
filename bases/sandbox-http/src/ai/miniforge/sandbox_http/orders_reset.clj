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
(ns ai.miniforge.sandbox-http.orders-reset
  "API surface class 1. Reset a closed allocation under separate authority."
  (:require
   [ai.miniforge.sandbox-data.interface.reset :as reset]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.orders-driver :as driver]
   [ai.miniforge.sandbox-http.response :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} authorized? [{:keys [reset-authorized? quiesced? allowed? fence] :as service} request action binding pod]
  (let [held? #(and (access/held? fence) (access/unchanged? service))
        live? #(and (held?) (access/running? service (:ticket request))
                    (held?) (access/running? service (:ticket binding)) (held?))]
    (and (live?) (true? (allowed? action binding pod))
         (live?) (true? (quiesced? request binding))
         (live?) (true? (reset-authorized? request binding)) (live?))))

(defn- ^{:stratum 0} exchange! [{:keys [store] :as service} {:keys [plan] :as spec} request action call!]
  (let [check? (fn [op r] (and (= request r) (some? (access/permitted? service spec op))))
        ports (assoc store :authorized? check?)
        result (case action
                 :reset (reset/submit! ports request plan call!)
                 :read (reset/reconcile! ports request plan #(call! {:challenge %})))]
    (when (= (inc' (:revision request)) (get result (if (= :reset action) :revision :ledger/revision)))
      result)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [service spec request action]
  (when (and (response/plain? service) (response/plain? request) (pos-int? (:revision request))
             (true? (:confirm request)) (response/plain? (:ticket request))
             (every? fn? [(:quiesced? service) (:allowed? service) (:reset-authorized? service)]))
    (let [bound (assoc service :authority service :allowed? (partial authorized? service request))]
      (driver/invoke! bound spec action (partial exchange! bound spec request action)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submit!
  "Hold the service fence. Bind the distinct reset ticket, expected revision
   and confirmation to current authorization. Confirm withdrawal and writer
   quiescence on every check. Pin the service :revision to its positive
   :authority-revision AtomicLong. Advance the counter under the fence
   before any permission or writer state change, including in callbacks.
   Never repeat an uncertain submission."
  [service spec request]
  (invoke! service spec request :reset))

(defn ^{:stratum 2} reconcile!
  "Keep access closed and verify the application through a fresh read.
   A matching baseline does not itself restore authority."
  [service spec request]
  (invoke! service spec request :read))

(comment (submit! {} {} {}))
