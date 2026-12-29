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
(ns ai.miniforge.etl.main
  "JVM entry point for `mf etl` subcommands. Shelled out to from the
   Babashka CLI because the concrete source connectors depend on hato
   and Apache POI, which aren't BB-compatible.

   Strata, bottom-up: serialization and `exit!` (0); the subcommand
   handlers (1); `-main`, which dispatches to them (2). What a run's
   summary says and the exit codes live in `etl.report`.

   Value-normalization is no longer local: instants go through
   `coerce/stringify-instants`, shared with cursor-store and the
   workflow checkpoint store."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.coerce.interface :as coerce]
   [ai.miniforge.etl.inputs :as inputs]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.etl.workbench :as workbench]
   [ai.miniforge.schema.interface :as schema]
   [babashka.cli :as cli]
   [cheshire.core :as cheshire]
   [clojure.string :as str])
  (:gen-class))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-coercions
  "How the options of `run` are read: a name or a path as text, a flag as
   true or false."
  {:recover  :string
   :runs-dir :string
   :resume   :boolean
   :replace  :boolean})

;; No in-namespace dependencies.
(defn- ^{:stratum 0} get-opts [m] (if (contains? m :opts) (:opts m) m))

(defn- ^{:stratum 0} projectable-run?
  "Whether a runner result carries enough execution state for a snapshot.
   Stage failures retain :pipeline-run and remain projectable; failures before
   execution begins do not."
  [result]
  (some? (:pipeline-run result)))

(defn- ^{:stratum 0} emit-result!
  "Write the pipeline-runner result to `out-path`. Writes JSON when the
   path ends in `.json`; EDN otherwise. Instants are stringified first
   because they round-trip through neither `pr-str` (emits
   `#object[...]`) nor `cheshire/generate-string` (throws without an
   encoder) — and a `java.util.Date` is normalized by the same call,
   so a JSON consumer never sees the two shapes a run summary could
   otherwise carry for the same field."
  [result out-path]
  (let [normalized (coerce/stringify-instants result)
        body       (if (str/ends-with? out-path ".json")
                     (cheshire/generate-string normalized {:pretty true})
                     (pr-str normalized))]
    (spit out-path body)
    (println (msg/t :run/wrote {:path out-path}))))

(defn- ^{:stratum 0} exit! [code] (System/exit code))

(defn- ^{:stratum 0} run-context
  "The context of the run that the options of `etl run` describe."
  [{:keys [recover resume replace runs-dir]}]
  (let [unfinished (cond resume :resume replace :replace)]
    {:outcomes/recover recover
     :runs/unfinished  unfinished
     :runs/directory   runs-dir}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refuse-options!
  "Print what is wrong with the options of `run`, and exit as a failed run
   does."
  [{reason :msg}]
  (println reason)
  (println (msg/t :run/usage))
  (exit! report/failed-exit-code))

;; Subcommand handlers — compose Layer 0.
(defn- ^{:stratum 1} run-cmd
  [m]
  (let [{:keys [pipeline env out resume replace workbench-out source-hash]
         :as opts} (get-opts m)
        workbench-option (when workbench-out
                           (workbench/missing-option opts))]
    (cond
      (nil? pipeline) (do (println (msg/t :run/usage)) (exit! report/failed-exit-code))
      (nil? env)      (do (println (msg/t :run/missing-env)) (exit! report/failed-exit-code))
      (and resume replace) (do (println (msg/t :run/unfinished-options)) (exit! report/failed-exit-code))
      workbench-option
      (do (println (msg/t :workbench/missing-option {:option workbench-option}))
          (println (msg/t :workbench/usage))
          (exit! report/failed-exit-code))
      (and workbench-out (not (workbench/valid-source-hash? source-hash)))
      (do (println (msg/t :workbench/invalid-source-hash))
          (exit! report/failed-exit-code))
      :else
      (let [config-result (when workbench-out
                            (inputs/load-run-configuration pipeline env))
            result        (if (and config-result (schema/failed? config-result))
                            config-result
                            (runner/run-pack pipeline env (run-context opts)))
            snapshot-result
            (when workbench-out
              (cond
                (schema/failed? config-result)
                (schema/failure :snapshot (:error config-result))

                ;; Input/setup failures have no execution state to project.
                ;; Stage failures retain :pipeline-run and must emit their
                ;; failure-state evaluations.
                (not (projectable-run? result))
                nil

                :else
                (workbench/project result (:run-configuration config-result) opts)))]
        (run! println (report/run-lines result))
        (when out (emit-result! result out))
        (when snapshot-result
          (if (schema/succeeded? snapshot-result)
            (emit-result! (:snapshot snapshot-result) workbench-out)
            (println (msg/t :workbench/failed {:error (:error snapshot-result)}))))
        (exit! (if (and snapshot-result (schema/failed? snapshot-result))
                 report/failed-exit-code
                 (report/exit-code result)))))))

(defn- ^{:stratum 1} list-cmd
  [m]
  (let [path   (:path (get-opts m) ".")
        result (runner/list-pipelines [path])]
    (if (schema/failed? result)
      (do (println (msg/t :list/discovery-failed {:error (:error result)}))
          (exit! report/failed-exit-code))
      (let [pipelines (filter :name (:pipelines result))]
        (println (msg/t :list/header {:count (count pipelines) :path path}))
        (doseq [p pipelines]
          (println (msg/t :list/entry
                          {:path    (:path p)
                           :name    (or (some->> (:name p)    (#(msg/t :list/entry-name    {:value %}))) "")
                           :version (or (some->> (:version p) (#(msg/t :list/entry-version {:value %}))) "")})))
        (exit! report/successful-exit-code)))))

(defn- ^{:stratum 1} validate-cmd
  [m]
  (let [{:keys [pipeline env]} (get-opts m)]
    (cond
      (nil? pipeline) (do (println (msg/t :validate/usage)) (exit! report/failed-exit-code))
      (nil? env)      (do (println (msg/t :validate/missing-env))
                          (exit! report/failed-exit-code))
      :else
      (let [result (runner/validate-pack pipeline env)]
        (if (schema/succeeded? result)
          (do (println (msg/t :validate/ok))
              (println (msg/t :validate/stages
                              {:value (count (:pipeline/stages (:pipeline result)))}))
              (exit! report/successful-exit-code))
          (do (println (msg/t :validate/failed))
              (when-let [e (:error result)] (println (msg/t :validate/error {:value e})))
              (exit! report/failed-exit-code)))))))

(defn- ^{:stratum 1} registry-cmd
  [m]
  (let [{:keys [out]} (get-opts m)]
    (cond
      (nil? out)
      (do (println (msg/t :registry/usage)) (exit! report/failed-exit-code))

      (not (workbench/valid-registry?))
      (do (println (msg/t :registry/invalid)) (exit! report/failed-exit-code))

      :else
      (do (emit-result! (workbench/state-var-registry) out)
          (exit! report/successful-exit-code)))))

(defn- ^{:stratum 1} help-cmd
  [_m]
  (println (msg/t :help/usage))
  (println)
  (println (msg/t :help/run))
  (println (msg/t :help/list))
  (println (msg/t :help/validate))
  (println (msg/t :help/registry))
  (println)
  (println (msg/t :help/connector-types))
  (doseq [t (registry/supported-types)]
    (println (msg/t :help/connector-entry {:value t})))
  (println)
  (println (msg/t :help/exit-codes))
  (exit! report/usage-exit-code))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Run the subcommand that `args` name. What follows --recover or --runs-dir
   stays as typed: false or nil, read as data, would start a new run, or
   keep it beside the pipeline. --resume and --replace take no value, so
   neither takes the pipeline's path for one."
  [& args]
  (cli/dispatch
   [{:cmds ["run"]      :fn run-cmd      :args->opts [:pipeline]
     :coerce run-coercions :error-fn refuse-options!}
    {:cmds ["list"]     :fn list-cmd     :args->opts [:path]}
    {:cmds ["validate"] :fn validate-cmd :args->opts [:pipeline]}
    {:cmds ["registry"] :fn registry-cmd}
    {:cmds []           :fn help-cmd}]
   args))

(comment
  (-main "validate" "pipeline.edn" "--env" "env.edn"))
