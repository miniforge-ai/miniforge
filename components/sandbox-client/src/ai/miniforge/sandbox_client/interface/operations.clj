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
(ns ai.miniforge.sandbox-client.interface.operations
  "API surface class 2. Local operation client."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.operations :as operations]
   [ai.miniforge.sandbox-client.request :as request]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle])
  (:import (java.nio.file Path)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [m]
  (and (map? m) (not (sorted? m)) (not (record? m))))

(defn- ^{:stratum 0} wire [limit command]
  (when (and (vector? command) (<= 1 (count command) 4))
    (let [[verb _ _ position] command]
      (case verb
        (:create :plan :clone :reset :cancel)
        (let [path (request/write-path command)
              body (peek command)
              copy (when (and path (bytes? body) (<= (alength ^bytes body) limit)) (aclone ^bytes body))]
          (when (and copy (not (anomaly/anomaly? (lifecycle/decode-mutation path [(peek (pop command))] limit copy))))
            (conj (pop command) copy)))
        (:list :doctor) (when (= 1 (count command)) command)
        (:capabilities :catalog :status :inspect :activity) (when (request/read-path command) command)
        :events (when-let [args (case (count command)
                                  2 command
                                  4 (when (and (nat-int? position) (<= position 9007199254740991)) (pop command))
                                  nil)]
                  (when (request/read-path args) args))
        nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} configured? [{:keys [pins limit profile enrollment send! path]}]
  (and (pos-int? limit) (fn? send!) (instance? Path path)
       (or (nil? profile) (#{:isolation/shared-kernel :isolation/dedicated-kernel} profile))
       (plain? pins) (= 3 (count pins)) (request/reference? (:target pins))
       (plain? enrollment) (plain? (:identity/principal enrollment)) (plain? (:identity/tenant enrollment))
       (= (:operator pins) (str (get-in enrollment [:identity/principal :principal/id])))
       (= (:tenant pins) (str (get-in enrollment [:identity/tenant :tenant/id])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke!
  "Supply trusted enrollment and service pins. The transport must authenticate
   the peer, disable retries and redirects, validate headers and limit bytes.
   [:doctor] checks compatibility with the configured isolation profile
   using discovery only. It does not establish readiness or grant access.
   A ready create, reset or clone requires a bounded read of its history.
   Supply :action-receipt! to look up the independently authenticated
   :pins, :operation UUID and :action by service pins and operation UUID.
   A reset or clone also needs the admitted revisions and result proof.
   Missing evidence leaves the outcome uncertain.
   :verified confirms that operation only. Check live access separately.
   No mutation is retried. A resumed event command carries the prior position."
  [settings command]
  (try
    (cond
      (.isInterrupted (Thread/currentThread)) {:outcome :interrupted}
      (not (and (plain? settings) (configured? settings))) {:outcome :configuration}
      (and (vector? command) (= [:doctor] command) (nil? (:profile settings))) {:outcome :configuration}
      :else (if-let [request (wire (:limit settings) command)]
              (operations/invoke! (assoc settings :sign! client/enrolled-request) command request)
              {:outcome :invalid}))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) {:outcome :interrupted})
    (catch Exception _
      {:outcome (if (.isInterrupted (Thread/currentThread)) :interrupted :unavailable)})))
