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
(ns ai.miniforge.llm.destination
  "Current tenant and account records at the class 1 EDN boundary."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.llm.destination-spec :as spec]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client.backend-registry :as registry]
   [ai.miniforge.llm.protocols.impl.llm-client.http-backend :as http]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} current? [^Instant now {:keys [valid-from valid-until]}]
  (and (not (.isBefore now valid-from)) (.isBefore now valid-until)))

(defn- ^{:stratum 0} effective-endpoint [target runtime]
  (let [backend (get registry/backends (:backend target))]
    (cond
      (:api-endpoint backend) (http/request-endpoint backend target runtime)
      (:requires-cli? backend) (:observed-endpoint runtime))))

(defn- ^{:stratum 0} descriptor [{:keys [bindings verified-providers]} target]
  (let [{:keys [tenant-id binding-id account-ref backend model]} target
        record (get bindings [tenant-id binding-id])
        provider (get verified-providers [tenant-id account-ref backend model])]
    {:binding record :provider provider}))

(defn- ^{:stratum 0} ineligible [reason]
  (anomaly/sub-anomaly :unauthorized :anomalies.llm/ineligible-destination
                       (msg/system :anomaly/ineligible-destination {:reason reason}) {:reason reason}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolve-current [candidate target runtime now]
  (let [{:keys [binding provider]} candidate]
    (cond
      (not (m/validate spec/DestinationDescriptor candidate)) (ineligible :unverified)
      (not= target (:target binding)) (ineligible :binding-mismatch)
      (not= (:provider-revision binding) (:revision provider)) (ineligible :provider-revision)
      (not (every? (partial current? now) [binding provider])) (ineligible :stale)
      (not= (:endpoint provider) (effective-endpoint target runtime)) (ineligible :endpoint-mismatch)
      (not= (:endpoint provider) (get runtime :observed-endpoint (:endpoint provider))) (ineligible :route-change)
      :else {:destination candidate :binding-digest (hash/content-hash candidate)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-model-destination [catalog target runtime now]
  (cond
    (not (m/validate spec/Target target)) (ineligible :invalid-target)
    (not (m/validate spec/Moment now)) (ineligible :invalid-time)
    (not (map? catalog)) (ineligible :missing-catalog)
    (not (map? runtime)) (ineligible :missing-runtime)
    :else (resolve-current (descriptor catalog target) target runtime now)))

(comment
  (resolve-model-destination {} {} {} (Instant/now)))
