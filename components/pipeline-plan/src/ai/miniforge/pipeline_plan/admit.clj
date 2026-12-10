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
(ns ai.miniforge.pipeline-plan.admit
  "Admission: turn a request into an admitted plan, return the plan admitted
   earlier under the same request key, or refuse. Pure: the caller looks up
   the earlier plan and stores what this returns."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.dag-primitives.interface :as dag]
   [ai.miniforge.pipeline-plan.identity :as identity]
   [ai.miniforge.pipeline-plan.messages :as msg]
   [ai.miniforge.pipeline-plan.schema :as schema]
   [ai.miniforge.pipeline-plan.source :as source]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain-node?
  "True for a Clojure collection that is not a record, and for nil, strings,
   characters, keywords, symbols, booleans, numbers and UUIDs. Functions,
   atoms, records, Java collections and other objects are not plain data."
  [x]
  (if (coll? x)
    (not (record? x))
    (or (nil? x) (string? x) (char? x) (keyword? x) (symbol? x) (boolean? x) (number? x) (uuid? x))))

(defn- ^{:stratum 0} reads-back?
  "True when `x`'s canonical EDN reads back as an equal value, so a plan
   built from it survives the wire. A keyword with a space, a float or NaN
   does not."
  [x]
  (try+
   (= x (edn/read-string (hash/canonical-edn x)))
   (catch Exception _ false)
   (catch map? _ false)))

(defn- ^{:stratum 0} duplicate-name [stages]
  (->> stages (map :stage/name) frequencies (filter #(< 1 (val %))) ffirst))

(defn- ^{:stratum 0} unknown-dependency
  "{:stage :dependency} for the first dependency that names no stage."
  [stages]
  (let [names (set (map :stage/name stages))]
    (first (for [stage      stages
                 dependency (get stage :stage/dependencies [])
                 :when      (not (contains? names dependency))]
             {:stage      (:stage/name stage)
              :dependency dependency}))))

(defn- ^{:stratum 0} dependency-entry [stage]
  [(:stage/name stage) (set (get stage :stage/dependencies []))])

(defn- ^{:stratum 0} refusal
  "An anomaly of `type`; its data carries `params` and the reason's message
   key as :refusal/reason."
  [type message-key params]
  (anomaly/anomaly type (msg/t message-key params) (assoc params :refusal/reason message-key)))

(defn- ^{:stratum 0} request-hashes
  "Hashes of the pipeline, the environment as written and the inputs."
  [request]
  (let [pipeline    (source/pipeline-hash (:request/pipeline request))
        environment (hash/content-hash (get request :request/environment {}))
        inputs      (hash/content-hash (get request :request/inputs {}))]
    {:pipeline    pipeline
     :environment environment
     :inputs      inputs}))

(defn- ^{:stratum 0} plan-stage
  "`stage` with its stable id and its dependencies as stage ids."
  [name->id stage]
  (let [id           (get name->id (:stage/name stage))
        dependencies (mapv name->id (get stage :stage/dependencies []))]
    (assoc stage :stage/id id :stage/dependencies dependencies)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cycle-names
  "The names of the stages a dependency cycle leaves unordered (those on it
   and those after it), joined, or nil when every stage has an order."
  [stages]
  (let [sorted (dag/topological-sort (into {} (map dependency-entry) stages))]
    (when-not (:ok? sorted)
      (str/join ", " (sort (get-in sorted [:error :data :cycle-nodes]))))))

(defn- ^{:stratum 1} plain-data? [x]
  (every? plain-node? (tree-seq coll? seq x)))

(defn- ^{:stratum 1} build-plan [request hashes]
  (let [key      (:request/key request)
        run-id   (identity/run-id key)
        pipeline (:request/pipeline request)
        names    (map :stage/name (:pipeline/stages pipeline))
        name->id (zipmap names (map (partial identity/stage-id run-id) names))
        stages   (mapv (partial plan-stage name->id) (:pipeline/stages pipeline))
        info     (dissoc pipeline :pipeline/stages)]
    {:plan/version     schema/plan-version
     :plan/request-key key
     :plan/run-id      run-id
     :plan/pipeline    info
     :plan/hashes      hashes
     :plan/stages      stages}))

(defn- ^{:stratum 1} prior-problem
  "Why `prior` cannot stand for `request`, or nil when it can."
  [request hashes prior]
  (let [key       (:request/key request)
        prior-key (:plan/request-key prior)
        mismatch  {:key   key
                   :prior prior-key}]
    (cond
      (not (schema/valid-plan? prior))    (refusal :invalid-input :admit/invalid-prior {})
      (not= key prior-key)                (refusal :invalid-input :admit/key-mismatch mismatch)
      (not= hashes (:plan/hashes prior))  (refusal :conflict :admit/conflict {:key key}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit
  "Admit `request`, given `prior`, the plan admitted earlier under the same
   request key, or nil. With no prior: a new plan. With a prior whose hashes
   match: the prior, unchanged. A prior with other hashes is a `:conflict`
   anomaly; an invalid request or prior is an `:invalid-input` anomaly."
  [request prior]
  (let [valid?  (schema/valid-request? request)
        plain?  (and valid? (plain-data? request) (reads-back? request))
        stages  (when valid? (get-in request [:request/pipeline :pipeline/stages]))
        dup     (duplicate-name stages)
        unknown (unknown-dependency stages)
        cycle   (when-not unknown (cycle-names stages))]
    (cond
      (not valid?)                (refusal :invalid-input :admit/invalid-request {})
      (not plain?)                (refusal :invalid-input :admit/not-plain-data {})
      dup                         (refusal :invalid-input :admit/duplicate-stage {:name dup})
      unknown                     (refusal :invalid-input :admit/unknown-dependency unknown)
      cycle                       (refusal :invalid-input :admit/dependency-cycle {:names cycle})
      (nil? prior)                (build-plan request (request-hashes request))
      :else                       (or (prior-problem request (request-hashes request) prior) prior))))

(comment
  (admit {:request/key      "nightly/2026-12-10"
          :request/pipeline {:pipeline/name   "P"
                             :pipeline/stages [{:stage/name "A" :stage/family :ingest}]}}
         nil))
