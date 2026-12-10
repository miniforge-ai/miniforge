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
(ns ai.miniforge.pipeline-plan.wire
  "The JSON wire form of an admitted plan. What an orchestrator schedules by
   (run and stage ids, names, families, dependencies, hashes) is plain JSON.
   The pipeline and each stage in full are canonical EDN strings, read back
   with `clojure.edn`, which evaluates nothing, so decoding runs no code and
   resolves no credential."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.pipeline-plan.identity :as identity]
   [ai.miniforge.pipeline-plan.messages :as msg]
   [ai.miniforge.pipeline-plan.schema :as schema]
   [ai.miniforge.pipeline-plan.source :as source]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refusal
  "An `:invalid-input` anomaly; its data carries `params` and the reason's
   message key as :refusal/reason."
  [message-key params]
  (anomaly/anomaly :invalid-input (msg/t message-key params) (assoc params :refusal/reason message-key)))

(defn- ^{:stratum 0} stage-fields
  "What an orchestrator reads of a stage, as JSON values."
  [stage]
  (let [id           (str (:stage/id stage))
        family       (subs (str (:stage/family stage)) 1)
        dependencies (mapv str (:stage/dependencies stage))]
    {"id"           id
     "name"         (:stage/name stage)
     "family"       family
     "dependencies" dependencies}))

(defn- ^{:stratum 0} read-stage-edn [stage-json]
  (edn/read-string (get stage-json "edn")))

(defn- ^{:stratum 0} derived-id?
  "True when `stage`'s id derives from `run-id` and the stage's name."
  [run-id stage]
  (= (:stage/id stage) (identity/stage-id run-id (:stage/name stage))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ids-derive?
  "True when the run id derives from the request key, each stage id from the
   run id and the stage's name, and every dependency is a stage of the plan."
  [plan]
  (let [run-id    (identity/run-id (:plan/request-key plan))
        stages    (:plan/stages plan)
        stage-ids (set (map :stage/id stages))]
    (and (= run-id (:plan/run-id plan))
         (every? (partial derived-id? run-id) stages)
         (every? stage-ids (mapcat :stage/dependencies stages)))))

(defn- ^{:stratum 1} stage-json [stage]
  (let [stage-edn (hash/canonical-edn stage)]
    (assoc (stage-fields stage) "edn" stage-edn)))

(defn- ^{:stratum 1} read-plan
  "The plan and the JSON stages it was read from, or nil when the text is
   not JSON or an EDN string does not read."
  [text]
  (try+
   (let [wire        (json/parse-string text)
         json-stages (get wire "plan/stages")
         run-id      (parse-uuid (get wire "plan/run-id"))
         pipeline    (edn/read-string (get wire "plan/pipeline"))
         hashes      (update-keys (get wire "plan/hashes") keyword)
         stages      (mapv read-stage-edn json-stages)
         plan        {:plan/version     (get wire "plan/version")
                      :plan/request-key (get wire "plan/request-key")
                      :plan/run-id      run-id
                      :plan/pipeline    pipeline
                      :plan/hashes      hashes
                      :plan/stages      stages}]
     {:plan plan :stages json-stages})
   (catch Exception _ nil)
   (catch map? _ nil)))

(defn- ^{:stratum 1} disagreeing-name
  "The stage's name when its JSON fields differ from its EDN, else nil."
  [stage fields]
  (when (not= (stage-fields stage) (dissoc fields "edn"))
    (:stage/name stage)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} encode
  "The JSON text of `plan`, or an `:invalid-input` anomaly when `plan` is not
   an admitted plan."
  [plan]
  (if-not (schema/valid-plan? plan)
    (refusal :wire/invalid {})
    (let [run-id   (str (:plan/run-id plan))
          pipeline (hash/canonical-edn (:plan/pipeline plan))
          hashes   (update-keys (:plan/hashes plan) name)
          stages   (mapv stage-json (:plan/stages plan))
          wire     {"plan/version"     (:plan/version plan)
                    "plan/request-key" (:plan/request-key plan)
                    "plan/run-id"      run-id
                    "plan/pipeline"    pipeline
                    "plan/hashes"      hashes
                    "plan/stages"      stages}]
      (json/generate-string wire))))

(defn ^{:stratum 2} decode
  "The admitted plan in JSON `text`, or an `:invalid-input` anomaly when the
   text does not read, the plan does not match the schema, a stage's JSON
   fields disagree with its EDN, the ids do not derive from the request key
   and stage names, or the pipeline rebuilt from the stages does not match
   the pipeline hash."
  [text]
  (let [{:keys [plan stages]} (read-plan text)
        valid?                (boolean (and plan (schema/valid-plan? plan)))
        disagreeing           (when valid? (some identity (map disagreeing-name (:plan/stages plan) stages)))
        rebuilt-hash          (when valid? (source/pipeline-hash (source/plan-pipeline plan)))
        hash-matches?         (= rebuilt-hash (get-in plan [:plan/hashes :pipeline]))]
    (cond
      (nil? plan)                     (refusal :wire/unreadable {})
      (not valid?)                    (refusal :wire/invalid {})
      disagreeing                     (refusal :wire/fields-disagree {:name disagreeing})
      (not (ids-derive? plan))        (refusal :wire/identity-mismatch {})
      (not hash-matches?)             (refusal :wire/hash-mismatch {})
      :else                           plan)))

(comment
  (decode "{}"))
