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
(ns ai.miniforge.sandbox-admission.dispatch
  "Hold operation ownership through one guarded handoff or reconciliation."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.sandbox-admission.acquisition :as acquisition]
   [ai.miniforge.sandbox-admission.provision :as provision]
   [ai.miniforge.sandbox-admission.registry :as registry])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} under-lock! [{:keys [directory] :as ports} tx inspect! run!]
  (grant/with-admission! directory [(:effect/grant-id tx)]
    #(inspect! (partial provision/accept! ports tx run!))))

(defn- ^{:stratum 0} reconcile-owned! [{:keys [ledger directory clock]} {:keys [grant-id operation-id tenant target worker before?]} probe!]
  (let [effects (str directory "/effects")]
    (anomaly/let-ok [row (registry/confirmed-read! ledger [:sandbox/root operation-id])
                     tx (effect/read-record effects operation-id)
                     proposal (:effect/proposal tx)
                     recorded (:effect/grant-id tx)
                     now (clock)]
      (if (and (instance? Instant now) (= 1 (:ledger/revision row))
               (= :effect/provision (:effect/class tx))
               (= operation-id (:effect/id tx) (get-in proposal [:sandbox/intent :operation-id]))
               (uuid? recorded)
               (= (:ledger/entry row) {:grant-id recorded :proposal proposal})
               (if grant-id
                 (= grant-id recorded)
                 (and (= tenant (:environment/tenant-id proposal) (get-in proposal [:sandbox/intent :actor :tenant]))
                      (= target (:sandbox/target proposal))))
               (or (not worker)
                   (= {:ledger/revision 1 :ledger/entry (assoc worker :grant-id recorded)}
                      (registry/confirmed-read! ledger [:sandbox/worker operation-id])))
               (provision/bound-decision? tx))
        (anomaly/let-ok [settled (if (effect/terminal-states (:effect/state tx))
                                   tx
                                   (effect/reconcile! effects tx (partial acquisition/observe probe! tx before?) now))]
          (if (or (= :failed (:effect/state settled)) (acquisition/unsent? settled)
                  (and (or (= :succeeded (:effect/state settled)) (true? (:effect/matched? settled)))
                       (acquisition/acquisition tx (:effect/observed settled))))
            (effect/confirm-unowned! effects settled)
            (registry/refusal :unavailable :unavailable)))
        (registry/refusal :unauthorized :refused)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} commit-owned! [{:keys [ledger directory clock] :as ports}
                                    {:keys [grant-id operation-id worker]} inspect! final! start! observe!]
  (let [effects (str directory "/effects")]
    (anomaly/let-ok [row (registry/confirmed-read! ledger [:sandbox/root operation-id])
                     pin (:ledger/entry row)
                     tx (effect/read-record effects operation-id)]
      (if (and (= operation-id (:effect/id tx))
               (= grant-id (:grant-id pin) (:effect/grant-id tx))
               (= :effect/provision (:effect/class tx))
               (provision/bound-decision? tx)
               (= (:proposal pin) (:effect/proposal tx))
               (acquisition/claimable? ledger operation-id grant-id worker))
        (let [locked! (partial under-lock! ports tx)
              admit! (fn [claim!] (locked! inspect! (fn [g until] (claim! g (constantly {:admission/expires-at until})))))
              launch! (fn [go!]
                        ;; The handoff preserves the attempt once go! has run.
                        (let [result (locked! final! (fn [_ _] (go!)))]
                          (if (anomaly/anomaly? result) {:effect/outcome :failed} result)))
              run! (fn [claimed]
                     (let [receipt! (fn [handle]
                                      (when-let [answer (acquisition/acquisition claimed (observe! handle))]
                                        {:effect/outcome :succeeded :effect/observed answer}))]
                       (effect/call-with-provider-handoff! launch! #(start! (:effect/proposal claimed)) receipt!)))]
          (effect/commit-guarded! effects tx clock admit! run!))
        (registry/refusal :unauthorized :refused)))))

(defn ^{:stratum 1} reconcile! [ports prepared probe!]
  (grant/with-admission! (:directory ports) [(:operation-id prepared)]
    #(reconcile-owned! ports prepared probe!)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover! [ports locator probe!]
  (let [settled (reconcile! ports locator probe!)
        id (:operation-id locator)]
    (cond
      (or (anomaly/anomaly? settled) (not= id (:effect/id settled)))
      (registry/refusal :unavailable :unavailable)

      (or (= :failed (:effect/state settled)) (acquisition/unsent? settled)) {:operation-id id :outcome :failed}
      (acquisition/acquisition settled (:effect/observed settled))
      (cond-> {:operation-id id :outcome :acquired :observation (:effect/observed settled)}
        (:worker locator) (assoc :owner (get-in settled [:effect/proposal :sandbox/intent :actor :principal])))
      :else (registry/refusal :unavailable :unavailable))))

(defn ^{:stratum 2} commit! [ports prepared inspect! final! start! observe!]
  (let [{:keys [operation-id grant-id]} prepared]
    (if (= operation-id grant-id)
      (registry/refusal :invalid-input :invalid)
      (grant/with-admission! (:directory ports) [operation-id]
        #(commit-owned! ports prepared inspect! final! start! observe!)))))
