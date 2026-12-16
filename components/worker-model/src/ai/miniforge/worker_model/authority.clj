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
   [ai.miniforge.worker-model.binding :as binding])
  (:import [java.time Instant]))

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

(defn- ^{:stratum 0} credential-live? [auth credential now]
  (or (nil? (:model/context-sha256 auth))
      (let [identity-keys [:model/acting :model/audience :model/binding]
            expires (:credential/expires-at credential)]
        (and (= (select-keys auth identity-keys) (select-keys credential identity-keys))
             (instance? Instant expires) (instance? Instant now)
             (.isAfter ^Instant expires ^Instant now)))))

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
  [{:keys [current-credential! current-lease! current-grant! clock authorize!]} credential auth proposal input id]
  (let [scope (assoc proposal :effect/id id)
        hosted? (some? (:model/context-sha256 auth))]
    (when (true? (port-call authorize! scope input))
      (let [worker (:model/binding auth)
            current (if hosted?
                      (port-call current-lease! worker (:model/acting auth))
                      (port-call current-lease! worker))]
        ;; Hosted readiness can wait on the provider. Read policy again
        ;; after observation, before the final grant and credential reads.
        (when (or (not hosted?) (true? (port-call authorize! scope input)))
          (let [principal (get-in auth [:model/acting :acting/principal-id])
                grant-id (:model/invocation-grant-id auth)
                current-grant (resolve-grant current-grant! principal id grant-id)
                held (when (and current-credential! hosted?) (port-call current-credential! credential))
                now (port-call clock)]
            (and (credential-live? auth held now)
                 (binding/live? auth current now)
                 (= grant-id (:grant/id current-grant))
                 (= :effect/spend (:grant/effect-class current-grant))
                 (grant/signed? current-grant)
                 (grant/authorized? (grant/authorize current-grant {:effect/scope scope :usage/count 1} now)))))))))

(comment ::trusted-model-authority)
