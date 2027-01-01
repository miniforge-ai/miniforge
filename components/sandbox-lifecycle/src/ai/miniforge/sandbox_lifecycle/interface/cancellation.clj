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
(ns ai.miniforge.sandbox-lifecycle.interface.cancellation
  "API surface class 1. Private standalone cancellation decisions."
  (:require
   [ai.miniforge.sandbox-lifecycle.cancellation :as cancellation]
   [ai.miniforge.sandbox-lifecycle.cancellation-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.early-stop :as stop]
   [ai.miniforge.sandbox-lifecycle.removed-stop :as removed]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.unsent-stop :as unsent]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (record? value)) (not (sorted? value))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ready? [ports]
  (and (plain? ports) (plain? (:journal ports)) (log/held? ports)))

(defn- ^{:stratum 1} authenticated? [actor tenant]
  (and (plain? actor) (string? (:caller actor)) (re-matches #"[a-zA-Z0-9_-]{1,256}" (:caller actor))
       (uuid? tenant) (= tenant (:tenant actor)) (uuid? (:principal actor)) (uuid? (:session actor))
       (fn? (:read! actor))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize!
  "Run once under the service lock on a new installation before any dispatch.
   Supply the tenant UUID, pinned journal, fence and positive capacity.
   Never recreate a missing register during recovery."
  [ports]
  (and (ready? ports) (true? (log/access! ports nil))))

(defn ^{:stratum 2} state!
  "Trusted controllers only. Check under the same lock through dispatch and
   completion. Only :clear permits further authorization checks. :requested
   requires independent containment and reconciliation."
  [ports target]
  (if (and (ready? ports) (uuid? target))
    (log/access! ports (partial cancellation/lookup target))
    :unavailable))

(defn ^{:stratum 2} request!
  "Supply an authenticated actor in this tenant and the decoded N5 intent.
   read! checks the target and optional prior cancellation. control! authorizes
   the original operation and scope at commit and returns the decision UUID,
   project UUID and policy revision. A returned UUID confirms intent only."
  [ports actor request]
  (let [parsed (and (ready? ports) (plain? request) (authenticated? actor (:tenant ports))
                    (fn? (:control! actor)) (fn? (:clock actor)) (cancellation/intent actor request))]
    (cond
      (not (ready? ports)) :unavailable
      (not parsed) :invalid
      :else (log/access! ports (partial journal/request! actor parsed)))))

(defn ^{:stratum 2} readable!
  "Confirm both admission events and current access without publishing or
   retrying. Hold the authority fence through event delivery."
  [ports actor id]
  (if (and (ready? ports) (uuid? id) (authenticated? actor (:tenant ports)))
    (log/access! ports (partial journal/readable! actor id))
    :unavailable))

(defn ^{:stratum 2} settle-unstarted!
  "Internal controller only. Close a cancelled create before any claim.
   Hold the shared service fence. Require a signed one-event admission.
   Any later position needs separate effect reconciliation."
  [ports target]
  (if (and (ready? ports) (uuid? target))
    (log/access! ports (partial stop/settle! target))
    :unavailable))

(defn ^{:stratum 2} settle-unsent!
  "Trusted worker only. Supply the original signed facts and confirmed
   no-submission result under the service fence. A missing observation
   or a provider error cannot establish this result."
  [ports facts receipt now]
  (when (and (ready? ports) (start/valid? facts) (= (:tenant ports) (:tenant facts))
             (= receipt {:operation-id (:operation facts) :outcome :failed}) (instance? java.time.Instant now))
    (log/access! ports (partial unsent/settle! facts now))))

(defn ^{:stratum 2} settle-removed!
  "Controller only. After independent removal of the protected create
   under this lock, supply the confirmed allocation, original operation,
   fresh inventory observation and trusted current time. Never use a
   cancellation request or a client report as removal evidence."
  [ports facts environment observation now]
  (when (and (ready? ports) (start/valid? facts) (= (:tenant ports) (:tenant facts))
             (uuid? environment) (uuid? observation) (instance? java.time.Instant now))
    (log/access! ports (partial removed/settle! facts environment observation now))))
