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
(ns ai.miniforge.pipeline-run-store.run-fixtures
  "A plan of three stages, and the steps that take its run through them."
  (:require
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-run-store.interface :as run-store])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} at (Instant/parse "2026-12-14T09:00:00Z"))

(def ^{:stratum 0} later (Instant/parse "2026-12-14T09:05:00Z"))

(def ^{:stratum 0} admitted
  "Extract, then Check, then Publish."
  (plan/admit {:request/key      "notes"
               :request/pipeline {:pipeline/name   "Notes"
                                  :pipeline/stages [{:stage/name "Extract" :stage/family :extract}
                                                    {:stage/name         "Check"
                                                     :stage/family       :validate
                                                     :stage/dependencies ["Extract"]}
                                                    {:stage/name         "Publish"
                                                     :stage/family       :publish
                                                     :stage/dependencies ["Check"]}]}}
              nil))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} stage-id
  "The id of each of the plan's stages, by name."
  (into {} (map (juxt :stage/name :stage/id)) (:plan/stages admitted)))

(defn ^{:stratum 1} start
  "`state` with an attempt at stage `id` running, which may be repeated
   unless `repeatable?` is false."
  ([state id] (start state id true))
  ([state id repeatable?]
   (run-store/start-attempt state id {:repeatable? repeatable? :at at})))

(defn ^{:stratum 1} finish
  "`state` with the attempt running at stage `id` ended as `outcome`."
  ([state id outcome] (finish state id outcome []))
  ([state id outcome children]
   (run-store/end-attempt state (run-store/running-attempt state id)
                          {:outcome outcome :children children :at later})))

(defn ^{:stratum 1} new-run
  "The state of a run of `admitted` that has just begun."
  []
  (run-store/begin {:plan           admitted
                    :execution-id   (random-uuid)
                    :implementation {:runner/version 1}
                    :pid            100
                    :at             at}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} child-of-extract
  "The definition of a stage named `child-name` that Extract spawned."
  [child-name]
  {:stage/id           (plan/child-stage-id (stage-id "Extract") child-name)
   :stage/name         child-name
   :stage/family       :extract
   :stage/dependencies [(stage-id "Extract")]
   :stage/config       {:issue child-name}})

(comment
  (start (new-run) (stage-id "Extract")))
