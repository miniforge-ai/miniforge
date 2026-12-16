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
(ns ai.miniforge.worker-model.authority
  "Read and recheck the trusted authority for one model effect."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model.binding :as binding]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} port-call
  [f & args]
  (try
    (apply f args)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))
    (catch Exception _
      (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-grant [lookup principal effect-id id]
  (let [g (port-call lookup id)
        constraints (:grant/constraints g)]
    (if (and (map? g) (not (anomaly/anomaly? g))
             (or (not= (str principal) (:grant/principal g))
                 (not= effect-id (get-in g [:grant/scope :effect/id]))
                 (contains? constraints :constraint/max-cost-usd)
                 (contains? constraints :constraint/max-tokens)))
      (binding/refused :unauthorized :anomalies.worker-model/model-refused)
      g)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} allowed?
  [{:keys [current-lease! current-grant! clock authorize!]} auth proposal input id]
  (let [scope (assoc proposal :effect/id id)]
    (when (true? (port-call authorize! scope input))
      (let [current (port-call current-lease! (:model/binding auth))
            principal (get-in auth [:model/acting :acting/principal-id])
            grant-id (:model/invocation-grant-id auth)
            current-grant (resolve-grant current-grant! principal id grant-id)
            now (port-call clock)]
        (and (binding/live? auth current now)
             (= grant-id (:grant/id current-grant))
             (= :effect/spend (:grant/effect-class current-grant))
             (grant/signed? current-grant)
             (grant/authorized? (grant/authorize current-grant {:effect/scope scope :usage/count 1} now)))))))

(comment ::trusted-model-authority)
