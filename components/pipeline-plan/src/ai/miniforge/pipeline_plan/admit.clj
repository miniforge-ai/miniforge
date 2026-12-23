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
   [ai.miniforge.pipeline-plan.checks :as checks]
   [ai.miniforge.pipeline-plan.identity :as identity]
   [ai.miniforge.pipeline-plan.messages :as msg]
   [ai.miniforge.pipeline-plan.schema :as schema]
   [ai.miniforge.pipeline-plan.source :as source]))

;------------------------------------------------------------------------------ Layer 0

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
  "Why `prior` cannot stand for `plan`, the plan the request builds, or nil
   when it can. A prior with the request's key and hashes that still
   differs from `plan` was altered after admission. Equality alone is not
   enough: `10N` and an `AtomicLong` of 10 equal `10`, so the request the
   prior carries must also pass the admission checks, or encode would
   refuse the plan admission returned. The prior is checked as plain data
   before anything reads it: a sorted map's comparator runs on every
   lookup and assoc, and can throw."
  [plan prior]
  (let [key            (:plan/request-key plan)
        valid?         (and (checks/plain-plan? prior) (schema/valid-plan? prior))
        prior-key      (when valid? (:plan/request-key prior))
        prior-pipeline (when valid? (source/plan-pipeline prior))
        prior-request  {:request/key      prior-key
                        :request/pipeline prior-pipeline}
        mismatch       {:key   key
                        :prior prior-key}]
    (cond
      (not valid?)                                    (refusal :invalid-input :admit/invalid-prior {})
      (not= key prior-key)                            (refusal :invalid-input :admit/key-mismatch mismatch)
      (not= (:plan/hashes plan) (:plan/hashes prior)) (refusal :conflict :admit/conflict {:key key})
      (checks/request-problem prior-request)          (refusal :invalid-input :admit/invalid-prior {})
      (not= plan prior)                               (refusal :invalid-input :admit/invalid-prior {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit
  "Admit `request`, given `prior`, the plan admitted earlier under the same
   request key, or nil. With no prior: a new plan. With a prior equal to the
   plan the request builds: the prior, unchanged. A prior with other hashes
   is a `:conflict` anomaly; an invalid request, or a prior that is not a
   plan or was altered, is an `:invalid-input` anomaly."
  [request prior]
  (let [[problem params] (checks/request-problem request)
        plan             (when-not problem (build-plan request (request-hashes request)))]
    (cond
      problem      (refusal :invalid-input problem params)
      (nil? prior) plan
      :else        (or (prior-problem plan prior) prior))))

(defn ^{:stratum 2} rebuilds?
  "True when `plan` is exactly what admission builds from the plan's own
   request key, pipeline and environment and inputs hashes: the request it
   carries passes every admission check, its pipeline hashes to the plan's
   pipeline hash, and the plan built from it is equal. A plan altered
   outside admission (an extra or self-dependent stage, a changed stage
   config, a value that is not plain data, an id that does not derive) is
   not, nor is a plan holding a record, a mutable number or another
   number spelling anywhere, its hashes and version included. The plan is
   checked as plain data before its pipeline is rebuilt, since a sorted
   map's comparator can throw on assoc, and the pipeline is hashed only
   once the checks pass, since hashing throws on some values the checks
   refuse."
  [plan]
  (and (checks/plain-plan? plan)
       (let [key      (:plan/request-key plan)
             pipeline (source/plan-pipeline plan)
             request  {:request/key      key
                       :request/pipeline pipeline}]
         (and (nil? (checks/request-problem request))
              (let [hashes (assoc (:plan/hashes plan) :pipeline (source/pipeline-hash pipeline))]
                (= plan (build-plan request hashes)))))))

(comment
  (admit {:request/key      "nightly/2026-12-10"
          :request/pipeline {:pipeline/name   "P"
                             :pipeline/stages [{:stage/name "A" :stage/family :ingest}]}}
         nil))
