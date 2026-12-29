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
(ns ai.miniforge.cli.workflow-runner.context
  "Workflow input resolution and runtime context creation. Git checkout
   state lives in `ai.miniforge.cli.workflow-runner.context-git`."
  (:require
   [clojure.edn :as edn]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.config :as config]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.cli.workflow-runner.context-git :as git]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.string :as str]
   [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

;; Input resolution
(defn ^{:stratum 0} read-input-file [path]
  (when path
    (let [file (fs/file path)]
      (when-not (fs/exists? file)
        (response/throw-anomaly! :anomalies/not-found
                                 (str "Input file not found: " path)
                                 {:path path}))
      (let [content (slurp file)
            ext (fs/extension file)]
        (case ext
          "edn" (edn/read-string content)
          "json" (json/parse-string content true)
          (response/throw-anomaly! :anomalies/unsupported
                                   (str "Unsupported file format: " ext " (use .edn or .json)")
                                   {:path path :extension ext}))))))

(defn ^{:stratum 0} parse-inline-json [s]
  (when s
    (try
      (json/parse-string s true)
      (catch Exception e
        (response/throw-anomaly! :anomalies/fault
                                 (str "Failed to parse input JSON: " (ex-message e))
                                 {:input s})))))

(defn- ^{:stratum 0} execution-worktree-path
  [execution-opts]
  (get execution-opts :worktree-path))

(defn- ^{:stratum 0} source-root-path
  [source-dir]
  (or (worktree/worktree-root source-dir)
      source-dir
      (worktree/worktree-root)
      (System/getProperty "user.dir")))

(defn ^{:stratum 0} get-files-in-scope
  "Resolve scope paths to actual file paths.

   Handles both individual files and directories. Directories are expanded
   to their contained source files (*.clj, *.cljc, *.cljs, *.edn)."
  [intent]
  (->> (get intent :scope [])
       (mapcat (fn [path]
                 (try
                   (cond
                     (not (fs/exists? path))
                     [path] ;; Keep non-existent paths for error reporting

                     (fs/directory? path)
                     (->> (fs/glob path "**.{clj,cljc,cljs,edn}")
                          (map str)
                          vec)

                     :else [path])
                   (catch Exception _ [path]))))
       vec))

(defn ^{:stratum 0} spec->workflow-input [enriched-spec]
  (merge (:spec/raw-data enriched-spec)
         {:title (:spec/title enriched-spec)
          :description (:spec/description enriched-spec)
          :intent (:spec/intent enriched-spec)
          :constraints (:spec/constraints enriched-spec)
          :acceptance-criteria (:spec/acceptance-criteria enriched-spec)
          :code-artifact (:spec/code-artifact enriched-spec)
          :plan-tasks (:spec/plan-tasks enriched-spec)
          :repo-url (:spec/repo-url enriched-spec)
          :branch (:spec/branch enriched-spec)
          :llm-backend (:spec/llm-backend enriched-spec)
          :sandbox (:spec/sandbox enriched-spec)
          :context (:spec/context enriched-spec)
          :metadata (:spec/metadata enriched-spec)
          :provenance (:spec/provenance enriched-spec)
          ;; Spec source path → PR provenance frontmatter (deterministic
          ;; PR → spec mapping).
          :spec/path (:spec/path enriched-spec)}))

(defn ^{:stratum 0} require-operator?
  "True when config requires every run to act for a configured operator."
  ([] (require-operator? (config/load-config)))
  ([cfg] (true? (get-in cfg [:tenancy :require-operator?]))))

(defn- ^{:stratum 0} operator-required
  [identity]
  (let [refused (anomaly/anomaly :invalid-input
                                 (messages/t :workflow-runner/operator-required
                                             {:reason (:anomaly/message identity)})
                                 {:config/key [:tenancy :require-operator?]})]
    (throw+ refused (:anomaly/message refused))))

(defn ^{:stratum 0} create-llm-client
  "LLM client for the run's backend: the override, else the workflow's or the
   spec's, else config.edn's. An unknown or removed backend throws an
   :invalid-input anomaly naming it and the known ones, so the run stops here
   rather than going on with no client and failing later in the planner.

   With `[:llm :codex :network-access?]` true in config.edn, a codex client
   lets its agent's commands reach the network; other backends ignore the key.
   A value other than true, false or nil throws an :invalid-input anomaly
   naming the key, so a typo stops the run instead of running it without the
   network it asked for. The setting is for local runs: the runner refuses a
   governed run whose client has it (`refuse-network-access-when-governed!`
   here, and again where the workflow acquires its environment)."
  ([workflow spec quiet] (create-llm-client workflow spec quiet nil))
  ([workflow spec quiet backend-override]
   (create-llm-client workflow spec quiet backend-override nil))
  ([workflow spec _quiet backend-override usage-ledger]
   (let [cfg (config/load-config)
         llm-backend (config/get-llm-backend
                      cfg
                      (or backend-override
                          (get-in workflow [:workflow/config :llm-backend])
                          (:spec/llm-backend spec)))
         network-access (get-in cfg [:llm :codex :network-access?])
         model (some-> (get-in cfg [:llm :model]) str str/trim not-empty)]
     (when-not (or (nil? network-access) (boolean? network-access))
       (let [invalid (anomaly/anomaly :invalid-input
                                      (messages/t :workflow-runner/codex-network-access-invalid
                                                  {:value (pr-str network-access)})
                                      {:config/key [:llm :codex :network-access?]
                                       :value network-access})]
         (throw+ invalid (:anomaly/message invalid))))
     (if (contains? llm/backends llm-backend)
       (llm/create-client (cond-> {:backend llm-backend}
                            usage-ledger (assoc :usage-ledger usage-ledger)
                            (and model (llm/backend-serves-model? llm-backend model))
                            (assoc :model model)
                            (and (true? network-access) (= :codex llm-backend))
                            (assoc :network-access? true)))
       (let [reason (get llm/removed-backends llm-backend)
             refused (anomaly/anomaly :invalid-input
                                      (messages/t (if reason :workflow-runner/removed-backend :workflow-runner/unknown-backend)
                                                  {:reason reason
                                                   :backend (pr-str llm-backend)
                                                   :available (str/join ", " (sort (map name (keys llm/backends))))
                                                   :command (app-config/command-string "config backend <name>")})
                                      {:backend llm-backend})]
         (throw+ refused (:anomaly/message refused)))))))

(defn ^{:stratum 0} client-for-mode
  "`llm-client` as a run in `mode` uses it. A governed run's client is
   marked governed (`llm/governed-client`), so no call through it starts
   the agent CLI as a host process (N11 §6.1). The workflow runner marks
   the run's client again when it builds the run's context; this mark
   covers the CLI's own calls before then, such as workflow selection."
  [mode llm-client]
  (cond-> llm-client
    (= :governed mode) llm/governed-client))

(defn ^{:stratum 0} refuse-network-access-when-governed!
  "Throw an :anomalies/forbidden anomaly when a run in `mode` :governed has
   an `llm-client` whose Codex agent may reach the network
   ([:llm :codex :network-access?]). The CLI checks each client right after
   creating it, before the workflow selection and preflight calls; the
   workflow runner checks again before it acquires the run's environment."
  [mode llm-client]
  (when (and (= :governed mode) (llm/client-network-access? llm-client))
    (response/throw-anomaly! :anomalies/forbidden
                             (messages/t :workflow-runner/codex-network-access-governed)
                             {:config/key [:llm :codex :network-access?]
                              :execution-mode mode})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-acting
  "Resolve who this run acts for, or nil when no operator is configured.

   `quiet` suppresses the misconfiguration warning, matching every other
   diagnostic on this path — a --quiet run that still prints is a run
   whose output cannot be piped.

   Called once per run, at the boundary that starts it. Everything
   downstream reads `:execution/acting` off the context rather than
   resolving again — two resolutions are two answers about who acted.

   WITH [:tenancy :require-operator?] SET, an absent or invalid operator
   throws an `:invalid-input` anomaly and the run never starts. Without
   it this returns nil rather than refusing, so installations that have
   not configured an operator keep running.

   What this does NOT do is invent one. A default tenant here would be
   indistinguishable later from a real operator, and every record
   created under it would carry an owner that looks observed and is
   fabricated. Carrying no answer is recoverable; carrying a plausible
   wrong one is not."
  [quiet]
  (let [cfg (config/load-config)
        identity (tenancy/resolve-operator cfg)]
    (cond
      (not (anomaly/anomaly? identity))
      (tenancy/establish-acting identity (java.time.Instant/now))

      (require-operator? cfg)
      (operator-required identity)

      ;; Configured and WRONG is not the same as not configured, and
      ;; swallowing both would make the second undetectable — the run
      ;; would proceed unowned while the operator believed they had set
      ;; an identity.
      (= tenancy/invalid-operator-identity (:anomaly/subtype identity))
      (do (when-not quiet
            (println (display/colorize
                      :yellow
                      (str "Warning: " (:anomaly/message identity)
                           " — this run will proceed with no owning identity"))))
          nil)

      ;; Nobody has configured an operator, and nothing requires one.
      :else nil)))

(defn ^{:stratum 1} resolve-input [{:keys [input input-json]}]
  (cond
    input-json (parse-inline-json input-json)
    input (read-input-file input)
    :else {}))

;; Context decoration
(defn ^{:stratum 1} decorate-spec-with-runtime-context
  "`spec` with its runtime :spec/context and :spec/metadata. The context's
   :git-branch and :git-commit are those of the repository holding the spec
   file (:spec/source-dir) when it has one, else the working directory's:
   the run cuts its task worktree from that repository, and the branch is
   its default base, so it must name a branch there."
  [spec {:keys [iteration parent-task-id session-id] :or {iteration 1}}]
  (let [cwd (or (worktree/worktree-root) (str (fs/cwd)))
        git-info (git/get-git-info (get spec :spec/source-dir cwd))
        files-in-scope (get-files-in-scope (:spec/intent spec))]
    (assoc spec
           :spec/context
           (cond-> {:cwd cwd
                    :files-in-scope files-in-scope
                    :environment :development}
             git-info (merge git-info))

           :spec/metadata
           (cond-> (merge (:spec/metadata spec) {:submitted-at (java.util.Date.)
                                                 :session-id (if (some? session-id) session-id (random-uuid))
                                                 :iteration iteration})
             parent-task-id (assoc :parent-task-id parent-task-id)))))

;------------------------------------------------------------------------------ Layer 2

;; Workflow context assembly
(defn ^{:stratum 2} create-workflow-context [{:keys [callbacks artifact-store event-stream workflow-id
                                                     workflow-type workflow-version llm-client quiet
                                                     spec-title control-state skip-lifecycle-events
                                                     execution-opts source-dir
                                                     routing-trigger-event-id acting]}]
  (let [on-chunk (es/create-streaming-callback event-stream workflow-id :agent
                                               {:print? (not quiet) :quiet? quiet})
        acting (or acting (resolve-acting quiet))
        operator-required? (require-operator?)
        source-root (source-root-path source-dir)
        git-info (git/get-git-state source-root)
        worktree-path (or (execution-worktree-path execution-opts)
                          (worktree/worktree-root)
                          (System/getProperty "user.dir"))]
    (es/publish! event-stream
                 (es/workflow-started event-stream workflow-id
                                      {:name (or spec-title (name workflow-type))
                                       :version workflow-version}
                                      ;; N15-4: thread the routing-trigger-event-id when the
                                      ;; caller (an external listener invoking the CLI, a
                                      ;; primer-driven resume, an in-process dispatcher) named
                                      ;; the routing trigger that fired this workflow.
                                      {:routing/trigger-event-id routing-trigger-event-id}))
    (cond-> callbacks
      ;; The run id announced above and registered with the operator
      ;; channel. The pipeline adopts it as :execution/id; without it the
      ;; pipeline mints its own, so checkpoints and phase events land
      ;; under an id that a `workflow cancel` cannot reach.
      workflow-id (assoc :workflow-id workflow-id)
      llm-client (assoc :llm-backend llm-client)
      artifact-store (assoc :artifact-store artifact-store)
      on-chunk (assoc :on-chunk on-chunk)
      event-stream (assoc :event-stream event-stream)
      control-state (assoc :control-state control-state)
      skip-lifecycle-events (assoc :skip-lifecycle-events true)
      execution-opts (merge execution-opts)
      source-root (assoc :source-root source-root)
      git-info (merge git-info)
      ;; Resolved once, here, at the run boundary. `create-context`
      ;; lifts this onto :execution/acting, which is persisted and
      ;; restored from the snapshot so a resume cannot reattribute the
      ;; run to whoever resumed it. Absent when no operator is
      ;; configured — see `resolve-acting`.
      acting (assoc :acting acting)
      ;; The workflow runner re-checks the acting context it is handed
      ;; and refuses to build an unowned run when this is set.
      operator-required? (assoc :require-operator? true)
      true (assoc :worktree-path worktree-path))))
