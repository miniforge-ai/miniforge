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
(ns ai.miniforge.sandbox-lifecycle.window
  "Pure operation-local state transitions. The owner supplies the authorized
   scope, verified cursor watermark, service clock and durable retention facts."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.observation :as observation])
  (:import (java.security MessageDigest)
           (java.time Instant LocalDate ZoneOffset)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} open [scope]
  {:scope scope :revision 0 :high 0 :first 1 :events [] :seen {}})

(defn- ^{:stratum 0} digest [event]
  (let [bytes (signing/canonical-bytes event)]
    (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes)))))

(defn- ^{:stratum 0} eligible? [^Instant now event]
  ;; Keep at least one calendar year, rounding up to the next UTC midnight.
  (let [date (LocalDate/parse (subs (get event "recordedAt") 0 10))
        limit (.toInstant (.atStartOfDay (.plusDays (.plusYears date 1) 1) ZoneOffset/UTC))]
    (not (.isBefore now limit))))

(defn- ^{:stratum 0} in-scope? [state event]
  (and (map? event) (not (sorted? event)) (not (record? event)) (every? string? (keys event))
       (not (sorted? (get event "payload"))) (not (record? (get event "payload")))
       (map? (get event "payload")) (every? string? (keys (get event "payload")))
       (observation/valid? event)
       (= (:scope state) (select-keys event ["tenantId" "operationId" "version"]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} expire [state now controls]
  (if (and (instance? Instant now) (map? controls) (not (record? controls))
           (= 3 (count controls)) (= {:terminal? true :reconciling? false :hold? false} (into {} controls)))
    (let [events (:events state)
          n (count (take-while (partial eligible? now) events))]
      (assoc state :first (+ (:first state) n) :events (into [] (drop n) events)))
    state))

(defn ^{:stratum 1} append [{:keys [high seen] :as state} event]
  (when (in-scope? state event)
    (let [id (get event "eventId")
          source (get event "sourceEnvironmentId")
          pin (digest event)]
      (if-let [old (get seen id)]
        (when (= old pin) state)
        (when (and (= (inc high) (get event "position"))
                   (or (nil? (:source state)) (= (:source state) source)))
          (cond-> (-> state (assoc :source source) (update :high inc)
                      (update :events conj event) (assoc-in [:seen id] pin))
            ;; Preserve the clock needed to reproduce a delayed admission's digest.
            (and (zero? high) (= "sandbox.requested" (get event "type"))
                 (not= (get event "occurredAt") (get event "recordedAt")))
            (assoc :request-recorded-at (get event "recordedAt"))))))))

(defn- ^{:stratum 1} contiguous? [state position event]
  (and (in-scope? state event) (= position (get event "position"))
       (= (get-in state [:seen (get event "eventId")]) (digest event))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} page [{:keys [first high events] :as state} cursor limit allowed?]
  (cond
    (not (true? (allowed? (:scope state)))) :forbidden
    (not (and (nat-int? high) (pos-int? first) (vector? events) (map? (:seen state)))) :resync
    (not (and (int? cursor) (<= 0 cursor high) (pos-int? limit))) :invalid
    (not= (count events) (- (inc high) first)) :resync
    (< (inc cursor) first) {:expired first}
    :else
    (let [n (min limit (- high cursor))
          offset (- (inc cursor) first)
          items (into [] (subvec events offset (+ offset n)))]
      (cond
        (not (every? true? (map (partial contiguous? state) (iterate inc (inc cursor)) items))) :resync
        (not (every? #(true? (allowed? %)) items)) :forbidden
        :else {:events items :through (+ cursor n)}))))
