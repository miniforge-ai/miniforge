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
(ns ai.miniforge.publish-effect.outcome
  "What became of an operation: :applied, :refused when the service did not
   apply it, :conflict when its key was used for another write, or
   :unknown."
  (:require
   [ai.miniforge.publish-effect.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} outcome
  "That `operation` ended with `status`, and why when it was not applied."
  ([{:operation/keys [key]} status]
   {:operation/key key :operation/status status})
  ([operation status error]
   (assoc (outcome operation status) :operation/error error)))

(defn- ^{:stratum 0} applied?
  "Whether the service applied settled `attempt`, by its answer to the write
   or by what it said later."
  [{:effect/keys [state observed]}]
  (or (= :succeeded state)
      (and (= :reconciled state) (= :applied (:operation/status observed)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unresolved
  "The outcome of `operation` when nobody could say what became of an
   earlier attempt, because of `error`."
  [{:operation/keys [key target] :as operation} error]
  (outcome operation :unknown (msg/t :operation/unresolved {:key key :target target :error error})))

(defn ^{:stratum 1} known
  "What settled `attempt` says of `operation`, or nil when the service has
   not applied it, so that it can be sent. An attempt with another target or
   payload is a conflict, whatever became of it."
  [{:operation/keys [key target payload-hash] :as operation} {:effect/keys [proposal matched?] :as attempt}]
  (let [applied (applied? attempt)]
    (cond
      (or (not= [target payload-hash] ((juxt :publish/target :publish/payload-hash) proposal))
          (and applied (false? matched?)))
      (outcome operation :conflict (msg/t :operation/conflict {:key key :target target}))

      applied
      (outcome operation :applied))))

(comment
  (known {:operation/key (random-uuid) :operation/target "handbook/leave" :operation/payload-hash "a"}
         {:effect/state    :succeeded
          :effect/proposal {:publish/target "handbook/leave" :publish/payload-hash "a"}}))
