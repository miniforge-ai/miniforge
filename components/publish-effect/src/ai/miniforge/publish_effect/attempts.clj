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
  "The durable record of every attempt at an operation. An attempt is
   recorded before it is sent, under an id that comes from the operation's
   key and the attempt's number. So any later process finds it, and two
   that start the same attempt collide on its record."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.service :as service]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} basis [{:operation/keys [key]}]
  [:effect/publish key])

(defn ^{:stratum 0} settle!
  "`attempt` when its outcome is known. Otherwise the same attempt after the
   service said, by the operation's key, what became of it, or an anomaly
   when it did not say; the attempt then stays open."
  [{:keys [directory clock]} service operation {:effect/keys [state proposal] :as attempt}]
  (if (contains? fx/reconcilable-states state)
    (anomaly/let-ok [seen (service/observation service operation (:publish/payload-hash proposal))]
      (fx/reconcile! directory attempt (constantly seen) (clock)))
    attempt))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} latest
  "The record of the last attempt at `operation`, nil when there is none, or
   an anomaly when one cannot be read. Only the last can be open: another is
   made only when the service did not apply the one before."
  [{:keys [directory]} operation]
  (loop [n 0, found nil]
    (let [attempt (fx/read-record directory (fx/attempt-id (basis operation) n))]
      (cond
        (anomaly/anomaly? attempt) attempt
        (nil? attempt)             found
        :else                      (recur (inc n) attempt)))))

(defn ^{:stratum 1} next-id
  "The id of the next attempt at `operation`, or an anomaly when it has had
   as many as it may."
  [{:keys [directory]} operation]
  (fx/free-attempt-id directory (basis operation)))

(comment
  (latest {:directory "/tmp/effects"} {:operation/key (random-uuid)}))
