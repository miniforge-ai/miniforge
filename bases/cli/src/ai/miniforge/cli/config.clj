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
(ns ai.miniforge.cli.config
  "Enhanced configuration management for Miniforge CLI.

   Provides commands for viewing, editing, and managing configuration."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.interface :as runtime-config]
   [ai.miniforge.config.interface.file :as config-file]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.backends :as backends]
   [ai.miniforge.cli.backends.config :as backend-config]
   [ai.miniforge.cli.backends.status :as backend-status]
   [ai.miniforge.cli.color :as color]
   [ai.miniforge.cli.config-schema :as config-schema]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.resource-config :as resource-config]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

;; Configuration paths and utilities
(def ^{:stratum 0} default-user-config-path
  (app-config/config-path))

(def ^{:stratum 0} default-config-resource
  "Classpath resource path for the fallback user config."
  "config/cli/user-defaults.edn")

(defn ^{:stratum 0} style
  "Apply terminal styling using ANSI escape codes, or return `text` as is
   when color is off (NO_COLOR, or stdout not a terminal)."
  [text color]
  (let [colors {:red "31" :green "32" :yellow "33" :cyan "36"}]
    (if (color/enabled?)
      (str "\033[" (get colors color "37") "m" text "\033[0m")
      text)))

(defn ^{:stratum 0} write-config-file
  "Replace the config file under the shared config lock. `config` or an anomaly."
  [path config]
  (config-file/write-config! path config))

;; Config display and manipulation
(defn ^{:stratum 0} format-config-value
  "Format a config value for display."
  [v]
  (cond
    (keyword? v) (name v)
    (string? v) v
    :else (pr-str v)))

(defn ^{:stratum 0} parse-config-key
  "Parse config key path (e.g., 'llm.backend' -> [:llm :backend])."
  [key-str]
  (when key-str
    (mapv keyword (str/split key-str #"\."))))

(defn ^{:stratum 0} parse-config-value
  "Parse config value from string. A bare word, which EDN reads as a symbol,
   stays a string (`anthropic/claude-sonnet-4-5` is a model id, not a symbol)."
  [value-str]
  (let [value (try
                (edn/read-string value-str)
                (catch Exception _
                  value-str))]
    (if (symbol? value) (str value) value)))

(defn ^{:stratum 0} get-llm-backend
  "Get LLM backend from config, with workflow override support. A string or
   symbol (as an older `config set` wrote) is read as the keyword of its full
   text, namespace included, so `vendor/opencode` stays unknown either way."
  [config workflow-override]
  (let [backend (or workflow-override
                    (get-in config [:llm :backend])
                    :opencode)]
    (if (or (string? backend) (symbol? backend))
      (keyword (str backend))
      backend)))

(defn ^{:stratum 0} coerce-config-value
  "`value` as `config set` stores it under `key-path`, by the key's type in
   the config schema: a bare word becomes a keyword for a :keyword or
   :backend key (`config set llm.backend opencode` stores :opencode), and
   any non-nil value becomes a string for a :string key (a model id
   reaches a CLI argv, so `config set llm.model 1.5` stores \"1.5\"). nil
   stays nil, so `config set llm.model nil` clears the setting."
  [key-path value]
  (let [type (config-schema/key-type config-schema/schema key-path)]
    (cond
      (and (#{:keyword :backend} type) (string? value))
      (keyword value)

      (and (= :string type) (some? value) (not (string? value)))
      (str value)

      :else value)))

(defn ^{:stratum 0} config-problems
  "Unknown keys and wrong-typed values in `config` (see config-schema),
   checked against the backends a run accepts."
  [config]
  (config-schema/problems config-schema/schema (set (keys llm/backends)) config))

(defn ^{:stratum 0} dissoc-in
  "`m` without the value at `path`. A map the removal leaves empty is
   removed too, so a cleared key falls back to its default instead of
   leaving an empty section that a reader takes as set (an empty
   [:observability :fleet] map hides the MINIFORGE_FLEET_URL fallback).
   `m` is returned as is when `path` is absent."
  [m path]
  (let [[k & more] path]
    (cond
      (not (and (map? m) (contains? m k))) m
      (empty? more) (dissoc m k)
      :else (let [child (dissoc-in (get m k) more)]
              (if (and (map? child) (empty? child))
                (dissoc m k)
                (assoc m k child))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} problem-message
  "One line describing a config-schema problem. A keyword key segment is
   shown without its colon (llm.backend); any other key (a string, say,
   from a hand-edited file) is shown as EDN, so `{\"llm\" 5}` reads
   \"llm\", not lm. A removed backend is read as a run reads it
   (`get-llm-backend`), so a string or symbol gets its reason too."
  [{:keys [path problem expected value]}]
  (let [key-str (str/join "." (map #(if (keyword? %) (subs (str %) 1) (pr-str %)) path))
        removed (when (= :backend expected)
                  (get llm/removed-backends (get-llm-backend {} value)))]
    (case problem
      :unknown-key (messages/t :config/unknown-key {:key key-str})
      :wrong-type  (if (= :backend expected)
                     (messages/t (if removed :config/removed-backend :config/unknown-backend)
                                 {:key key-str :value (pr-str value) :reason removed
                                  :available (str/join ", " (sort (map name (keys llm/backends))))})
                     (messages/t :config/wrong-type
                                 {:key key-str :value (pr-str value)
                                  :expected (messages/t (keyword "config" (str "type-" (name expected))))})))))

(def ^{:stratum 1} default-config
  ;; Static defaults load from EDN; :artifacts :dir is resolved from the
  ;; runtime home dir so MINIFORGE_HOME overrides keep working. Merge (not
  ;; assoc) so any :artifacts keys from the loaded EDN survive while the
  ;; computed :dir still wins.
  (update (resource-config/merged-resource-config default-config-resource)
          :artifacts merge {:dir (app-config/artifacts-dir)}))

(defn ^{:stratum 1} print-success [msg]
  (println (style msg :green)))

(defn ^{:stratum 1} print-error
  "Print `msg` as an error on stderr, so stdout carries only the command's
   output (`config get` values, pipes)."
  [msg]
  (binding [*out* *err*]
    (println (style (messages/t :config/error-prefix {:message msg}) :red))))

(defn ^{:stratum 1} print-info [msg]
  (println (style msg :cyan)))

(defn ^{:stratum 1} exit-with-anomaly!
  "Print the anomaly's message to stderr and exit 1."
  [anomaly]
  (binding [*out* *err*]
    (println (style (messages/t :config/error-prefix {:message (:anomaly/message anomaly)}) :red)))
  (shared/exit! 1))

;; Config file operations
(defn ^{:stratum 1} read-config-file
  "Read config file, returns nil if doesn't exist."
  [path]
  (when (fs/exists? path)
    (try
      (edn/read-string (slurp path))
      (catch Exception e
        (println (style (messages/t :config/warning-read-failed {:message (.getMessage e)}) :yellow))
        nil))))

(defn ^{:stratum 1} display-config
  "Display configuration in human-readable format."
  [config config-path]
  (println)
  (println (style (messages/t :config/title) :cyan))
  (println)

  ;; LLM Settings
  (println (messages/t :config/section-llm))
  (println (messages/t :config/llm-backend
                       {:backend (format-config-value (get-in config [:llm :backend]))
                        :provider (or (get-in backend-config/backend-specs
                                              [(get-in config [:llm :backend]) :provider])
                                      (messages/t :config/llm-backend-provider-unknown))}))
  (println (if-let [model (get-in config [:llm :model])]
             (messages/t :config/llm-model {:model model})
             (messages/t :config/llm-model-unset)))
  (println)

  ;; Artifacts. The directory comes from MINIFORGE_HOME, not from
  ;; [:artifacts :dir], so show the one the artifact commands use.
  (println (messages/t :config/section-artifacts))
  (println (messages/t :config/artifacts-dir {:dir (app-config/artifacts-dir)}))
  (println)

  ;; Config file location
  (println (messages/t :config/section-config-files))
  (println (str (messages/t :config/user-config {:path config-path})
                (if (fs/exists? config-path)
                  (style (messages/t :config/user-config-exists) :green)
                  (style (messages/t :config/user-config-not-created) :yellow))))
  (println (messages/t :config/defaults-embedded))
  (println)

  ;; Env var hints
  (println (messages/t :config/section-env-overrides))
  (println (messages/t :config/env-backend))
  (println (messages/t :config/env-model))
  (println))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-merged-config
  "The config at `path` as a run reads it, for `config list` and `config get`:
   the runtime's own loader (config/load-merged-config: shipped defaults, the
   file, then every MINIFORGE_* variable it maps, the tier models included),
   laid over the CLI's defaults for the keys only the CLI ships (:dashboard,
   :artifacts). A second loader here applied only MINIFORGE_LLM_BACKEND and
   MINIFORGE_LLM_MODEL, so `config get` could disagree with a run."
  [path]
  (merge-with (fn [v1 v2]
                (if (map? v1)
                  (merge v1 v2)
                  v2))
              default-config
              (runtime-config/load-merged-config path)))

(defn ^{:stratum 2} cmd-set
  "Set a configuration value."
  [opts]
  (let [key-str (:key opts)
        value-str (:value opts)
        config-path (or (:config opts) default-user-config-path)]
    (if (or (not key-str) (not value-str))
      (do
        (print-error (messages/t :config/set-missing-args))
        (println (messages/t :config/set-usage {:command (app-config/command-string "config set <key> <value>")}))
        (println (messages/t :config/set-example {:command (app-config/command-string "config set llm.backend opencode")}))
        (shared/exit! shared/usage-exit-code))
      (let [key-path (parse-config-key key-str)
            value    (coerce-config-value key-path (parse-config-value value-str))
            problems (config-problems (assoc-in {} key-path value))]
        (if (seq problems)
          ;; Nothing is written: a run would ignore or reject the setting.
          (do (run! (comp print-error problem-message) problems)
              (shared/exit! 1))
          ;; nil clears the key: it is removed, so the default applies. An
          ;; explicit nil would override the default and reach readers
          ;; that do not expect one (the fleet sinks compare batch sizes).
          (let [result (config-file/update-config! config-path
                                                   #(let [cfg (or % default-config)]
                                                      (if (nil? value)
                                                        (dissoc-in cfg key-path)
                                                        (assoc-in cfg key-path value))))]
            (when (anomaly/anomaly? result)
              (exit-with-anomaly! result))
            (println)
            (print-success (if (nil? value)
                             (messages/t :config/clear-success {:key key-str})
                             (messages/t :config/set-success {:key key-str :value (pr-str value)})))
            (println (messages/t :config/set-saved {:path config-path}))
            (println)))))))

(defn ^{:stratum 2} cmd-init
  "Initialize user config file."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)]
    (if (fs/exists? config-path)
      (do
        (print-info (messages/t :config/init-exists {:path config-path}))
        (println (messages/t :config/init-modify-hint {:command (app-config/command-string "config set <key> <value>")})))
      (let [result (config-file/update-config! config-path #(or % default-config))]
        (when (anomaly/anomaly? result)
          (exit-with-anomaly! result))
        (println)
        (print-success (messages/t :config/init-created {:path config-path}))
        (println)
        (println (messages/t :config/init-edit-hint {:command (app-config/command-string "config edit")}))
        (println (messages/t :config/init-view-hint {:command (app-config/command-string "config list")}))
        (println)))))

(defn ^{:stratum 2} cmd-edit
  "Open config file in $EDITOR."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)
        editor (or (System/getenv "EDITOR") "vim")]
    ;; Create config if it doesn't exist
    (when-not (fs/exists? config-path)
      (let [result (config-file/update-config! config-path #(or % default-config))]
        (when (anomaly/anomaly? result)
          (exit-with-anomaly! result))))

    (try
      (process/shell editor (str config-path))
      (print-success (messages/t :config/edit-saved {:path config-path}))
      (catch Exception e
        (print-error (messages/t :config/edit-failed {:message (.getMessage e)}))))))

(defn ^{:stratum 2} cmd-reset
  "Reset config to defaults."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)]
    (println)
    (print-info (messages/t :config/reset-warning))
    (print (messages/t :config/reset-prompt))
    (flush)
    (let [response (read-line)]
      (if (= (str/lower-case (str/trim response)) "y")
        (let [result (write-config-file config-path default-config)]
          (when (anomaly/anomaly? result)
            (exit-with-anomaly! result))
          (println)
          (print-success (messages/t :config/reset-success))
          (println))
        (println (messages/t :config/reset-cancelled))))))

(defn ^{:stratum 2} cmd-backend
  "Set the LLM backend (shorthand for 'config set llm.backend')."
  [opts]
  (let [backend-str (:backend opts)
        config-path (or (:config opts) default-user-config-path)]
    (if-not backend-str
      (do
        (print-error (messages/t :config/backend-missing))
        (println (messages/t :config/backend-usage {:command (app-config/command-string "config backend <name>")}))
        (println)
        (println (messages/t :config/backend-available-header))
        (doseq [backend (keys backend-config/backend-specs)]
          (println (messages/t :config/backend-item {:name (name backend)})))
        (println)
        (println (messages/t :config/backend-detail-hint {:command (app-config/command-string "config backends")}))
        (shared/exit! shared/usage-exit-code))
      (let [backend-kw (keyword backend-str)
            validation (backend-status/validate-backend backend-kw)]
        (if (:valid? validation)
          ;; Backend is available, set it
          (let [result (config-file/update-config! config-path #(assoc-in (or % default-config) [:llm :backend] backend-kw))]
            (when (anomaly/anomaly? result)
              (exit-with-anomaly! result))
            (println)
            (print-success (messages/t :config/backend-set-success {:backend backend-str}))
            (println (messages/t :config/backend-saved {:path config-path}))
            (let [info (backend-status/get-backend-info backend-kw)]
              (println (messages/t :config/backend-provider {:provider (:provider info)}))
              (when (:default-model info)
                (println (messages/t :config/backend-model {:model (:default-model info)}))))
            (println)
            (println (messages/t :config/backend-change-model))
            (println (messages/t :config/backend-change-model-hint {:command (app-config/command-string "config set llm.model <model-name>")}))
            (println))
          ;; Backend not available, show helpful error
          (do (binding [*out* *err*]
                (backends/print-backend-error backend-kw))
              (shared/exit! 1)))))))

(defn ^{:stratum 2} cmd-validate
  "Validate configuration file."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)]
    (println)
    (if-not (fs/exists? config-path)
      (do
        (print-error (messages/t :config/validate-no-file))
        (println (messages/t :config/validate-create-hint {:command (app-config/command-string "config init") :path config-path}))
        (println)
        (shared/exit! 1))
      (let [config   (read-config-file config-path)
            problems (when (map? config) (config-problems config))]
        (cond
          (seq problems)
          (do
            (run! (comp print-error problem-message) problems)
            (println (messages/t :config/validate-location {:path config-path}))
            (println)
            (shared/exit! 1))

          (map? config)
          (do
            (print-success (messages/t :config/validate-valid))
            (println (messages/t :config/validate-location {:path config-path}))
            (println)
            ;; Check backend validity
            (let [backend (get-in config [:llm :backend])
                  validation (when backend (backend-status/validate-backend backend))]
              (when validation
                (if (:valid? validation)
                  (println (messages/t :config/validate-backend-available
                                       {:backend (name backend)
                                        :status (style (messages/t :config/validate-backend-status-available) :green)}))
                  (println (messages/t :config/validate-backend-available
                                       {:backend (name backend)
                                        :status (style (:message validation) :yellow)}))))))
          :else
          (do
            (print-error (messages/t :config/validate-invalid))
            (println (messages/t :config/validate-location {:path config-path}))
            (println)
            (println (messages/t :config/validate-reset-hint {:command (app-config/command-string "config reset")}))
            (shared/exit! 1)))))))

;------------------------------------------------------------------------------ Layer 3

;; Command implementations
(defn ^{:stratum 3} cmd-list
  "List all configuration values."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)
        config (load-merged-config config-path)]
    (display-config config config-path)))

(defn ^{:stratum 3} cmd-get
  "Get a specific configuration value."
  [opts]
  (let [key-str (:key opts)
        config-path (or (:config opts) default-user-config-path)]
    (if-not key-str
      (do
        (print-error (messages/t :config/get-missing-key))
        (println (messages/t :config/get-usage {:command (app-config/command-string "config get <key>")}))
        (println (messages/t :config/get-example {:command (app-config/command-string "config get llm.backend")}))
        (shared/exit! shared/usage-exit-code))
      (let [config (load-merged-config config-path)
            key-path (parse-config-key key-str)
            value (get-in config key-path)]
        ;; some?, not truthiness: a key set to false is found.
        (if (some? value)
          (println (pr-str value))
          (do (print-error (messages/t :config/get-not-found {:key key-str}))
              (shared/exit! 1)))))))

(defn ^{:stratum 3} cmd-backends
  "List available backends with status."
  [opts]
  (let [config-path (or (:config opts) default-user-config-path)
        config (load-merged-config config-path)]
    (backends/print-backends config)))

;------------------------------------------------------------------------------ Compatibility functions for workflow-runner
(defn ^{:stratum 3} load-config
  "Load configuration with environment variable overrides.
   Compatible with old workflow-runner code."
  ([] (load-merged-config default-user-config-path))
  ([opts]
   (let [config-path (or (:config-file opts) default-user-config-path)]
     (load-merged-config config-path))))
