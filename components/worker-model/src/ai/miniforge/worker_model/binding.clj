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
(ns ai.miniforge.worker-model.binding
  "Build and verify the binding shared by policy, the effect store and dispatch."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.worker-model.schema :as schema]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/worker-model/messages/system.edn" :worker-model/messages))

(defn ^{:stratum 0} matching-lease?
  [{:model/keys [acting binding]} lease]
  (= [(:acting/tenant-id acting) (:acting/principal-id acting)
      (:lease/tenant-id lease) (:lease/run-id lease) (:lease/task-id lease)
      (:lease/environment-uid lease) (:lease/generation lease)]
     [(:worker/tenant-id binding) (:worker/principal-id binding)
      (:worker/tenant-id binding) (:worker/run-id binding) (:worker/task-id binding)
      (:worker/environment-uid binding) (:worker/lease-generation binding)]))

(defn ^{:stratum 0} proposal [profile authenticated input]
  (merge (select-keys authenticated [:model/audience :model/invocation-grant-id :model/binding :model/context-sha256])
         {:model/profile profile :model/input-sha256 (hash/content-hash input)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retained-effect-conflict [record]
  (when (#{:committing :unknown-outcome :succeeded :failed :reconciled} (:effect/state record))
    (anomaly/sub-anomaly :conflict :anomalies.worker-model/model-refused
                         (t :anomalies.worker-model/model-refused)
                         (select-keys record [:effect/id :effect/state]))))

(defn ^{:stratum 1} refused [type reason]
  (anomaly/sub-anomaly type reason (t reason) {}))

(defn ^{:stratum 1} live?
  [authenticated {:model/keys [lease expires-at] :as current} now]
  (and (instance? Instant now)
       (m/validate schema/current-lease current)
       (.isAfter ^Instant expires-at ^Instant now)
       (matching-lease? authenticated lease)))

(comment (matching-lease? {} {}))
