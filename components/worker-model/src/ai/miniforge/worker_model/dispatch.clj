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
(ns ai.miniforge.worker-model.dispatch
  "Perform and report one claimed model effect."
  (:require
   [ai.miniforge.worker-model.authority :as authority]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.schema :as schema]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} exact?
  [grant-id proposal record]
  (and (= :effect/spend (:effect/class record))
       (= grant-id (:effect/grant-id record))
       (= proposal (:effect/proposal record))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-claimed!
  [ports profile hosted? auth proposal input id output record]
  (if (and (exact? (:model/invocation-grant-id auth) proposal record)
           (or hosted? (authority/allowed? ports auth proposal input id)))
    (let [call (assoc (select-keys profile [:model/destination :model/id]) :model/input input)
          result (authority/port-call (:generate! ports) call)
          provider-id (:model/provider-id result)
          confirmed? (m/validate schema/result result)]
      (when confirmed? (vreset! output result))
      (cond-> {:effect/outcome (if confirmed? :succeeded :unknown-outcome)}
        (m/validate schema/provider-id provider-id)
        (assoc :effect/observed {:model/provider-id provider-id})))
    {:effect/outcome :failed
     :effect/failure (binding/t :anomalies.worker-model/model-refused)}))

(comment ::model-provider-dispatch)
