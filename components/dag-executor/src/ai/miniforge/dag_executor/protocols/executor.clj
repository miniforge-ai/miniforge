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
(ns ai.miniforge.dag-executor.protocols.executor
  "TaskExecutor protocol definition.

   Defines the contract for pluggable task execution backends that provide
   isolated environments for code generation and PR lifecycle operations.")

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; TaskExecutor Protocol
;; ============================================================================
(defprotocol ^{:stratum 0} TaskExecutor
  "Protocol for task execution backends.

   Implementations provide isolated environments where tasks can:
   - Clone/checkout repositories
   - Run code generation
   - Execute tests and validation
   - Create and push commits

   The protocol is designed to be backend-agnostic, supporting
   containers (Docker, K8s) and local worktree execution."

  (executor-type [this]
    "Return the executor type keyword: :kubernetes, :docker, :worktree")

  (available? [this]
    "Check if this executor backend is available.
     Returns result with {:available? bool :reason string}")

  (acquire-environment! [this task-id config]
    "Acquire an isolated execution environment for a task.

     Arguments:
     - task-id: UUID identifying the task
     - config: Environment configuration map
       {:repo-url string         ; Git repository URL
        :branch string           ; Branch to checkout
        :base-sha string         ; Base commit SHA
        :workdir string          ; Working directory inside environment
        :env map                 ; Environment variables (an :untrusted capsule keeps
                                 ;   only allowlisted names, the agent backend's
                                 ;   credentials and :env-passthrough)
        :env-passthrough coll    ; :env names an :untrusted capsule keeps
        :resources map           ; Resource limits {:cpu :memory}
        :timeout-ms long}        ; Acquisition timeout

     Returns result with:
     {:environment-id string    ; Unique ID for this environment
      :type keyword             ; :container, :worktree
      :workdir string           ; Path to working directory
      :metadata map}            ; Backend-specific metadata")

  (execute! [this environment-id command opts]
    "Execute a command in the environment.

     Arguments:
     - environment-id: ID from acquire-environment!
     - command: Command to execute (string or vector)
     - opts: Execution options
       {:timeout-ms long        ; Command timeout
        :env map                ; Additional env vars
        :workdir string         ; Override working directory
        :capture-output? bool   ; Capture stdout/stderr
        :git-credentials? bool  ; Container executors: authenticate this git
                                ; command to the repo bootstrapped into the
                                ; environment (origin holds no credential)
        :credential-env? bool}  ; :env holds a credential (GH_TOKEN, say).
                                ; With either flag an isolating executor
                                ; checks the workspace's git config first
                                ; (`credentialed?`), or refuses the command

     Returns result with:
     {:exit-code int
      :stdout string            ; If capture-output?
      :stderr string            ; If capture-output?
      :duration-ms long}
     A command stopped at its deadline also has `:timed-out? true` on the
     result itself, beside :data: its :exit-code alone could be the
     command's own. When a container executor had to stop the runtime CLI
     as well, `:captured {:stdout string :stderr string}` there is what it
     had read by then. A container command stopped because its output passed
     the capture limit has `:output-limit? true`.")

  (exec-argv [this environment-id command opts]
    "The host argv that runs `command` in the environment the way `execute!`
     runs it, for a caller that starts the process and reads its output
     itself (a streaming agent CLI call).

     Arguments:
     - environment-id: ID from acquire-environment!
     - command: Command to run (string or vector)
     - opts: {:timeout-ms long   ; the in-environment supervisor's deadline,
                                 ; with execute!'s default when absent
              :workdir string}   ; as execute! applies it
       An :env entry is refused: per-call entries need files the executor
       removes after its own call, which a caller-run process cannot do.

     With a deadline the argv passes the host process's stdin to the
     supervisor, which stops the command when that stdin closes, so the
     caller holds the stdin open until the command ends or must stop.

     Returns result with {:argv [string ...]}")

  (copy-to! [this environment-id local-path remote-path]
    "Copy files from host to environment.
     Returns result with {:copied-bytes long}")

  (copy-from! [this environment-id remote-path local-path]
    "Copy files from environment to host.
     Returns result with {:copied-bytes long}")

  (release-environment! [this environment-id]
    "Release and cleanup an execution environment.
     Returns result with {:released? bool}")

  (environment-status [this environment-id]
    "Get status of an execution environment.
     Returns result with:
     {:status keyword           ; :running, :stopped, :error, :unknown
      :created-at inst
      :resource-usage map}")

  (persist-workspace! [this environment-id opts]
    "Persist workspace state so it survives capsule destruction.
     For Docker: git add/commit/push to a task branch.
     For K8s/Fleet: upload to object store (future).

     Arguments:
     - environment-id: ID from acquire-environment!
     - opts: {:branch string         ; task branch name
              :message string         ; commit message
              :workdir string         ; workspace directory
              :base-sha string}       ; commit the workspace was cut from

     Returns result with {:persisted? bool :commit-sha string}")

  (restore-workspace! [this environment-id opts]
    "Restore workspace state from a previously persisted snapshot.
     For Docker: git fetch/checkout the task branch.
     For K8s/Fleet: download from object store (future).

     Arguments:
     - environment-id: ID from acquire-environment!
     - opts: {:branch string         ; task branch to restore
              :workdir string}        ; workspace directory

     Returns result with {:restored? bool :commit-sha string}")

  (write-session-files! [this environment-id session-id files]
    "Write an agent session's config files where the environment reads them
     and its task user cannot change them: `capsule-paths/session-dir` of
     `session-id`, on a mount that is read-only in the task container.

     Arguments:
     - environment-id: ID from acquire-environment!
     - session-id: a plain name (`capsule-paths/session-id-pattern`)
     - files: {file-name content-string}, plain names only

     Returns result with {:dir string}, the directory's path in the
     environment.")

  (remove-session-files! [this environment-id session-id]
    "Remove `session-id`'s session files written by write-session-files!.
     Returns result with {:removed? bool}"))

;; ============================================================================
;; Environment Record
;; ============================================================================
(defrecord ^{:stratum 0} ExecutionEnvironment
           [environment-id
            executor-type
            task-id
            workdir
            repo-url
            branch
            created-at
            status
            metadata])

(defn ^{:stratum 0} credentialed?
  "True when execute! OPTS run a command with a credential: one the
   executor resolves (:git-credentials?) or one the caller put in :env
   (:credential-env?)."
  [opts]
  (boolean (or (:git-credentials? opts) (:credential-env? opts))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-environment-record
  "Create an environment record."
  [environment-id exec-type task-id workdir opts]
  (map->ExecutionEnvironment
   {:environment-id environment-id
    :executor-type exec-type
    :task-id task-id
    :workdir workdir
    :repo-url (:repo-url opts)
    :branch (:branch opts)
    :created-at (java.util.Date.)
    :status :running
    :metadata (:metadata opts {})}))
