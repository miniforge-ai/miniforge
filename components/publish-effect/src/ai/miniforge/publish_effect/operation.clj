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
(ns ai.miniforge.publish-effect.operation
  "One write that a publish stage means to make, and the key it has for
   good. The key comes from who writes what where, and not from the content,
   so a second write that should be the same one can be told from a new
   one."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.messages :as msg]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} named? [value]
  (and (string? value) (not (str/blank? value))))

(defn- ^{:stratum 0} payload-hash
  "The SHA-256 of `payload`, or an anomaly when it holds a value that EDN
   cannot. Such a value prints as another text in each process, and so has no
   hash that a later one could compare. Plain try: this component has no
   slingshot dependency (rule 211)."
  [target payload]
  (try
    (edn/read-string (content-hash/canonical-edn payload))
    (content-hash/content-hash payload)
    (catch RuntimeException e
      (anomaly/anomaly :invalid-input
                       (msg/t :operation/payload-unhashable {:target target :error (ex-message e)})
                       {:operation/target target}))))

(defn- ^{:stratum 0} operation-key
  "The key of the write that tenant, run, stage, target and revision name;
   the same in every process."
  [{:keys [tenant-id run-id stage-id target target-revision]}]
  (fx/attempt-id [:publish/operation tenant-id run-id stage-id target target-revision] 0))

(defn ^{:stratum 0} proposal
  "What `operation` is, as its durable intent and its grant name it."
  [{:operation/keys [key tenant-id run-id stage-id target target-revision payload-hash]}]
  {:workflow-run/id         run-id
   :publish/tenant-id       tenant-id
   :publish/stage-id        stage-id
   :publish/operation-key   key
   :publish/target          target
   :publish/target-revision target-revision
   :publish/payload-hash    payload-hash})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} operation
  "The write of `payload` that `identity` names: {:tenant-id :run-id
   :stage-id :target :target-revision}. `:target-revision` is the revision
   the target must still have, or nil. A write that goes on with an earlier
   one, whose outcome is open, has the `:key` of that one; otherwise the
   key is this identity's own. An `:invalid-input` anomaly when the target
   or the revision is blank, or when the payload cannot be hashed."
  [{:keys [key tenant-id run-id stage-id target target-revision] :as identity} payload]
  (if (and (named? target) (or (nil? target-revision) (named? target-revision)))
    (anomaly/let-ok [hash (payload-hash target payload)]
      {:operation/key             (or key (operation-key identity))
       :operation/earlier?        (some? key)
       :operation/tenant-id       tenant-id
       :operation/run-id          run-id
       :operation/stage-id        stage-id
       :operation/target          target
       :operation/target-revision target-revision
       :operation/payload-hash    hash})
    (anomaly/anomaly :invalid-input (msg/t :operation/target-invalid)
                     {:operation/target target :operation/target-revision target-revision})))

(comment
  (operation {:tenant-id (random-uuid) :run-id (random-uuid) :stage-id (random-uuid) :target "handbook/leave"}
             {:title "Leave"}))
