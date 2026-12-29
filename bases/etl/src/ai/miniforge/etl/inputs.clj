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
(ns ai.miniforge.etl.inputs
  "Reads the two files of a pack, the pipeline and the environment, and
   builds the live connectors that the environment declares.

   JVM-only: transitively loads the concrete connector chain through
   `etl.registry`."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-inputs
  "Load the pipeline EDN and read the env EDN once. On success, returns
   `(schema/success :inputs {:pipeline <edn> :written <env as written>
   :env-config <env, placeholders resolved>})`: both env forms come from
   the one read, so admission hashes the file the connectors are built
   from. Otherwise propagates the first `schema/failure` encountered."
  [pipeline-path env-path]
  (let [pipeline (pc/load-pipeline pipeline-path)]
    (if (schema/failed? pipeline)
      pipeline
      (let [env (pc/read-env-config env-path)]
        (if (schema/failed? env)
          env
          (schema/success :inputs {:pipeline   (:pipeline pipeline)
                                   :written    (:env-config env)
                                   :env-config (pc/resolve-env-config (:env-config env))}))))))

(defn- ^{:stratum 0} unsupported-types
  "Connector types referenced by the env that the registry can't
   construct. Returns a vector of keywords."
  [env-conn-types]
  (let [supported (set (registry/supported-types))]
    (->> (vals env-conn-types) distinct (remove supported) vec)))

(defn- ^{:stratum 0} unsupported-types-failure
  "Produce a `schema/failure` describing the unsupported connector
   types, listing what the runner does support for operator guidance."
  [unknown]
  (let [params {:unknown   (pr-str unknown)
                :supported (pr-str (registry/supported-types))}]
    (schema/failure :pipeline-run (msg/t :run/connector-types-unsupported params))))

(defn ^{:stratum 0} instantiate
  "Instantiate live connectors from the env's connector-type declarations,
   and the resolution context that binds stages to them and to the built-in
   quality rule types. `pc/bind-plan` adds the env's stage overrides itself.
   Returns `{:connectors ... :resolution-context ...}`."
  [env-config]
  (let [env-conn-types (pc/extract-connector-types env-config)
        instantiated   (pc/instantiate-connectors (registry/build-registry) env-conn-types)
        refs           (:connector-refs instantiated)
        rules          (pc/resolve-rules (pc/create-rule-registry))
        context        (pc/create-resolution-context {:connector-refs refs :rule-registry rules})]
    {:connectors         (:connectors instantiated)
     :resolution-context context}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-inputs
  "What `read-inputs` returns, or a failure when the environment names a
   connector type that this runner does not have."
  [pipeline-path env-path]
  (let [loaded  (read-inputs pipeline-path env-path)
        env     (get-in loaded [:inputs :env-config])
        unknown (when env (unsupported-types (pc/extract-connector-types env)))]
    (if (seq unknown)
      (unsupported-types-failure unknown)
      loaded)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-run-configuration
  "Load the concrete pipeline/environment pair that controls one ETL run.

   The returned map intentionally precedes generated stage UUIDs and timestamps,
   which makes it stable enough for factor inventory and baseline/candidate
   comparison. Environment placeholders are resolved exactly as they are for
   execution; the workbench adapter redacts credential-bearing paths before
   any configuration crosses its output boundary."
  [pipeline-path env-path]
  (let [{:keys [inputs] :as loaded} (load-inputs pipeline-path env-path)]
    (if (schema/failed? loaded)
      loaded
      (schema/success :run-configuration
                      {:pipeline    (:pipeline inputs)
                       :environment (:env-config inputs)}))))

(comment
  (load-run-configuration "pipeline.edn" "env.edn"))
