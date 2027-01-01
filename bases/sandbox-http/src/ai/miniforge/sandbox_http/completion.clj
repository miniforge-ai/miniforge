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
(ns ai.miniforge.sandbox-http.completion
  "API surface class 1. Confirm a local orders verification step under the service fence."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} position! [{:keys [snapshot!]} spec step]
  (let [{:keys [operation environment]} (get-in spec [:binding :ticket])
        row (snapshot! operation)
        position (:position row)
        target (case step :begin 5 :observe 6 :finish 7)]
    (when (and (response/plain? row) (= (str operation) (:operationId row))
               (= (str environment) (:environmentId row)) (= "create" (:action row))
               (or (= position target) (= position (dec target)))
               (= [(:state row) (:operationRevision row)]
                  (case position 4 ["seeding" 3] (5 6) ["verifying" 4] 7 ["ready" 5])))
      position)))

(defn- ^{:stratum 0} receipt [{:keys [operation environment generation]}]
  {:operation-id operation :outcome :acquired :environment-id environment :generation generation})

(defn- ^{:stratum 0} evidence! [{:keys [seal! verifier]} {:keys [binding pod]} result position]
  (let [record {:ticket (:ticket binding) :grant (:grant-id binding) :pod pod :baseline result :verifier verifier}
        answer (seal! record (= 5 position))
        expected (assoc record :evidence (:evidence answer) :status :passed)]
    (when (and (response/plain? answer) (uuid? (:evidence answer)) (= expected answer))
      (select-keys expected [:evidence :verifier :status]))))

(defn- ^{:stratum 0} original! [ports {:keys [context request]} ticket]
  (let [{:keys [operation tenant attempt intent-digest]} ticket
        facts (admission/create-facts! ports context request operation)]
    (when (and (= operation (:operation facts)) (= tenant (:tenant facts))
               (= attempt (:request facts)) (= intent-digest (:digest facts)))
      facts)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} append! [{:keys [ports journal fence] :as service} spec step live result position]
  (let [ticket (get-in spec [:binding :ticket])
        facts (original! ports live ticket)
        expected (case step :begin 5 :observe 6 :finish 7)
        proof (when (and facts (access/running? service ticket) (not= step :begin)) (evidence! service spec result position))]
    (when (and facts (or (= step :begin) proof) (= live (access/current! service spec :read)))
      (let [now ((:clock ports))
            recorded (when (access/running? service ticket)
                       (verification/record! journal facts (:request facts) (receipt ticket) step proof now))]
        (when (and (access/held? fence) (= recorded {:ledger/revision expected})) expected)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record!
  "Run one step under the same exclusive service lock as seed delivery.
   Reconfirm the independent challenge read before each publication. Supply
   a trusted operation snapshot reader, verifier and seal! that retains a protected observation, checks
   the independent inventory and confirms the same receipt after restart.
   The second argument to seal! allows creation only at position five.
   A revision confirms that observation only. No result grants access."
  [service spec step]
  (try+
    (when (and (#{:begin :observe :finish} step) (response/plain? service) (response/plain? spec)
               (uuid? (:verifier service)) (fn? (:seal! service)) (fn? (:snapshot! service))
               (access/current! service spec :read))
      (when-let [position (position! service spec step)]
        (when-let [result (baseline/verify! service spec)]
          (when-let [live (access/current! service spec :read)]
            (append! service spec step live result position)))))
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))))

(comment (record! {} {} :begin))
