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
(ns ai.miniforge.bb-test-runner.workspace-config
  "Read `workspace.edn` and project and brick `deps.edn` files, checked
   against the schemas for the parts of them the untested-brick check
   reads."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.bb-test-runner.messages :as msg]
            [ai.miniforge.bb-test-runner.schema :as schema]
            [clojure.edn :as edn]
            [malli.core :as m]
            [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} read-config
  "The EDN in the file at PATH when it has CONFIG-SCHEMA's shape.
   Otherwise an `:invalid-input` anomaly, tagged SCHEMA-NAME, whose
   message names the file and, for a readable file, what does not match."
  [path schema-name config-schema]
  (try
    (let [config (edn/read-string (slurp path))]
      (if-let [explain (m/explain config-schema config)]
        (let [errors (me/humanize explain)]
          (anomaly/validation-anomaly
           (msg/system :log/invalid-config {:file path :errors (pr-str errors)})
           schema-name
           config
           errors))
        config))
    (catch Exception e
      (anomaly/exception-anomaly
       :invalid-input
       (msg/system :log/unreadable-config {:file path :error (ex-message e)})
       e))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-workspace-config
  "The `workspace.edn` at PATH, or an anomaly as `read-config` returns."
  [path]
  (read-config path ::workspace-config schema/WorkspaceConfig))

(defn ^{:stratum 1} read-project-deps
  "The project `deps.edn` at PATH, or an anomaly as `read-config` returns."
  [path]
  (read-config path ::project-deps schema/ProjectDeps))

(defn ^{:stratum 1} read-brick-deps
  "The brick `deps.edn` at PATH, or an anomaly as `read-config` returns."
  [path]
  (read-config path ::brick-deps schema/BrickDeps))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (read-workspace-config "workspace.edn")

  :leave-this-here)
