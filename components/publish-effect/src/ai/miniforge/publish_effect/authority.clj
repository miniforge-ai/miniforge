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
(ns ai.miniforge.publish-effect.authority
  "The local authority for a publish stage's writes. Whoever runs a pipeline
   on this machine may make the writes it plans, one grant for each. A grant
   is kept in a directory, so revoking it there stops a write that was not
   yet sent."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.decision-envelope.interface :as envelope]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} grant-request
  "The request for a grant of the write in `proposal`. A write is proposed
   only by a run that passed its preflight and is still going on."
  [effect-id proposal]
  (assoc proposal
         :workflow-run/status :running
         :effect/id effect-id
         :effect/class :effect/publish
         :effect/preflight {:preflight/type   :preflight/publish-readiness
                            :preflight/result :allow}))

(defn- ^{:stratum 0} decision
  "The signed decision that lets a granted write go on to its commit, which
   checks the grant against the write. No policy pack judges a write, so the
   decision pins none."
  []
  (anomaly/let-ok [allowing (envelope/envelope [] [] {:pins/pack-revision   nil
                                                      :pins/rule-ids        []
                                                      :pins/event-watermark nil})]
    (fx/sign-envelope allowing)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} authorize!
  "Issue a grant for effect `effect-id`, the write in `proposal`, keep it in
   `directory`, and return {:grant-id :envelope}, or the anomaly that
   refused it."
  [directory effect-id proposal now]
  (anomaly/let-ok [issued   (grant/issue-for-effect directory (grant-request effect-id proposal) now)
                   kept     (grant/register! directory issued)
                   signed   (decision)]
    {:grant-id (:grant/id kept)
     :envelope signed}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} local-authority
  "The authority that keeps its grants in `directory`, a path without links:
   :authorize! grants one write, and :current-grant reads a grant as it is
   now, revoked or not."
  [directory]
  {:authorize!    (partial authorize! directory)
   :current-grant (partial grant/current directory)})

(comment
  ((:current-grant (local-authority "/tmp/grants")) (random-uuid)))
