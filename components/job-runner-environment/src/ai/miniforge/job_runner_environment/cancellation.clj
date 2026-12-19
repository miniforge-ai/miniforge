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
(ns ai.miniforge.job-runner-environment.cancellation
  "Provider-control adapter for an attached, durable hosted placement."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner-environment.cancellation-binding :as binding]
   [ai.miniforge.job-runner-environment.cancellation-effect :as effect]
   [ai.miniforge.job-runner-environment.cancellation-receipt :as receipt]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} apply-control! [{:keys [with-current-placement!] :as options} binding]
  (if-let [identity (when (nat-int? (:control/observed-job-revision binding)) (binding/identity-for binding))]
    (or (with-current-placement! binding (partial effect/apply-placement! options identity)) (binding/unavailable))
    (binding/stale)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ports
  [{:keys [environment authority receipt-store receipt-store-pin with-current-placement! supervised-outcome-fencing?] :as options}]
  (if (and (env/durable-lease-store? environment) (ledger/durable? receipt-store)
           (satisfies? store/ConfirmEntry receipt-store)
           (every? fn? ((juxt :lease-store-pin! :close-placement! :revoke-credential! :finish-placement!) authority))
           (fn? with-current-placement!)
           (or (not (true? supervised-outcome-fencing?))
               (every? fn? ((juxt :record-placement-outcome! :reconcile-placement-outcome!) authority))))
    (anomaly/let-ok [pinned (ledger/pin-store receipt-store receipt-store-pin)]
      {:read-control-proof! (partial receipt/read-proof pinned (partial effect/settled? options) supervised-outcome-fencing?)
       :apply-provider-control! (partial apply-control! (assoc options :receipt-store pinned))})
    (binding/unavailable)))

(comment (ports {}))
