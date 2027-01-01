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
(ns ai.miniforge.agent-environment.recovery
  "Identify the reserved provider independently from permission to reconcile."
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} identity-of [provider]
  (if (satisfies? protocol/RecoveryBinding provider)
    (protocol/recovery-binding provider)
    :recovery/unbound))

(defn ^{:stratum 0} valid? [pin]
  (or (= pin :recovery/unbound) (and (string? pin) (re-matches #"[a-f0-9]{64}" pin))))

(defn ^{:stratum 0} matches? [pin entry]
  (or (nil? entry)
      (if (= pin :recovery/unbound)
        (not (contains? entry :entry/recovery-binding))
        (= pin (:entry/recovery-binding entry)))))

(defn ^{:stratum 0} bound [entry pin]
  (cond-> entry (not= pin :recovery/unbound) (assoc :entry/recovery-binding pin)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} permitted? [{:controller/keys [provider authorize-recovery?]} acting entry]
  (let [pin (identity-of provider)
        scope {:binding pin :request (:entry/request entry)
               :generation (:entry/generation entry) :grant-id (:entry/grant-id entry)}]
    (and (valid? pin) (matches? pin entry)
         (or (= pin :recovery/unbound)
             (and (fn? authorize-recovery?) (true? (authorize-recovery? acting scope)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe! [c acting entry target verified?]
  (let [allowed? #(permitted? c acting entry)
        before? (allowed?)
        seen (when (and before? (not verified?)) (protocol/observe (:controller/provider c) target))]
    (if (and before? (allowed?))
      seen
      (refusal/reason-anomaly :anomalies.agent-environment/grant-denied {}))))

(comment (valid? :recovery/unbound))
