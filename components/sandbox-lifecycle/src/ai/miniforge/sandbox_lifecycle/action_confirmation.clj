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
(ns ai.miniforge.sandbox-lifecycle.action-confirmation
  "Check an authenticated local reset or clone history after bounded decoding."
  (:require [ai.miniforge.sandbox-lifecycle.settlement :as settlement]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} action-length 5)

(defn- ^{:stratum 0} id? [s]
  (and (string? s) (= 36 (count s)) (some? (parse-uuid s)) (= s (str (parse-uuid s)))))

(defn- ^{:stratum 0} allowed? [attempt payload]
  (= {"decision" "allow" "reasonCode" "authorized" "decisionRef" attempt} payload))

(defn- ^{:stratum 0} matches? [receipt action target events]
  (let [source (get-in events [0 "sourceEnvironmentId"])
        request (get-in events [0 "payload"])
        decision (get-in events [1 "payload"])
        proof (get-in events [3 "payload"])]
    (and (map? receipt) (not (record? receipt)) (not (sorted? receipt))
         (every? uuid? ((juxt :operation :attempt :request :evidence :verifier) receipt))
         (= (:operation receipt) (parse-uuid (get-in events [0 "operationId"])))
         (= (:action receipt) (case action "clone" :sandbox/clone "reset" :sandbox/reset))
         (= :passed (:status receipt))
         (= (:source receipt) (or source target)) (= (:target receipt) target)
         (= (str (:request receipt)) (get request "requestRef"))
         (pos-int? (:mapping-revision receipt)) (pos-int? (:revision receipt))
         (= (str "policy-" (:mapping-revision receipt) "-relations-" (:revision receipt))
            (get request "policyRevision"))
         (= (:digest receipt) (get request "intentDigest"))
         (= (str (:attempt receipt)) (get decision "decisionRef"))
         (= (str (:verifier receipt)) (get proof "verifierRef"))
         (= (str (:evidence receipt)) (get proof "evidenceRef")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} binding? [action target events]
  (let [copy? (= action "clone")
        source (get-in events [0 "sourceEnvironmentId"])]
    (and (id? target) (if copy? (and (id? source) (not= target source)) (nil? source))
         (every? #(and (= "controller" (get % "producer"))
                       (not (contains? % "leaseGeneration"))
                       (= source (get % "sourceEnvironmentId"))
                       (= (when (or (not copy?) (> (get % "position") 2)) target)
                          (get % "environmentId"))) events))))

(defn- ^{:stratum 1} sequence? [action events]
  (let [[request decision begin proof end] (mapv #(get % "payload") events)
        attempt (get decision "decisionRef")]
    (and (= ["sandbox.requested" "sandbox.decided" "sandbox.transition" "sandbox.verified" "sandbox.transition"]
            (mapv #(get % "type") events))
         (= action (get request "action")) (id? (get request "requestRef"))
         (re-matches #"policy-[1-9][0-9]*-relations-[1-9][0-9]*" (get request "policyRevision"))
         (id? attempt) (allowed? attempt decision)
         (= begin {"from" "admitted" "to" "verifying" "revision" 2 "attemptRef" attempt})
         (= "passed" (get proof "status")) (= "orders-local-v1" (get proof "checkId"))
         (id? (get proof "evidenceRef")) (id? (get proof "verifierRef"))
         (= end {"from" "verifying" "to" "ready" "revision" 3 "attemptRef" attempt}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} result [snapshot {:strs [events nextCursor]} receipt]
  (let [{:strs [action state environmentId requestedAt changedAt cursor position operationRevision]} snapshot
        times (mapv #(get % "recordedAt") events)]
    (when (and (= action-length position (count events)) (= 3 operationRevision)
               (= cursor nextCursor) (= state "ready") (not (contains? snapshot "reasonCode"))
               (false? (get snapshot "cancellable")) (#{"reset" "clone"} action)
               (= requestedAt (get-in events [0 "occurredAt"])) (= changedAt (peek times))
               (= (subvec times 1) (mapv #(get % "occurredAt") (rest events)))
               (settlement/ordered? (into [requestedAt] times))
               (binding? action environmentId events) (sequence? action events))
      (if (matches? receipt action environmentId events) :verified :unproven))))

(comment (result {} {} {}))
