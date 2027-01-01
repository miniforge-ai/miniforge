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
(ns ai.miniforge.sandbox-mcp.inspection
  "API surface class 1. Read one delegated environment under the Sandbox service fence."
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.inspection :as inspection]
   [ai.miniforge.sandbox-mcp.rpc :as rpc]
   [clojure.string :as str])
  (:import (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scoped? [{:keys [recipient lease environment tenant owner session] :as scope}]
  (and (rpc/plain? scope) (rpc/plain? recipient) (rpc/plain? lease)
       (= #{:recipient :installation :delegation :tenant :project :environment :action :lease :owner :session}
          (set (keys scope)))
       (= :sandbox/read (:action scope))
       (= #{:kind :principal :session} (set (keys recipient)))
       (= :agent-instance (:kind recipient))
       (every? uuid? [tenant owner session environment (:project scope) (:installation scope) (:delegation scope)
                      (:principal recipient) (:session recipient) (:lease/run-id lease)])
       (= 4 (count (set [owner session (:principal recipient) (:session recipient)])))
       (= tenant (:lease/tenant-id lease)) (= environment (:lease/task-id lease))
       (pos-int? (:lease/generation lease)) (string? (:lease/environment-uid lease))
       (not (str/blank? (:lease/environment-uid lease)))
       (<= (:lease/generation lease) 9007199254740991)
       (= #{:lease/tenant-id :lease/task-id :lease/run-id :lease/generation :lease/environment-uid} (set (keys lease)))))

(defn- ^{:stratum 0} held? [^ReentrantLock fence]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} monotonic [clock]
  (let [last-at (volatile! Instant/MIN)]
    (fn []
      (let [at (clock)]
        (vreset! last-at (when (and @last-at (instance? Instant at) (not (.isBefore ^Instant at @last-at))) at))))))

(defn- ^{:stratum 0} recheck [read! initial]
  (let [limit (volatile! (:until initial))]
    (fn []
      (let [fresh (when @limit (read!))
            until (:until fresh)
            valid (and until (= (:facts initial) (:facts fresh)) (= (:view initial) (:view fresh))
                       (.isBefore ^Instant (:at fresh) @limit))]
        (boolean (vreset! limit (when valid (first (sort [@limit until])))))))))

(defn- ^{:stratum 0} inspect! [checker {:keys [scope agent operator snapshot row]}]
  (let [{:keys [environment tenant project recipient owner session lease]} scope
        object (:object row)
        actor {:checker checker :snapshot snapshot :principal agent}]
    (when (and (rpc/plain? snapshot) (= tenant (:tenant snapshot))
               (pos-int? (:revision snapshot)) (pos-int? (:mapping-revision snapshot))
               (rpc/plain? agent) (rpc/plain? operator)
               (= tenant (:principal/tenant-id agent) (:principal/tenant-id operator))
               (= :agent-instance (:principal/kind agent)) (= (:principal recipient) (:principal/id agent))
               (= :human (:principal/kind operator)) (= owner (:principal/id operator))
               (rpc/plain? row) (rpc/plain? (:lease row)) (= lease (:lease row))
               (= owner (:holder row)) (= session (:session row))
               (rpc/plain? object) (= environment (:id object)) (= project (:project object))
               (= :sandbox/environment (:kind object)) (= tenant (:tenant object))
               (= :allow (checker snapshot operator :sandbox/read object)))
      (inspection/inspect-inventory! (str environment) actor [row]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} client! [fence scope active holder command]
  (let [current (when (and (held? fence) (rpc/plain? holder) (= holder (:recipient scope))
                           (= [:inspect (str (:environment scope))] command)) @active)]
    (if (and current ((:current? current)))
      {:outcome :read :value (:view current)}
      {:outcome :refused})))

(defn- ^{:stratum 1} guard! [^ReentrantLock fence scope active read! holder body!]
  (and (rpc/plain? holder) (= holder (:recipient scope)) (.tryLock fence)
       (try
         (let [initial (when (and (nil? @active) (held? fence)) (read!))
               live? (recheck read! initial)]
           (and (some? initial)
                (try
                  (vreset! active {:current? live? :view (:view initial)})
                  (true? (body! live?))
                  (finally (vreset! active nil)))))
         (finally (.unlock fence)))))

(defn- ^{:stratum 1} read! [{:keys [current! fence checker clock]} scope]
  (let [before (when (held? fence) (clock))
        facts (when (and (instance? Instant before) (held? fence)) (current! scope))
        until (:until facts)
        view (when (and (rpc/plain? facts) (rpc/plain? (:scope facts)) (rpc/plain? (get-in facts [:scope :recipient]))
                        (rpc/plain? (get-in facts [:scope :lease])) (= scope (:scope facts))
                        (instance? Instant until) (.isBefore ^Instant before until) (held? fence))
               (inspect! checker facts))
        now (when (held? fence) (clock))]
    (when (and (rpc/plain? view) (held? fence) (instance? Instant now)
               (not (.isBefore ^Instant now before)) (.isBefore ^Instant now until))
      {:facts (dissoc facts :until) :until until :view view :at now})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind
  "Trusted embedding only. Pin one authenticated, operator-approved scope.
   Supply a shared service fence and a current! lookup that verifies the exact
   delegation, sessions, policy and active lease, returning a stable snapshot
   with its earliest expiry. Call the client only from the guarded session.
   Check current? immediately before delivery. Bound all I/O independently."
  [{:keys [fence checker clock current!] :as ports} scope]
  (when (and (instance? ReentrantLock fence) (every? fn? [checker clock current!]) (scoped? scope))
    (let [active (volatile! nil)
          read-current! (partial read! (assoc ports :clock (monotonic clock)) scope)]
      {:guard! (partial guard! fence scope active read-current!)
       :client! (partial client! fence scope active)})))

(comment (bind {} nil))
