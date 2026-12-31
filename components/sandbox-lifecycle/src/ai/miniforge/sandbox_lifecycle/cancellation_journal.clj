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
(ns ai.miniforge.sandbox-lifecycle.cancellation-journal
  "Recover the cancellation operation without dispatching the target."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cancellation :as cancellation]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.window :as window])
  (:import (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} events [scope {:keys [decision at operation] :as record}]
  (let [intent (dissoc record :operation :at :decision)
        bytes (signing/canonical-bytes intent)
        digest (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes)))
        ref (:decision decision)
        event (fn [position type payload]
                (assoc scope "producer" "controller" "type" type "position" position
                       "eventId" (settlement/event-id record position ref)
                       "occurredAt" at "recordedAt" at "payload" payload))]
    [(event 1 "sandbox.requested"
            {"action" "cancel" "requestRef" (str operation) "intentDigest" digest
             "policyRevision" (str "policy-" (:policy-revision decision))})
     (event 2 "sandbox.decided" {"decision" "allow" "reasonCode" "authorized" "decisionRef" (str ref)})]))

(defn- ^{:stratum 0} confirm! [{:keys [db custody] :as state} scope view row event]
  (let [history (get-in row [:ledger/entry :state])
        position (get event "position")
        previous (dec position)]
    (cond
      (not (log/held? state)) nil
      (and history (= history (window/append history event))) row
      (not (or (and (zero? previous) (= store/absent row))
               (and (= 1 previous (:high history)) (= view (get-in row [:ledger/entry :projection]))))) nil
      (= {:ledger/revision position} (audit/save! db custody scope row event view))
      (let [saved (audit/load! db custody scope)
            after (get-in saved [:ledger/entry :state])]
        (when (and after (= view (get-in saved [:ledger/entry :projection]))
                   (= after (window/append after event))) saved)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish! [{:keys [db custody tenant] :as state} {:keys [operation at] :as record}]
  (let [scope {"tenantId" (str tenant) "operationId" (str operation) "version" "1.0"}
        view {:state "admitted" :action "cancel" :requestedAt at :changedAt at}
        [requested allowed] (events scope record)
        row (audit/load! db custody scope)
        first-row (confirm! state scope view row requested)
        complete (when (:ledger/entry first-row) (confirm! state scope view first-row allowed))]
    (if (and (:ledger/entry complete) (log/held? state)) operation :unavailable)))

(defn ^{:stratum 1} readable! [actor id {:keys [db custody tenant] :as state} requests]
  (let [record (some #(when (= id (:operation %)) %) requests)
        access (when record (cancellation/visible state actor (:target record) record))
        scope {"tenantId" (str tenant) "operationId" (str id) "version" "1.0"}
        row (when (= :allow access) (audit/load! db custody scope))
        history (get-in row [:ledger/entry :state])]
    (cond
      (nil? record) :not-found
      (not= :allow access) access
      (and (log/held? state) history (every? #(= history (window/append history %)) (events scope record))) id
      :else :unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request! [actor intent state requests]
  (let [result (cancellation/request! actor intent state requests)]
    (if (uuid? (:operation result)) (publish! state result) result)))
