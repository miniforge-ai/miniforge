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
(ns ai.miniforge.publish-effect.delivery
  "One write to a service that knows a write by its key, made at most once.
   What is already known of the write decides first: it may have been
   applied, or left open by a process that died. Only a write that the
   service did not apply is sent, under the key it always had."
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
  "Make the write of `operation`, whose attempt is recorded as under way.
   Just before it goes out, check that its target has not moved and that
   this process still owns the pipeline's attempt. One that fails a check
   was not sent."
  [{:keys [owner?]} service {:operation/keys [target] :as operation} _attempt]
  (if-let [refused (or (service/moved service operation)
                       (when-not (true? (owner?)) (msg/t :write/not-owner {:target target})))]
    {:effect/outcome :failed :effect/failure refused}
    (service/write-report service operation)))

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

(defn- ^{:stratum 0} settled
  "The last attempt at `operation` with its outcome known, nil when there is
   none, or an anomaly when nobody can say."
  [effects service {:operation/keys [key earlier?] :as operation}]
  (anomaly/let-ok [latest (attempts/latest effects operation)]
    (cond
      (some? latest) (attempts/settle! effects service operation latest)
      earlier?       (anomaly/anomaly :not-found (msg/t :operation/record-missing) {:operation/key key}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} send!
  "Make the next attempt at `operation`. The grant is read and checked again
   as the attempt begins."
  [{:keys [directory current-grant clock] :as effects} service operation]
  (let [{:effect/keys [id grant-id] :as attempt} (propose! effects operation)]
    (if (anomaly/anomaly? attempt)
      (outcome/outcome operation :refused (:anomaly/message attempt))
      (ended effects operation id
             (fx/commit-current! directory id grant-id current-grant clock
                                 (partial write-claimed! effects service operation))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver!
  "Have `service` apply `operation` once; see the interface."
  [effects service operation]
  (let [attempt (settled effects service operation)]
    (cond
      (anomaly/anomaly? attempt) (outcome/unresolved operation (:anomaly/message attempt))
      (nil? attempt)             (send! effects service operation)
      :else                      (or (outcome/known operation attempt)
                                     (send! effects service operation)))))

(comment
  (deliver! {} {} {:operation/key (random-uuid)}))
