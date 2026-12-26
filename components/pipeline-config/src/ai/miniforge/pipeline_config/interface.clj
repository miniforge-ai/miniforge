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
(ns ai.miniforge.pipeline-config.interface
  "Public API for the pipeline-config component.
   Bridges raw pipeline EDN definitions and runnable pipeline maps."
  (:require [ai.miniforge.pipeline-config.discovery :as discovery]
            [ai.miniforge.pipeline-config.loader :as loader]
            [ai.miniforge.pipeline-config.plan-binding :as plan-binding]
            [ai.miniforge.pipeline-config.resolver :as resolver]
            [ai.miniforge.pipeline-config.connector-registry :as conn-reg]
            [ai.miniforge.pipeline-config.rule-registry :as rule-reg]
            [ai.miniforge.pipeline-config.env :as env]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; -- Discovery --
(defn ^{:stratum 0} discover-pipelines
  "Scan directories for pipeline EDN files.
   Returns schema/success with :pipelines key."
  [search-paths]
  (discovery/discover-pipelines search-paths))

;; -- Loading --
(defn ^{:stratum 0} load-pipeline
  "Load a pipeline definition from a file path or classpath resource.
   Returns schema/success with :pipeline key or schema/failure."
  [path-or-resource]
  (loader/load-pipeline path-or-resource))

;; -- Resolution Context Factory --
(defn ^{:stratum 0} create-resolution-context
  "Create a resolution context for pipeline resolution.
   Args:
     connector-refs — {keyword → UUID} map of connector symbolic refs
     dataset-refs   — {keyword → UUID} map of dataset symbolic refs
     rule-registry  — flat rule lookup map (from resolve-rules)
     stage-configs  — {stage-name → config-map} of env-specific overrides
   Returns: resolution context map for resolve-pipeline."
  [{:keys [connector-refs dataset-refs rule-registry stage-configs]
    :or {connector-refs {} dataset-refs {} rule-registry {} stage-configs {}}}]
  {:connector-refs connector-refs
   :dataset-refs   dataset-refs
   :rule-registry  rule-registry
   :stage-configs  stage-configs})

;; -- Resolution --
(defn ^{:stratum 0} resolve-pipeline
  "Resolve an EDN pipeline config into a runnable pipeline definition.
   Assigns UUIDs, resolves connector/dataset refs, stage dependencies,
   and hydrates quality rules.
   Takes a resolution context (see create-resolution-context)."
  [edn-config resolution-context]
  (resolver/resolve-pipeline edn-config resolution-context))

(defn ^{:stratum 0} bind-plan
  "Bind an admitted plan for execution: its stages, with the plan's ids and
   dependencies, resolved against this worker's connector refs, dataset refs
   and rule registry, with stage configs from the environment. `supplied` is
   {:environment <as read-env-config reads it> :inputs <map>}; each must
   pass admission's value checks and hash to the plan's hash, or the
   result is an :invalid-input schema/failure whose :bind/not-plain-data
   or :bind/mismatch names the field. Returns
   schema/success with :pipeline, whose id is the plan's run id. Binding the
   same plan twice gives the same ids, dependencies and stage data; built-in
   quality rules are rebuilt on each bind, so their check fns are new
   objects and the two pipelines are equal only without them."
  [plan supplied resolution-context]
  (plan-binding/bind-plan plan supplied resolution-context))

(defn ^{:stratum 0} load-and-resolve
  "Load a pipeline from path, then resolve with the given context.
   Returns schema/success with :pipeline key or schema/failure."
  [path-or-resource resolution-context]
  (let [load-result (loader/load-pipeline path-or-resource)]
    (if (schema/succeeded? load-result)
      (schema/success :pipeline
                      (resolver/resolve-pipeline (:pipeline load-result) resolution-context))
      load-result)))

;; -- Connector Registry --
(defn ^{:stratum 0} create-connector-registry
  "Create an empty connector registry (atom-backed)."
  []
  (conn-reg/create-connector-registry))

(defn ^{:stratum 0} register-connector!
  "Register a connector type with its factory function and metadata."
  [registry type-kw factory-fn metadata]
  (conn-reg/register-connector! registry type-kw factory-fn metadata))

(defn ^{:stratum 0} list-connectors
  "Return all registered connector types with metadata."
  [registry]
  (conn-reg/list-connectors registry))

(defn ^{:stratum 0} instantiate-connectors
  "Create connector instances from a {symbolic-ref → type-keyword} map.
   Returns {:connector-refs {ref → uuid} :connectors {uuid → instance}},
   or an anomaly map with `:anomaly/type :not-found` when a connector type is
   unregistered."
  [registry connector-refs]
  (conn-reg/instantiate-connectors registry connector-refs))

;; -- Rule Registry --
(defn ^{:stratum 0} create-rule-registry
  "Create a rule registry with built-in rule type resolvers."
  []
  (rule-reg/create-rule-registry))

(defn ^{:stratum 0} register-rule!
  "Register a custom rule by id."
  [registry rule-id rule-fn]
  (rule-reg/register-rule! registry rule-id rule-fn))

(defn ^{:stratum 0} resolve-rules
  "Convert registry to flat lookup map for the resolver."
  [registry]
  (rule-reg/resolve-rules registry))

;; -- Environment Config --
(defn ^{:stratum 0} load-env-config
  "Load an environment config EDN file with `${VAR}` placeholders resolved
   from the process environment.
   Returns schema/success with :env-config key or schema/failure."
  [path]
  (env/load-env-config path))

(defn ^{:stratum 0} read-env-config
  "Read an environment config EDN file as written, placeholders unresolved:
   the form plan admission hashes and bind-plan checks.
   Returns schema/success with :env-config key or schema/failure."
  [path]
  (env/read-env-config path))

(defn ^{:stratum 0} resolve-env-config
  "Resolve the `${VAR}` placeholders in `env-config`, as `read-env-config`
   read it, from the process environment, as `load-env-config` does after
   its read. A caller that needs both forms reads the file once and
   resolves that snapshot, so the two cannot differ."
  [env-config]
  (env/resolve-env-vars env-config))

(defn ^{:stratum 0} extract-connector-types
  "Extract {symbolic-ref → connector-type} from env config."
  [env-config]
  (env/extract-connector-types env-config))

(defn ^{:stratum 0} extract-stage-configs
  "Extract stage config overrides from env config."
  [env-config]
  (env/extract-stage-configs env-config))

(comment
  (read-env-config "env.edn")
  (bind-plan {:plan/hashes {}} {} (create-resolution-context {:rule-registry (resolve-rules (create-rule-registry))})))
