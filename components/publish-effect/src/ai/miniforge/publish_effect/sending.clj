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
(ns ai.miniforge.publish-effect.sending
  "Making one attempt at a write: grant it, put its intent on disk, check
   once more that it may be made, and report how it ended."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.attempts :as attempts]
   [ai.miniforge.publish-effect.messages :as msg]
   [ai.miniforge.publish-effect.operation :as operation]
   [ai.miniforge.publish-effect.outcome :as outcome]
   [ai.miniforge.publish-effect.service :as service]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write-claimed!
  "Make the write of `operation`, whose attempt is recorded as under way,
   unless `moved` says why its target is not as it expects, or this process
   no longer owns the pipeline's attempt. `earlier?` says that there was an
   attempt before."
  [{:keys [owner?]} service {:operation/keys [target] :as operation} earlier? moved _attempt]
  (let [stopped (or moved (when-not (true? (owner?)) (msg/t :write/not-owner {:target target})))]
    (cond
      (nil? stopped) (service/write-report service operation)
      earlier?       (service/late-report service operation stopped)
      :else          {:effect/outcome :failed :effect/failure stopped})))

(defn- ^{:stratum 0} ended
  "The outcome of `operation` after its commit returned `committed`. When
   that is an anomaly, the attempt's record says whether the write was still
   only proposed, and so not sent."
  [{:keys [directory]} operation effect-id committed]
  (let [attempt (if (anomaly/anomaly? committed) (fx/read-record directory effect-id) committed)
        error   (or (:effect/failure attempt) (:anomaly/message committed))]
    (case (:effect/state attempt)
      :succeeded          (outcome/outcome operation :applied)
      (:proposed :failed) (outcome/outcome operation :refused error)
      (outcome/outcome operation :unknown error))))

(defn- ^{:stratum 0} propose!
  "Grant attempt `effect-id` at `operation` and put its intent on disk.
   Returns its record, or the anomaly that stopped it."
  [{:keys [directory authorize! clock]} operation effect-id]
  (let [proposal (operation/proposal operation)]
    (anomaly/let-ok [allowed (authorize! effect-id proposal (clock))]
      (let [{:keys [grant-id envelope]} allowed]
        (fx/propose! directory
                     {:effect-id    effect-id
                      :effect-class :effect/publish
                      :grant-id     grant-id
                      :envelope-id  (:envelope/id envelope)
                      :envelope     envelope
                      :proposal     proposal}
                     (clock))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} commit!
  "Make `attempt` at `operation`. The target's revision is read first, since
   that may take long. The grant is then read and checked again, as the
   attempt begins."
  [{:keys [directory current-grant clock] :as effects} service operation earlier? {:effect/keys [id grant-id]}]
  (let [moved (service/moved service operation)]
    (ended effects operation id
           (fx/commit-current! directory id grant-id current-grant clock
                               (partial write-claimed! effects service operation earlier? moved)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} send!
  "Make the attempt at `operation` that follows `made` others, and return the
   outcome, or nil when another process made that attempt first."
  [{:keys [directory] :as effects} service operation made]
  (let [effect-id (attempts/next-id effects operation made)
        attempt   (anomaly/let-ok [id effect-id] (propose! effects operation id))]
    (cond
      (not (anomaly/anomaly? attempt))
      (commit! effects service operation (pos? made) attempt)

      (or (anomaly/anomaly? effect-id) (nil? (fx/read-record directory effect-id)))
      (outcome/outcome operation :refused (:anomaly/message attempt)))))

(comment
  (send! {} {} {:operation/key (random-uuid)} 0))
