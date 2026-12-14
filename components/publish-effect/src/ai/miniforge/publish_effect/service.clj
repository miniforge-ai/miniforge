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
(ns ai.miniforge.publish-effect.service
  "What the service behind a sink says of one write, and what its answers
   come to. An exception is one way in which it does not answer. Plain try:
   this component has no slingshot dependency (rule 211)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.publish-effect.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} asked
  "`(f x)`, or an anomaly when it throws or returns one. An anomaly of the
   older shape may hold a :operation/status too, so nothing but its message
   is kept. An interrupt stays set for the caller."
  [f x]
  (try
    (let [answer (f x)]
      (if (anomaly/any-anomaly? answer)
        (anomaly/anomaly :unavailable (str (:anomaly/message answer)) {})
        answer))
    (catch Exception e
      (when (instance? InterruptedException e)
        (.interrupt (Thread/currentThread)))
      (anomaly/exception-anomaly :unavailable (or (ex-message e) (str (class e))) e))))

(defn- ^{:stratum 0} no-outcome
  "The anomaly for an `answer` that says nothing of a write to `target`."
  [target answer]
  (anomaly/anomaly :unavailable
                   (if (anomaly/anomaly? answer)
                     (:anomaly/message answer)
                     (msg/t :write/no-outcome {:target target}))
                   {:operation/target target}))

(def ^{:stratum 0} ^:private evidence
  "What is kept of a service's answer."
  [:operation/status :operation/payload-hash :operation/target-revision])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} moved
  "Why the write `operation` must not be made when it expects its target at a
   revision: the target has another one, or none, or the service does not
   say. Nil when it may be made."
  [{:keys [revision]} {:operation/keys [target target-revision]}]
  (when target-revision
    (let [found (asked revision target)]
      (cond
        (anomaly/anomaly? found)
        (msg/t :write/revision-unread {:target target :error (:anomaly/message found)})

        (not= target-revision found)
        (msg/t :write/target-moved {:target target :found found :expected target-revision})))))

(defn ^{:stratum 1} write-report
  "Make the write `operation`, and report it as an effect: succeeded or
   failed only when the service says so, and otherwise unknown."
  [{:keys [write!]} {:operation/keys [target] :as operation}]
  (let [{:operation/keys [status error] :as answer} (asked write! operation)]
    (case status
      :applied {:effect/outcome :succeeded :effect/observed (select-keys answer evidence)}
      :refused {:effect/outcome :failed :effect/failure (str error)}
      {:effect/outcome :unknown-outcome
       :effect/failure (:anomaly/message (no-outcome target answer))})))

(defn ^{:stratum 1} observation
  "What the service says became of the write that `operation` names by its
   key, as a reconciliation takes it: whether it was applied, and whether
   with the same payload. An anomaly when the service does not say."
  [{:keys [find-operation]} {:operation/keys [key target payload-hash]}]
  (let [{:operation/keys [status] :as answer} (asked find-operation key)
        applied (:operation/payload-hash answer)]
    (if (or (= :absent status)
            (and (= :applied status) (string? applied)))
      {:effect/observed (select-keys answer evidence)
       :effect/matched? (and (= :applied status) (= payload-hash applied))}
      (no-outcome target answer))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} late-report
  "Report an attempt at `operation` that was not sent because of `stopped`,
   as an effect. The one before it may have reached the service since that
   was last asked, and then the operation is applied."
  [service operation stopped]
  (let [{:effect/keys [matched?] :as seen} (observation service operation)]
    (cond
      (anomaly/anomaly? seen)
      {:effect/outcome :unknown-outcome
       :effect/failure (msg/t :write/earlier-unknown {:stopped stopped :error (:anomaly/message seen)})}

      matched?
      {:effect/outcome :succeeded :effect/observed (:effect/observed seen)}

      :else
      {:effect/outcome :failed :effect/failure stopped})))

(comment
  (observation {:find-operation (constantly {:operation/status :absent})}
               {:operation/key (random-uuid) :operation/target "handbook/leave"}))
