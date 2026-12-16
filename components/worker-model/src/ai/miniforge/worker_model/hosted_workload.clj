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
(ns ai.miniforge.worker-model.hosted-workload
  "The live worker-session grant and the credential bound to it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} session-grant [{:keys [clock grant-directory]} {:model/keys [binding]}]
  (let [id (:worker/grant-id binding)
        scope (select-keys binding [:worker/tenant-id :worker/run-id :worker/task-id])]
    (anomaly/let-ok [record (grant/current grant-directory id)
                     signed? (grant/check-signature record)]
      (when (and (= id (:grant/id record))
                 (= :effect/spend (:grant/effect-class record))
                 (= (str (:worker/principal-id binding)) (:grant/principal record))
                 signed?
                 (not-any? #(contains? (:grant/constraints record) %) [:constraint/max-cost-usd :constraint/max-tokens])
                 (grant/authorized? (grant/authorize record {:effect/scope scope :usage/count 1} (clock))))
        record))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} current [options token]
  (anomaly/let-ok [identity (credential/identify options token)]
    (when identity
      (anomaly/let-ok [allowed? (session-grant options identity)]
        (when allowed? (credential/identify options token))))))

(defn ^{:stratum 1} issue! [options acting binding profile]
  (anomaly/let-ok [allowed? (session-grant options {:model/binding binding})]
    (if allowed?
      (credential/issue! options acting binding profile)
      (credential/denied))))

(comment ::current-workload)
