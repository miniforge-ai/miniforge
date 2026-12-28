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
(ns ai.miniforge.dag-executor.executor
  "Pluggable task execution backends.

   Provides a unified interface for task isolation using:
   - Kubernetes (K8s Jobs)
   - OCI containers (Docker / Podman)
   - Local worktree with semaphores (fallback)

   The executor contract abstracts how tasks get isolated environments
   for code generation and PR lifecycle operations.

   See:
   - protocols/executor.clj - Protocol definition
   - protocols/impl/runtime/oci_cli.clj - OCI-CLI implementation (Docker / Podman)
   - protocols/impl/kubernetes.clj - Kubernetes implementation
   - protocols/impl/worktree/executor.clj - Worktree fallback implementation
   - protocols/impl/host_guarded.clj - Host-git invariant wrapper"
  (:require
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.host-guarded :as host-guarded]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.selector :as selector]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as k8s]
   [ai.miniforge.dag-executor.protocols.impl.unavailable :as unavailable]
   [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree-executor]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Protocol Re-exports
;; ============================================================================
(def ^{:stratum 0} TaskExecutor
  "Protocol for task execution backends."
  proto/TaskExecutor)

(def ^{:stratum 0} executor-type proto/executor-type)

(def ^{:stratum 0} available? proto/available?)

(def ^{:stratum 0} acquire-environment! proto/acquire-environment!)

(def ^{:stratum 0} execute! proto/execute!)

(def ^{:stratum 0} exec-argv proto/exec-argv)

(def ^{:stratum 0} copy-to! proto/copy-to!)

(def ^{:stratum 0} copy-from! proto/copy-from!)

(def ^{:stratum 0} release-environment! proto/release-environment!)

(def ^{:stratum 0} environment-status proto/environment-status)

(def ^{:stratum 0} persist-workspace! proto/persist-workspace!)

(def ^{:stratum 0} restore-workspace! proto/restore-workspace!)

(def ^{:stratum 0} write-session-files! proto/write-session-files!)

(def ^{:stratum 0} remove-session-files! proto/remove-session-files!)

(def ^{:stratum 0} create-environment-record
  "Create an environment record."
  proto/create-environment-record)

;; ============================================================================
;; Factory Re-exports
;; ============================================================================
(def ^{:stratum 0} create-docker-executor
  "Create a Docker-backed OCI-CLI executor.

   Config:
   - :image - Container image for tasks (default from images.edn :default entry)
   - :network - Docker network to attach to
   - :docker-path - Path to docker binary (legacy alias for :executable)"
  oci-cli/create-docker-executor)

(def ^{:stratum 0} create-oci-cli-executor
  "Create an OCI-CLI executor for the runtime kind named on the config.

   Config:
   - :runtime-kind - :docker or :podman. :nerdctl is known but not yet
                     supported.
   - :executable - explicit path to the runtime CLI binary
   - :image - container image for tasks (default from images.edn :default entry)
   - :network - network to attach to"
  oci-cli/create-oci-cli-executor)

(defn ^{:stratum 0} create-selected-oci-executor
  "Create an OCI-CLI executor on the runtime `select-runtime` picks for
   `config` (N11-delta §3): an explicit :runtime-kind wins, otherwise the
   auto-probe winner (Podman first, then Docker). The legacy :docker-path
   alias names a Docker binary, so it counts as an explicit :docker.

   When selection fails (no runtime answers, an explicit kind is down, or
   an :executable override comes without a kind) the slot gets an
   UnavailableExecutor carrying the selection error: `available?` reports
   it and `select-executor` skips the slot. A rejected configuration never
   becomes a usable executor, and nothing switches runtime silently."
  [config]
  (let [config    (cond-> config
                    (and (:docker-path config) (nil? (:runtime-kind config)))
                    (assoc :runtime-kind :docker))
        selection (selector/select-runtime config)]
    (if (result/ok? selection)
      (oci-cli/create-oci-cli-executor
       (assoc config :runtime-kind (get-in selection [:data :kind])))
      (unavailable/->UnavailableExecutor (:error selection)))))

(def ^{:stratum 0} create-kubernetes-executor
  "Registry constructor; invalid budget settings remain an unavailable protocol instance."
  k8s/create-kubernetes-executor)

(def ^{:stratum 0} create-worktree-executor
  "Create a worktree-based executor (fallback).

   Config:
   - :base-path - Base directory for worktrees (default:
     `~/.miniforge/worktrees`). The old `/tmp/miniforge-worktrees`
     default was removed after the 2026-04-17 gates-workflow lost
     8+ minutes of working code to a tmpfs cleanup. Opt in via this
     key for ephemeral runs.
   - :max-concurrent - Max concurrent worktrees (default: 4)"
  worktree-executor/create-worktree-executor)

;; ============================================================================
;; OCI Image Management
;; ============================================================================
(def ^{:stratum 0} task-runner-images
  "Pre-defined task runner images that can be built from bundled Dockerfiles,
   the ones a task runs in (`images/task-runner-images`): no sidecar's.
   Keys: :minimal (Alpine), :clojure (full tooling)"
  (images/task-runner-images))

(def ^{:stratum 0} image-exists?
  "Check if a container image exists locally.
   (image-exists? descriptor image-name) -> boolean

   The descriptor argument is a runtime descriptor as produced by
   protocols.impl.runtime.descriptor/make-descriptor. nil falls back to
   the default Docker executable name (preserving the pre-N11-delta call
   sites that pass nil)."
  oci-img/image-exists?)

(def ^{:stratum 0} build-image!
  "Build a container image from a Dockerfile resource.
   (build-image! descriptor image-name dockerfile-resource-path) -> Result"
  oci-img/build-image!)

(def ^{:stratum 0} ensure-image!
  "Ensure a task runner image exists, building if necessary.
   (ensure-image! descriptor :minimal) -> Result
   (ensure-image! descriptor :clojure :force? true) -> Result"
  oci-img/ensure-image!)

(def ^{:stratum 0} ensure-all-images!
  "Ensure all task runner images are available.
   (ensure-all-images! descriptor) -> {:minimal Result :clojure Result}
   (ensure-all-images! descriptor :force? true) -> rebuilds all"
  oci-cli/ensure-all-images!)

;; ============================================================================
;; Executor Selection
;; ============================================================================
(def ^{:stratum 0} executor-priority
  "Preferred executor order. First available wins."
  [:kubernetes :docker :worktree])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} select-executor
  "Select the best available executor from a registry.

   Arguments:
   - executors: Map of executor-type -> executor instance
   - preferred: Optional preferred executor type

   Returns the first available executor, or nil if none available."
  [executors & {:keys [preferred]}]
  (let [order (if preferred
                (cons preferred (remove #{preferred} executor-priority))
                executor-priority)]
    (->> order
         (map #(get executors %))
         (filter some?)
         (filter #(let [r (available? %)]
                    (and (result/ok? r)
                         (:available? (:data r)))))
         first)))

(defn ^{:stratum 1} create-executor-registry
  "Create a registry of available executors.

   Arguments:
   - config: Configuration map with executor-specific settings
     {:kubernetes {:namespace string :image string ...}
      :docker {:image string :network string ...}
      :worktree {:base-path string :max-concurrent int ...}}

   Returns map of executor-type -> executor instance. The :docker slot
   holds the OCI-CLI executor on the selected container runtime (see
   `create-selected-oci-executor`), Docker or Podman.

   The worktree entry is wrapped in the host-git guard. Its environments
   are linked worktrees of the host checkout and share that checkout's
   config and refs, so a task run reaches the host through `git config`,
   `git remote set-url`, and `git fetch`. Kubernetes and OCI environments
   have their own git dir and need no wrapper."
  [config]
  (cond-> {}
    (:kubernetes config)
    (assoc :kubernetes (create-kubernetes-executor (:kubernetes config)))

    (:docker config)
    (assoc :docker (create-selected-oci-executor (:docker config)))

    ;; Worktree is always available as fallback
    true
    (assoc :worktree
           (host-guarded/guard-host-git
            (create-worktree-executor (get config :worktree {}))))))

(defn ^{:stratum 1} prepare-runtime-executor!
  "Create an OCI-CLI executor on the selected container runtime, with the
   required task runner image ensured to exist.

   Runtime selection per N11-delta §3 (`select-runtime`): an explicit
   :runtime-kind in `config` wins and fails loudly when that runtime is
   unavailable; otherwise the auto-probe order applies — Podman first,
   then Docker.

   Arguments:
   - config: executor config
     {:runtime-kind - optional explicit runtime kind (:docker | :podman)
      :image - image to use for tasks (default: bundled task-runner image)
      :image-type - which bundled image to ensure (:minimal or :clojure); a
                    key that is not in task-runner-images, such as a
                    sidecar's, is refused as :unknown-image-key
      :ensure-image? - whether to build image if missing (default: true)
      :executable - explicit path to the runtime CLI binary; requires an
                    explicit :runtime-kind (auto-probe cannot tell which
                    kind the binary is — selection fails loudly instead)}

   Returns {:executor OciCliExecutor :image-result Result :runtime <summary>}
   or an error Result (runtime selection or image build failure). :runtime
   carries the selection summary (:kind :selection :runtime-version, plus
   :probed on the auto path) for logs and diagnostics."
  [config]
  (let [selection (selector/select-runtime config)]
    (if-not (result/ok? selection)
      selection
      (let [kind          (get-in selection [:data :kind])
            image-type    (get config :image-type :minimal)
            ensure?       (get config :ensure-image? true)
            default-image (get-in task-runner-images [image-type :image])
            image         (or (:image config) default-image)
            ;; Rebuild the descriptor from the full config + selected kind so
            ;; image-side operations and the executor see the same runtime
            ;; configuration (executable overrides included).
            runtime       (descriptor/make-descriptor
                           (assoc config :runtime-kind kind))
            executor      (create-oci-cli-executor
                           (assoc config :runtime-kind kind :image image))
            summary       (dissoc (get selection :data) :descriptor)]
        (cond
          (not (contains? task-runner-images image-type))
          (result/err :unknown-image-key
                      (messages/t :oci/unknown-image-key {:key image-type :available (vec (sort (keys task-runner-images)))})
                      {:key image-type :available (keys task-runner-images)})

          ensure?
          (let [image-result (ensure-image! runtime image-type)]
            (if (result/ok? image-result)
              (result/ok {:executor executor
                          :image-result image-result
                          :runtime summary})
              image-result))

          :else
          (result/ok {:executor executor
                      :image-result nil
                      :runtime summary}))))))

;; ============================================================================
;; High-level Helpers
;; ============================================================================
(defn ^{:stratum 1} with-environment
  "Execute a function within an acquired environment.

   Automatically acquires and releases the environment.

   Arguments:
   - executor: TaskExecutor instance
   - task-id: Task UUID
   - config: Environment config
   - f: Function (fn [env-record] ...) to execute

   Returns result from f, or error if acquisition fails."
  [executor task-id config f]
  (let [acquire-result (acquire-environment! executor task-id config)]
    (if (result/err? acquire-result)
      acquire-result
      (let [env (:data acquire-result)]
        (try
          (f env)
          (finally
            (release-environment! executor (:environment-id env))))))))

(defn ^{:stratum 1} capture-provenance
  "Build a provenance record from a task execution result.

   Arguments:
   - task-id: String task identifier
   - executor: TaskExecutor instance (used to derive executor-type and image-digest)
   - exec-result: Map with execution outcome keys:
       :commands-executed  - vector of command strings that were run
       :started-at         - java.time.Instant when execution began
       :completed-at       - java.time.Instant when execution finished
       :exit-code          - integer exit code from the last command
       :stdout             - full stdout string (will be truncated to 500 chars)
       :stderr             - full stderr string (will be truncated to 500 chars)
       :image-digest       - (optional) OCI image digest string
       :environment-id     - (optional) environment identifier string

   Returns a provenance map conforming to the DAG-executor provenance record shape."
  [task-id executor exec-result]
  (let [{:keys [commands-executed started-at completed-at
                exit-code stdout stderr
                image-digest environment-id]} exec-result
        start-ms  (when started-at
                    (.toEpochMilli ^java.time.Instant started-at))
        end-ms    (when completed-at
                    (.toEpochMilli ^java.time.Instant completed-at))
        duration  (if (and start-ms end-ms) (- end-ms start-ms) 0)]
    {:provenance/task-id          (str task-id)
     :provenance/executor-type    (executor-type executor)
     :provenance/image-digest     image-digest
     :provenance/commands-executed (vec (or commands-executed []))
     :provenance/started-at       started-at
     :provenance/completed-at     completed-at
     :provenance/duration-ms      duration
     :provenance/exit-code        (or exit-code -1)
     :provenance/stdout-summary   (subs (or stdout "") 0 (min 500 (count (or stdout ""))))
     :provenance/stderr-summary   (subs (or stderr "") 0 (min 500 (count (or stderr ""))))
     :provenance/environment-id   (str (or environment-id ""))}))

(defn ^{:stratum 1} clone-and-checkout!
  "Clone a repository and checkout a branch in the environment.

   Arguments:
   - executor: TaskExecutor instance
   - environment-id: Environment ID
   - repo-url: Git repository URL
   - branch: Branch to checkout
   - opts: Additional options {:depth :sparse-paths}

   Returns result with checkout info."
  [executor environment-id repo-url branch opts]
  ;; Reject branches that start with '-': git parses them as options even in
  ;; argv-vector (no-shell) mode. Mirrors the safe-branch? guard in workspace.clj.
  (if (and (string? branch) (.startsWith ^String branch "-"))
    (result/err :invalid-branch
                (str "Branch must not start with '-': " (pr-str branch)))
    (let [depth-args (when (:depth opts) ["--depth" (str (:depth opts))])
          ;; Use a vector (no shell) + "--" end-of-options separator so git
          ;; cannot interpret a leading-dash repo-url as an option flag.
          ;; Matches the clone in oci_cli/capsule_git.clj's bootstrap-workspace!.
          clone-cmd (into ["git" "clone"] (concat (or depth-args []) ["--" repo-url "."]))
          clone-result (execute! executor environment-id clone-cmd
                                 {:timeout-ms 300000})]
      (if (and (result/ok? clone-result)
               (zero? (:exit-code (:data clone-result))))
        ;; Checkout branch — vector exec prevents shell metacharacter expansion.
        (let [checkout-result (execute! executor environment-id
                                        ["git" "checkout" branch]
                                        {:timeout-ms 60000})]
          (if (and (result/ok? checkout-result)
                   (zero? (:exit-code (:data checkout-result))))
            (result/ok {:cloned? true :branch branch})
            checkout-result))
        clone-result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare-docker-executor!
  "Create a Docker executor with images ensured to exist.

   Docker-explicit variant of `prepare-runtime-executor!`, kept for callers
   that specifically want Docker. Product paths should prefer
   `prepare-runtime-executor!`, which selects the host runtime (Podman
   first). Unlike the pre-selector behavior, this fails when Docker is
   unavailable instead of deferring the failure to first use.

   Arguments/return as `prepare-runtime-executor!`; also accepts
   {:docker-path - path to docker binary (legacy alias for :executable)}."
  [config]
  (prepare-runtime-executor! (assoc config :runtime-kind :docker)))

(defn ^{:stratum 2} with-provenance
  "Wraps `with-environment`, capturing a provenance record after task execution.

   Behaves identically to `with-environment` but records timing, exit code, and
   stdout/stderr from the final execute! call made inside f.

   f receives [env-record prov-atom] where prov-atom is an atom the caller may
   populate with the raw execute! result data.  After f returns, provenance is
   captured from @prov-atom and attached to the return value.

   Arguments:
   - executor: TaskExecutor instance
   - task-id: Task UUID (also used as the provenance task-id)
   - config: Environment config (same as with-environment)
   - f: Function (fn [env prov-atom] ...) to execute
        The function should reset! prov-atom with a map containing at minimum:
          :commands-executed, :started-at, :completed-at, :exit-code,
          :stdout, :stderr  (all optional; missing keys default gracefully)

   Returns {:result <value returned by f> :provenance <provenance-record>}
   or an error result if environment acquisition fails."
  [executor task-id config f]
  (let [prov-atom (atom {})
        inner-result (with-environment executor task-id config
                       (fn [env] (f env prov-atom)))]
    {:result     inner-result
     :provenance (capture-provenance task-id executor @prov-atom)}))

;; ============================================================================
;; Rich Comment
;; ============================================================================
(comment
  ;; -------------------------------------------------------------------------
  ;; Image Management (prep step for Docker executor)
  ;; -------------------------------------------------------------------------

  ;; Check what images are available to build
  task-runner-images
  ;; => {:minimal {:image "miniforge/task-runner:latest" ...}
  ;;     :clojure {:image "miniforge/task-runner-clojure:latest" ...}}

  ;; Check if an image exists locally
  (image-exists? nil "miniforge/task-runner:latest")

  ;; Ensure a specific image (builds if missing)
  (ensure-image! nil :minimal)
  (ensure-image! nil :clojure)

  ;; Force rebuild even if exists
  (ensure-image! nil :clojure :force? true)

  ;; Ensure all images
  (ensure-all-images! nil)
  ;; => {:minimal {:ok? true ...} :clojure {:ok? true ...}}

  ;; -------------------------------------------------------------------------
  ;; Recommended: prepare-docker-executor! (handles image + executor setup)
  ;; -------------------------------------------------------------------------

  ;; Create executor with image automatically ensured
  (def prep-result (prepare-docker-executor! {:image-type :clojure}))
  (def executor (:executor (:data prep-result)))

  ;; -------------------------------------------------------------------------
  ;; Manual executor setup
  ;; -------------------------------------------------------------------------

  ;; Create executor registry
  (def executors (create-executor-registry
                  {:docker {:image "miniforge/task-runner-clojure:latest"}
                   :worktree {:base-path "/tmp/mf-worktrees"}}))

  ;; Select best available
  (def executor (select-executor executors))
  (executor-type executor)  ; => :docker or :worktree

  ;; Check availability
  (available? executor)

  ;; Use environment
  (with-environment executor (random-uuid)
    {:repo-url "https://github.com/example/repo"
     :branch "main"}
    (fn [env]
      (execute! executor (:environment-id env)
                "ls -la"
                {:capture-output? true})))

  ;; -------------------------------------------------------------------------
  ;; Provenance capture
  ;; -------------------------------------------------------------------------

  ;; Build a provenance record from raw execution data
  (capture-provenance "task-abc" executor
                      {:commands-executed ["git clone ..." "ls -la"]
                       :started-at        (java.time.Instant/now)
                       :completed-at      (java.time.Instant/now)
                       :exit-code         0
                       :stdout            "total 8\n..."
                       :stderr            ""
                       :image-digest      "sha256:abc123"
                       :environment-id    "env-42"})

  ;; Run a task with automatic provenance capture
  (def prov-result
    (with-provenance executor (random-uuid)
      {:repo-url "https://github.com/example/repo" :branch "main"}
      (fn [env prov-atom]
        (let [started (java.time.Instant/now)
              r       (execute! executor (:environment-id env) "ls -la" {})]
          (reset! prov-atom {:commands-executed ["ls -la"]
                             :started-at        started
                             :completed-at      (java.time.Instant/now)
                             :exit-code         (:exit-code (:data r))
                             :stdout            (:stdout (:data r))
                             :stderr            (:stderr (:data r))
                             :environment-id    (:environment-id env)})
          r))))
  ;; => {:result {:ok? true :data {...}} :provenance {:provenance/task-id "..." ...}}

  ;; Manual lifecycle
  (def env-result (acquire-environment! executor (random-uuid)
                                        {:branch "feat/test"}))
  (def env-id (:environment-id (:data env-result)))

  (execute! executor env-id "git status" {})
  (release-environment! executor env-id)

  :leave-this-here)
