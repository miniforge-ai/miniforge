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
(ns ai.miniforge.publish-effect.attempts
  "The durable record of every attempt at an operation, and what the service
   says became of them. An attempt is recorded before it is sent, under an id
   that comes from the operation's key and the attempt's number, so any later
   process finds it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.messages :as msg]
   [ai.miniforge.publish-effect.outcome :as outcome]
   [ai.miniforge.publish-effect.service :as service]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} basis [{:operation/keys [key]}]
  [:effect/publish key])

(defn- ^{:stratum 0} unusable
  "The anomaly for an operation whose attempt records do not say which was
   its last; `message` names why."
  [message {:operation/keys [key]}]
  (anomaly/anomaly :fault (msg/t message) {:operation/key key}))

(defn- ^{:stratum 0} settle!
  "Put `seen`, what the service says, in the record of `latest`, when that
   attempt's outcome was open. Returns nil, or the anomaly that stopped it."
  [{:keys [directory clock]} {:effect/keys [state] :as latest} seen]
  (when (contains? fx/reconcilable-states state)
    (fx/reconcile! directory latest (constantly seen) (clock))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observed!
  "What the service says became of `operation`, see `service/observation`,
   or an anomaly. It holds for every attempt so far. When the outcome of
   `latest`, the last one, was open, its record gets that answer."
  [effects service operation latest]
  (anomaly/let-ok [seen (service/observation service operation)
                   _    (settle! effects latest seen)]
    seen))

(defn ^{:stratum 1} latest
  "The record of the last attempt at `operation`, or nil when there is none.
   An anomaly when the store cannot say which that is: what it holds for an
   attempt does not read as a record, or an attempt has none while a later
   one has. The next attempt would take the missing one's id, and be read as
   the earlier of the two."
  [{:keys [directory]} operation]
  (let [slots    (mapv #(fx/read-record directory %) (fx/attempt-ids (basis operation)))
        held     (remove nil? slots)
        recorded (take-while some? slots)]
    (cond
      (not-every? fx/valid? held)          (unusable :operation/record-invalid operation)
      (not= (count held) (count recorded)) (unusable :operation/history-incomplete operation)
      :else                                (last recorded))))

(defn ^{:stratum 1} next-id
  "The id of the next attempt at `operation`, or an anomaly when it has had
   as many as it may."
  [{:keys [directory]} operation]
  (fx/free-attempt-id directory (basis operation)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ask!
  "Ask the service what became of `operation`, whose last attempt is
   `latest`. Returns the outcome, or nil when the service has not applied it.
   The outcome is unknown when the service does not say; `stopped` is then
   why a later attempt was not sent, if there was one."
  ([effects service operation latest]
   (ask! effects service operation latest nil))
  ([effects service operation latest stopped]
   (let [seen  (observed! effects service operation latest)
         error (:anomaly/message seen)]
     (cond
       (not (anomaly/anomaly? seen)) (outcome/known operation seen)
       (nil? stopped)                (outcome/unresolved operation error)
       :else (outcome/outcome operation :unknown (msg/t :write/earlier-unknown {:stopped stopped :error error}))))))

(comment
  (latest {:directory "/tmp/effects"} {:operation/key (random-uuid)}))
