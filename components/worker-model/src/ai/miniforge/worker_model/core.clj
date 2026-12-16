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
(ns ai.miniforge.worker-model.core
  "Execute one prepared model effect inside trusted Miniforge."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.worker-model.authority :as authority]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.schema :as schema]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exact?
  [grant-id proposal record]
  (and (= :effect/spend (:effect/class record))
       (= grant-id (:effect/grant-id record))
       (= proposal (:effect/proposal record))))

(defn- ^{:stratum 0} input-valid? [ports profile request]
  (and (m/validate schema/ports ports)
       (m/validate schema/profile profile)
       (m/validate schema/request request)
       (<= (count (:model/input request)) (:model/max-input-chars profile))
       (schema/utf8-text? (:model/input request))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} execute-claimed!
  [ports profile credential auth proposal input id output record]
  (if (and (exact? (:model/invocation-grant-id auth) proposal record)
           (authority/allowed? ports credential auth proposal input id))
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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke!
  [{:keys [effect-directory authenticate! current-grant! clock] :as ports}
   profile credential {:model/keys [effect-id input] :as request}]
  (if-not (input-valid? ports profile request)
    (binding/refused :invalid-input :anomalies.worker-model/invalid-request)
    (let [auth (authority/port-call authenticate! credential effect-id)]
      (cond
        (and (anomaly/anomaly? auth) (not= :unauthorized (:anomaly/type auth)))
        (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)
        (not (m/validate schema/authenticated auth))
        (binding/refused :unauthorized :anomalies.worker-model/model-refused)
        :else
        (let [proposal (binding/proposal profile auth input)
              grant-id (:model/invocation-grant-id auth)
              record (effect/read-record effect-directory effect-id)]
          (cond
            (anomaly/anomaly? record) record
            (not (exact? grant-id proposal record))
            (binding/refused :unauthorized :anomalies.worker-model/model-refused)
            :else
            (let [output (volatile! nil)
                  principal (get-in auth [:model/acting :acting/principal-id])
                  answer (effect/commit-current! effect-directory effect-id grant-id
                                                 (partial authority/resolve-grant current-grant! principal effect-id)
                                                 clock
                                                 (partial execute-claimed! ports profile credential auth proposal input effect-id output))]
              (if (= :succeeded (:effect/state answer))
                (assoc @output :model/effect-id effect-id)
                answer))))))))

(comment (invoke! {} {} nil {}))
