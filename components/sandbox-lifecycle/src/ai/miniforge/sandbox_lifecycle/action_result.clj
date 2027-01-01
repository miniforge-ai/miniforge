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
(ns ai.miniforge.sandbox-lifecycle.action-result
  "Reconcile a claimed orders action against an independent result."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.action-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.action-record :as record]
   [ai.miniforge.sandbox-lifecycle.inspection-schema :as schema]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.service :as service]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [^ReentrantLock fence]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} checked-clock [clock]
  (let [last-time (volatile! nil)]
    (fn []
      (let [now (clock)
            prior @last-time]
        (if (and (instance? Instant now)
                 (or (nil? prior) (and (instance? Instant prior) (not (.isBefore ^Instant now prior)))))
          (vreset! last-time now)
          (do (vreset! last-time :invalid) nil))))))

(defn- ^{:stratum 0} track-deadline [confirm! deadline]
  (fn [object]
    (let [result (confirm! object)]
      (vreset! deadline (get-in result [:active :environment/expires-at]))
      result)))

(defn- ^{:stratum 0} target? [id item {:keys [target lease project]}]
  (let [source (:lease item)]
    (case (:action item)
      :sandbox/reset (and (nil? project) (= id target) (= source lease))
      :sandbox/clone
      (and (map? lease) (not (record? lease)) (not (sorted? lease)) (schema/lease? lease)
           (= project (get-in item [:request :body "arguments" "destinationProject"]))
           (= 1 (:lease/generation lease)) (= target (str (:lease/task-id lease))) (not= id target)
           (= (:lease/tenant-id source) (:lease/tenant-id lease))
           (every? #(not= (get source %) (get lease %)) [:lease/run-id :lease/task-id :lease/environment-uid]))
      false)))

(defn- ^{:stratum 0} event [scope {:keys [identity operation-id correlation action]} proof pos at]
  (let [{:keys [verifier evidence source target status]} proof
        ;; Reproduce the event ID only for the same protected observation.
        key [:sandbox/orders-result-v1 (:tenant identity) operation-id correlation pos proof]
        event-id (java.util.UUID/nameUUIDFromBytes (signing/canonical-bytes key))
        payload (case pos
                  3 {"from" "admitted" "to" "verifying" "revision" 2 "attemptRef" (str correlation)}
                  4 {"verifierRef" (str verifier) "evidenceRef" (str evidence)
                     "checkId" "orders-local-v1" "status" (name status)}
                  5 {"from" "verifying" "to" (if (= :passed status) "ready" "failed")
                     "revision" 3 "attemptRef" (str correlation)})]
    (cond-> (assoc scope "type" (if (= 4 pos) "sandbox.verified" "sandbox.transition")
                   "position" pos "eventId" (str event-id)
                   "occurredAt" at "recordedAt" at "producer" "controller"
                   "environmentId" target "payload" payload)
      (= :sandbox/clone action) (assoc "sourceEnvironmentId" source))))

(defn- ^{:stratum 0} view [{:keys [action requested-at]} {:keys [source target status]} high times]
  (let [result (if (= :passed status) "ready" "failed")
        display {:action (name action) :requestedAt requested-at}]
    (if (= 2 high)
      (cond-> (assoc display :state "admitted" :changedAt requested-at)
        (= :sandbox/reset action) (assoc :environmentId source))
      (assoc display :state (if (= 5 high) result "verifying") :environmentId target
             :changedAt (get times (if (= 5 high) 4 2))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [id item proof]
  (and (map? proof) (not (record? proof)) (not (sorted? proof))
       (= #{:operation :attempt :digest :source :project :target :lease :verifier :evidence :status}
          (set (keys proof)))
       (string? id) (= id (:source proof)) (= (:operation-id item) (:operation proof))
       (= (:correlation item) (:attempt proof)) (= (:digest item) (:digest proof))
       (uuid? (:verifier proof)) (uuid? (:evidence proof)) (#{:passed :failed} (:status proof))
       (target? id item proof)))

(defn- ^{:stratum 1} save! [{:keys [scope item proof clock deadline pos fence]} db custody row]
  (let [{:keys [state projection]} (:ledger/entry row)
        {:keys [high events revision]} state
        now (clock)
        times (mapv #(get % "recordedAt") events)
        stamps (conj times (str now))
        expected #(event scope item proof % (get stamps (dec %)))]
    (when (and (instance? Instant now) (instance? Instant deadline) (.isBefore ^Instant now deadline)
               (journal/decided? row scope (:source proof) item now)
               (or (= high pos) (= high (dec pos)))
               (= revision (case high 2 1 (3 4) 2 5 3))
               (settlement/ordered? (into [(:requested-at item)] stamps))
               (= (view item proof high stamps) projection)
               (every? #(= (expected %) (get events (dec %))) (range 3 (inc high)))
               (held? fence))
      (audit/save! db custody scope row (expected pos) (view item proof pos stamps)))))

(defn- ^{:stratum 1} finished? [row scope item proof now]
  (let [{:keys [state projection]} (:ledger/entry row)
        {:keys [high events revision]} state
        times (mapv #(get % "recordedAt") events)
        expected #(event scope item proof % (get times (dec %)))]
    (and (= high 5) (= revision 3) (= :passed (:status proof))
         (journal/decided? row scope (:source proof) item now)
         (settlement/ordered? (into [(:requested-at item)] (conj times (str now))))
         (= (view item proof high times) projection)
         (every? #(= (expected %) (get events (dec %))) [3 4 5]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} receipt! [{:keys [actor fence observe-result!] :as ports} journal op]
  (try+
    (let [read! #(record/authorized! ports journal op)
          item (read!)
          id (second (schema/action-path (:request item)))
          scope {"version" "1.0" "tenantId" (str (get-in item [:identity :tenant])) "operationId" (str op)}
          proof (when (and (map? item) (held? fence)) (observe-result! item))
          now (when (and proof (held? fence)) ((:clock actor)))
          snapshot! #(audit/load! % (:custody journal) scope)]
      (when (and (instance? Instant now) (held? fence) (matches? id item proof)
                 (finished? (service/with-pinned! journal snapshot!) scope item proof now)
                 (held? fence) (= item (read!)) (held? fence))
        (assoc (select-keys proof [:operation :attempt :source :target :digest :evidence :verifier :status])
               :action (:action item) :request (:task-id item)
               :mapping-revision (:mapping-revision item) :revision (:revision item))))
    (catch java.io.IOException _ nil)))

(defn ^{:stratum 2} complete! [{:keys [actor fence observe-result!] :as ports} journal row op step]
  (try+
    (let [clock (checked-clock (:clock actor))
          deadline (volatile! nil)
          timed (assoc ports :actor (assoc actor :clock clock :confirm! (track-deadline (:confirm! actor) deadline)))
          check! #(record/confirm! timed journal row op :settle)
          item (check!)
          proof (when item (observe-result! item))
          id (str (get-in row [:object :id]))
          scope {"version" "1.0" "operationId" (str op) "tenantId" (str (get-in item [:identity :tenant]))}
          pos (case step :begin 3 :observe 4 :finish 5)
          checked (and item (held? fence) (matches? id item proof) (= item (check!)))
          context {:scope scope :item item :proof proof :clock clock :deadline @deadline :pos pos :fence fence}]
      (when (and checked (held? fence)
                 (= {:ledger/revision pos} (service/change! journal scope (partial save! context)))
                 (held? fence))
        pos))
    (catch java.io.IOException _ nil)))

(comment (held? (ReentrantLock.)))
