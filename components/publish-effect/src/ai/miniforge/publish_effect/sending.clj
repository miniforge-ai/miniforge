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
   no longer owns the pipeline's attempt."
  [{:keys [owner?]} service {:operation/keys [target] :as operation} moved _attempt]
  (if-let [stopped (or moved (when-not (true? (owner?)) (msg/t :write/not-owner {:target target})))]
    {:effect/outcome :failed :effect/failure stopped}
    (service/write-report service operation)))

(defn- ^{:stratum 0} ended
  "The outcome of `operation` after its commit returned `committed`. When
   that is an anomaly, the attempt's record says whether the write was still
   only proposed, and so not sent, or what somebody else settled it as."
  [{:keys [directory]} operation effect-id committed]
  (let [{:effect/keys [state failure] :as attempt}
        (if (anomaly/anomaly? committed) (fx/read-record directory effect-id) committed)]
    (or (outcome/known operation attempt)
        (outcome/outcome operation
                         (if (#{:proposed :failed} state) :refused :unknown)
                         (or failure (:anomaly/message committed))))))

(defn- ^{:stratum 0} propose!
  "Grant the next attempt at `operation` and put its intent on disk. Returns
   its record, or the anomaly that stopped it."
  [{:keys [directory authorize! clock] :as effects} operation]
  (let [proposal (operation/proposal operation)]
    (anomaly/let-ok [effect-id (attempts/next-id effects operation)
                     allowed   (authorize! effect-id proposal (clock))]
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
  "Make `attempt` at `operation`, unless it is the anomaly that stopped its
   proposal: the write is refused then. The target's revision is read first,
   since that may take long. The grant is then read and checked again, as
   the attempt begins."
  [{:keys [directory current-grant clock] :as effects} service operation {:effect/keys [id grant-id] :as attempt}]
  (if (anomaly/anomaly? attempt)
    (outcome/outcome operation :refused (:anomaly/message attempt))
    (let [moved (service/moved service operation)]
      (ended effects operation id
             (fx/commit-current! directory id grant-id current-grant clock
                                 (partial write-claimed! effects service operation moved))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} send!
  "Make the next attempt at `operation`, and return the outcome. When it is
   refused, the service is asked by the key. An earlier attempt may have
   arrived late, or lost its record, and be what stopped this one."
  [effects service operation]
  (let [{:operation/keys [status error] :as sent} (commit! effects service operation (propose! effects operation))]
    (or (when (= :refused status)
          (attempts/ask! effects service operation nil error))
        sent)))

(comment
  (send! {} {} {:operation/key (random-uuid)}))
