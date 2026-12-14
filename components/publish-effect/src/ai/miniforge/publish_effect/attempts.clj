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

(defn- ^{:stratum 0} open? [{:effect/keys [state]}]
  (contains? fx/reconcilable-states state))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settle!
  "`attempt` when its outcome is known. Otherwise the same attempt after the
   service said, by the operation's key, what became of it, or after another
   process settled it in the meantime. An anomaly when the service did not
   say; the attempt then stays open."
  [{:keys [directory clock]} service operation {:effect/keys [id proposal] :as attempt}]
  (if (open? attempt)
    (anomaly/let-ok [seen (service/observation service operation (:publish/payload-hash proposal))]
      (let [answer   (fx/reconcile! directory attempt (constantly seen) (clock))
            recorded (if (anomaly/anomaly? answer) (fx/read-record directory id) answer)]
        (if (or (nil? recorded) (open? recorded)) answer recorded)))
    attempt))

(defn ^{:stratum 1} history
  "The records of the attempts at `operation`, the first one first, or an
   anomaly when one cannot be read. Only the last can be open: another is
   made only when the service did not apply the one before."
  [{:keys [directory]} operation]
  (loop [found []]
    (let [attempt (fx/read-record directory (fx/attempt-id (basis operation) (count found)))]
      (cond
        (anomaly/anomaly? attempt) attempt
        (nil? attempt)             found
        :else                      (recur (conj found attempt))))))

(defn ^{:stratum 1} next-id
  "The id of the attempt at `operation` that follows `made` others, or an
   anomaly when it has had as many as it may. Another process may have made
   that attempt by now; its record then shows it."
  [{:keys [directory]} operation made]
  (anomaly/let-ok [_ (fx/free-attempt-id directory (basis operation))]
    (fx/attempt-id (basis operation) made)))

(comment
  (history {:directory "/tmp/effects"} {:operation/key (random-uuid)}))
