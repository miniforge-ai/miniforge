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
  "Orchestrates one pack execution: load pipeline + env EDNs, instantiate
   connectors from the pack-declared `:env/connectors`, admit the pipeline
   as a plan, bind the plan against the env's stage overrides, and run it
   on the execution backend the caller names.

   Every piece of configuration (which connector type, which auth
   credential, which output destination) stays in the pack; the runner
   just wires pack data into live instances.

   JVM-only: transitively loads the concrete connector chain through
   `etl.registry`."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.cursors :as cursors]
   [ai.miniforge.etl.outcomes :as outcomes]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; Env + pipeline assembly
(defn- ^{:stratum 0} load-inputs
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
  (schema/failure
    :pipeline-run
    (str "Env references connector types not supported by this runner: "
         (pr-str unknown)
         ". Supported: " (pr-str (registry/supported-types)))))

(defn- ^{:stratum 0} instantiate
  "Instantiate live connectors from the env's connector-type declarations,
   and the resolution context that binds stages to them, to the env's stage
   overrides and to the built-in quality rule types. Returns
   `{:connectors ... :resolution-context ...}`."
  [env-config]
  (let [env-conn-types (pc/extract-connector-types env-config)
        instantiated   (pc/instantiate-connectors (registry/build-registry) env-conn-types)]
    {:connectors         (:connectors instantiated)
     :resolution-context (pc/create-resolution-context
                          {:connector-refs (:connector-refs instantiated)
                           :stage-configs  (pc/extract-stage-configs env-config)
                           :rule-registry  (pc/resolve-rules (pc/create-rule-registry))})}))

(defn- ^{:stratum 0} refused
  "A run failure for an anomaly raised before the run started, as when
   admission refuses the pipeline or the named backend does not exist."
  [refusal]
  (schema/failure :pipeline-run (:anomaly/message refusal) {:anomaly refusal}))

(defn- ^{:stratum 0} bind-with
  "Bind admitted `plan` with `supplied` ({:environment <as written>}) and
   `resolution-context`, as `pc/bind-plan` does."
  [supplied resolution-context plan]
  (pc/bind-plan plan supplied resolution-context))

(defn- ^{:stratum 0} await-draining
  "Wait for run `id` on `backend` to end, and return its result. When the
   caller's thread is interrupted out of the wait, the backend says so with
   an anomaly and the interrupt flag set; the run is then cancelled and
   awaited again, so its result, :completed when the cancel came during
   its last stages, still reaches cursor persistence. The flag is set
   again before this returns."
  [backend id]
  (loop [interrupted? false]
    (let [result (pr-run/await-result backend id Long/MAX_VALUE)]
      (if (and (anomaly/anomaly? result) (Thread/interrupted))
        (do (pr-run/cancel-execution backend id)
            (recur true))
        (do (when interrupted?
              (.interrupt (Thread/currentThread)))
            result)))))

(defn- ^{:stratum 0} persist-uninterrupted
  "Call `persist` with the thread's interrupt flag clear, and set the flag
   again afterwards if it was set. The cursor store must not see a pending
   interrupt: its pprint runs STM transactions, which consume one, so the
   caller would lose it; and a FileChannel force that met one would close
   the channel and fail the watermark write."
  [persist]
  (let [interrupted? (Thread/interrupted)]
    (try
      (persist)
      (finally
        (when interrupted?
          (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 0} keep-run!
  "Write the run's record outcomes, then its cursors. The cursors come
   second because a record the run left out is not read again once they
   move past it: until its outcome is on disk, they stay where they were."
  [context pipeline-path pipeline result]
  (->> result
       (outcomes/keep-outcomes! pipeline-path (get context :request/key pipeline-path))
       (cursors/persist-cursors! (:logger context) pipeline-path pipeline)))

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

(defn- ^{:stratum 1} admit-and-bind
  "Admit the pipeline with the environment as written, under `context`'s
   :request/key or, when it has none, `pipeline-path`, and bind the plan to
   connectors built from the same read of the environment. Returns
   `(schema/success :admission {:plan :bind :pipeline :connectors})`, where
   :bind binds a plan as the backend's worker will; otherwise the admission
   or bind failure."
  [pipeline-path {:keys [pipeline written env-config]} context]
  (let [{:keys [connectors resolution-context]} (instantiate env-config)
        bind     (partial bind-with {:environment written} resolution-context)
        admitted (plan/admit {:request/key         (get context :request/key pipeline-path)
                              :request/pipeline    pipeline
                              :request/environment written}
                             nil)
        bound    (when-not (anomaly/anomaly? admitted) (bind admitted))]
    (cond
      (anomaly/anomaly? admitted) (refused admitted)
      (schema/failed? bound)      bound
      :else                       (schema/success :admission {:plan       admitted
                                                              :bind       bind
                                                              :pipeline   (:pipeline bound)
                                                              :connectors connectors}))))

(defn- ^{:stratum 1} run-on-backend
  "Run admitted `plan` on the backend `context` names under
   :execution/backend, :local when it names none, and wait for its result,
   as `await-draining` does. A kind this runner does not have fails the
   run before any stage runs."
  [plan worker context]
  (let [backend (pr-run/select-backend {:local (pr-run/local-backend worker)}
                                       (get context :execution/backend :local))]
    (if (anomaly/anomaly? backend)
      (refused backend)
      (let [submitted (pr-run/submit backend plan)
            result    (if (anomaly/anomaly? submitted)
                        submitted
                        (await-draining backend (:execution/id submitted)))]
        (if (anomaly/anomaly? result)
          (refused result)
          result)))))

(defn- ^{:stratum 1} preflighted
  "Return the bound pipeline as schema/success when pipeline-runner
   preflight accepts it, otherwise preflight's schema/failure."
  [{:keys [pipeline connectors]}]
  (let [checked (pr-run/preflight pipeline connectors (with-built-in-transforms {}))]
    (if (schema/failed? checked)
      checked
      (schema/success :pipeline pipeline))))

(defn ^{:stratum 1} load-run-configuration
  "Load the concrete pipeline/environment pair that controls one ETL run.

   The returned map intentionally precedes generated stage UUIDs and timestamps,
   which makes it stable enough for factor inventory and baseline/candidate
   comparison. Environment placeholders are resolved exactly as they are for
   execution; the workbench adapter redacts credential-bearing paths before
   any configuration crosses its output boundary."
  [pipeline-path env-path]
  (let [loaded (load-inputs pipeline-path env-path)]
    (if (schema/failed? loaded)
      loaded
      (let [inputs  (:inputs loaded)
            unknown (unsupported-types (pc/extract-connector-types (:env-config inputs)))]
        (if (seq unknown)
          (unsupported-types-failure unknown)
          (schema/success :run-configuration
                          {:pipeline (:pipeline inputs)
                           :environment (:env-config inputs)}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-pack
  "Execute the pipeline at `pipeline-path` using the environment at
   `env-path`. The pipeline is admitted as a plan, with the environment as
   written, under `context`'s :request/key or, when it has none, the
   pipeline path; stage ids derive from that key and the stage names, so
   running the same pack under the same key gives the same ids. The plan
   runs on the execution backend `context` names under :execution/backend,
   :local when it names none; a kind this runner does not have fails the
   run before any stage runs. Each call builds its own local backend, so
   running a pack again under the same key runs it again. `context` is
   passed through to the backend's `execute-pipeline` (intended for
   event-stream, log sinks, etc.); its `:logger`, if any, also carries the
   cursor store's own logging. A caller interrupted while it waits
   cancels the run, waits for it to stop, and gets its result, with the
   thread's interrupt flag set again once the run's cursors are persisted.

   An `:incremental` pipeline resumes from the watermark its previous
   run persisted and writes a new one when this run succeeds — see
   `etl.cursors` for which modes and outcomes that covers, and note
   that it owns `:pipeline-run/connector-cursors` in the context it
   hands the runner.

   A pipeline that declares a record id also gets a file that says what
   became of each record, whose path is in the result under
   :outcomes/path — see `etl.outcomes`. A `context` that names an earlier
   run's id under :outcomes/recover goes on from that file: the run sends
   no record the earlier one delivered.

   Returns the pipeline-runner result map: schema/success, or
   schema/failure carrying `:pipeline-run` when execution began. A
   failure raised before that — bad inputs, an unsupported connector
   type, a refused admission, an unknown backend, an unreadable cursor
   file, an earlier run that cannot be recovered — has no run to report and
   leaves `:pipeline-run` nil."
  ([pipeline-path env-path]
   (run-pack pipeline-path env-path {}))
  ([pipeline-path env-path context]
   (let [loaded (load-inputs pipeline-path env-path)
         ready  (with-earlier-run pipeline-path context)]
     (cond
       (schema/failed? loaded) loaded
       (schema/failed? ready)  ready
       :else
       (let [context (:context ready)
             inputs  (:inputs loaded)
             unknown (unsupported-types (pc/extract-connector-types (:env-config inputs)))]
         (if (seq unknown)
           (unsupported-types-failure unknown)
           (let [admission (admit-and-bind pipeline-path inputs context)]
             (if (schema/failed? admission)
               admission
               (let [{:keys [plan bind pipeline connectors]} (:admission admission)
                     primed (cursors/prime-context (:logger context) pipeline-path pipeline context)]
                 (if (schema/failed? primed)
                   primed
                   (persist-uninterrupted
                    (partial keep-run!
                             context pipeline-path pipeline
                             (run-on-backend plan
                                             {:bind       bind
                                              :connectors connectors
                                              :context    (with-built-in-transforms (:context primed))}
                                             context)))))))))))))

(defn ^{:stratum 2} validate-pack
  "Load the pipeline at `pipeline-path` with `env-path`, admit and bind it
   as `run-pack` does under the pipeline path as its request key, without
   executing it, then preflight it against its connectors and the built-in
   transforms and rules. Surfaces any loader, env, admission, binding or
   preflight failure, so a pack that validates is one `run-pack` admits."
  [pipeline-path env-path]
  (let [loaded (load-inputs pipeline-path env-path)]
    (if (schema/failed? loaded)
      loaded
      (let [inputs  (:inputs loaded)
            unknown (unsupported-types (pc/extract-connector-types (:env-config inputs)))]
        (if (seq unknown)
          (unsupported-types-failure unknown)
          (let [admission (admit-and-bind pipeline-path inputs {})]
            (if (schema/failed? admission)
              admission
              (preflighted (:admission admission)))))))))

(comment
  (run-pack "pipeline.edn" "env.edn" {:execution/backend :local}))
