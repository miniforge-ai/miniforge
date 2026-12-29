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
(ns ai.miniforge.etl.runner
  "Runs one pack: `etl.inputs` reads its pipeline and environment, the
   pipeline is admitted as a plan and bound with the environment's stage
   overrides, and `etl.execution` runs the plan on the backend the caller
   names. Configuration stays in the pack; the runner wires it to live
   instances. JVM-only: loads the connector chain through `etl.inputs`."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.execution :as execution]
   [ai.miniforge.etl.inputs :as inputs]
   [ai.miniforge.etl.outcomes :as outcomes]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path-separator
  "Stands between the two paths of a request key: a line break, which a
   path does not have in practice."
  "\n")

(defn- ^{:stratum 0} canonical-path [file]
  (.getCanonicalPath (io/file file)))

(defn- ^{:stratum 0} bind-with
  "Bind admitted `plan` with `supplied` ({:environment <as written>}) and
   `resolution-context`, as `pc/bind-plan` does."
  [supplied resolution-context plan]
  (pc/bind-plan plan supplied resolution-context))

(defn- ^{:stratum 0} with-earlier-run
  "`context` made ready to go on from the run it names under
   :outcomes/recover, when it names one: that run, and the request key it
   was admitted under unless the context has its own. The same key gives
   the pipeline the same id, however its path is written this time."
  [pipeline-path context]
  (if-let [run-id (:outcomes/recover context)]
    (let [found (outcomes/earlier-run pipeline-path run-id)]
      (if (schema/failed? found)
        (schema/failure :pipeline-run (:error found))
        (let [earlier (:earlier found)]
          (schema/success :context (merge (select-keys earlier [:request/key])
                                          context
                                          {:pipeline-run/recovers earlier})))))
    (schema/success :context context)))

(defn- ^{:stratum 0} with-built-in-transforms
  "The runner context with pipeline-runner's built-in transforms registered
   under :transforms. Transforms the caller supplies take precedence."
  [context]
  (update context :transforms #(merge pr-run/built-in-transforms %)))

;; Pack-level helpers (pipeline discovery + validation)
(defn ^{:stratum 0} list-pipelines
  "Discover pipeline EDNs under one or more search paths. Passes through
   to `pipeline-config/discover-pipelines`."
  [search-paths]
  (pc/discover-pipelines search-paths))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-key
  "The key that names the run of the pipeline at `pipeline-path` with the
   environment at `env-path`: `context`'s :request/key, or both files'
   canonical paths. So a pack has one key however its paths are written,
   and another one for each environment it runs with."
  [pipeline-path env-path context]
  (let [paths (map canonical-path [pipeline-path env-path])]
    (get context :request/key (str/join path-separator paths))))

(defn- ^{:stratum 1} admit-and-bind
  "Admit the pipeline with the environment as written, under `request-key`,
   and bind the plan to connectors built from the same read of the
   environment. Returns
   `(schema/success :admission {:plan :bind :pipeline :connectors})`, where
   :bind binds a plan as the backend's worker will; otherwise the admission
   or bind failure."
  [request-key {:keys [pipeline written env-config]}]
  (let [{:keys [connectors resolution-context]} (inputs/instantiate env-config)
        bind     (partial bind-with {:environment written} resolution-context)
        admitted (plan/admit {:request/key         request-key
                              :request/pipeline    pipeline
                              :request/environment written}
                             nil)
        bound    (when-not (anomaly/anomaly? admitted) (bind admitted))]
    (cond
      (anomaly/anomaly? admitted) (execution/refused admitted)
      (schema/failed? bound)      bound
      :else                       (schema/success :admission {:plan       admitted
                                                              :bind       bind
                                                              :pipeline   (:pipeline bound)
                                                              :connectors connectors}))))

(defn- ^{:stratum 1} preflighted
  "Return the bound pipeline as schema/success when pipeline-runner
   preflight accepts it, otherwise preflight's schema/failure."
  [{:keys [pipeline connectors]}]
  (let [checked (pr-run/preflight pipeline connectors (with-built-in-transforms {}))]
    (if (schema/failed? checked)
      checked
      (schema/success :pipeline pipeline))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-pack
  "Execute the pipeline at `pipeline-path` using the environment at
   `env-path`. The pipeline is admitted as a plan, with the environment as
   written, under `context`'s :request/key or, when it has none, the
   canonical paths of both files; stage ids derive from that key and the
   stage names, so running the same pack under the same key gives the same
   ids, however its paths are written. The plan runs on the execution
   backend `context` names under :execution/backend, :local when it names
   none; a kind this runner does not have fails the run before any stage
   runs. `context` is passed through to the backend's `execute-pipeline`
   (intended for event-stream, log sinks, etc.); its `:logger`, if any, also
   carries the cursor store's own logging. A caller interrupted while it
   waits cancels the run, waits for it to stop, and gets its result, with
   the thread's interrupt flag set again once what the run leaves is on
   disk.

   One process at a time runs a key. The run is kept on disk beside the
   pipeline while it lasts, so that another process can go on with it after
   this one died. Such an unfinished run is refused, unless `context` says
   under :runs/unfinished to :resume it or to :replace it. A run that has
   ended does not stop the next, and leaves :resume nothing to go on with:
   that is refused too. :runs/directory names another place to keep runs
   in. See `etl.runs` and `execution/execute!`, also for what the result
   then says.

   An `:incremental` pipeline resumes from the watermark its previous
   run persisted, read once this process owns the run, and writes a new
   one when this run succeeds — see
   `etl.cursors` for which modes and outcomes that covers, and note
   that it owns `:pipeline-run/connector-cursors` in the context it
   hands the runner.

   A pipeline that declares a record id also gets a file that says what
   became of each record, whose path is in the result under
   :outcomes/path — see `etl.outcomes`. A `context` that names an earlier
   run's id under :outcomes/recover goes on from that file: the run sends
   no record the earlier one delivered. It is admitted under the earlier
   run's key unless the context has its own. When that is not the pack's
   own key, the run is found unfinished only by a context that names the
   earlier run again.

   Returns the pipeline-runner result map: schema/success, or
   schema/failure carrying `:pipeline-run` when execution began. A
   failure raised before that — bad inputs, an unsupported connector
   type, a refused admission, an unknown backend, an unreadable cursor
   file, an earlier run that cannot be recovered, a run that another
   process has or left unfinished, a :resume with no run to go on with —
   has no run to report and leaves `:pipeline-run` nil."
  ([pipeline-path env-path]
   (run-pack pipeline-path env-path {}))
  ([pipeline-path env-path context]
   (let [loaded (inputs/load-inputs pipeline-path env-path)
         ready  (with-earlier-run pipeline-path context)
         failed (first (filter schema/failed? [loaded ready]))]
     (if failed
       failed
       (let [context   (:context ready)
             admission (admit-and-bind (run-key pipeline-path env-path context) (:inputs loaded))]
         (if (schema/failed? admission)
           admission
           (execution/execute! pipeline-path (:admission admission) (with-built-in-transforms context))))))))

(defn ^{:stratum 2} validate-pack
  "Load the pipeline at `pipeline-path` with `env-path`, admit and bind it
   as `run-pack` does for a context without a request key, without
   executing it, then preflight it against its connectors and the built-in
   transforms and rules. Surfaces any loader, env, admission, binding or
   preflight failure, so a pack that validates is one `run-pack` admits."
  [pipeline-path env-path]
  (let [loaded (inputs/load-inputs pipeline-path env-path)]
    (if (schema/failed? loaded)
      loaded
      (let [admission (admit-and-bind (run-key pipeline-path env-path {}) (:inputs loaded))]
        (if (schema/failed? admission)
          admission
          (preflighted (:admission admission)))))))

(comment
  (run-pack "pipeline.edn" "env.edn" {:runs/unfinished :resume}))
