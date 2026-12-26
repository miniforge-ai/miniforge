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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli
  "OCI-CLI executor — generalized container executor parameterized by a
   runtime descriptor.

   Per-kind data (executable, capability set, container defaults, CLI flag
   dialect) lives in `runtime/registry.edn`. Default OCI image references
   live in `runtime/images.edn` (fully qualified per N11-delta §5).

   Currently supported runtime kinds: `:docker` (Phase 1) and `:podman`
   (Phase 2). `:nerdctl` is known but not supported; constructing a
   descriptor for it raises `:runtime/unsupported`.

   Adding a runtime is an EDN edit — flip the kind's `:supported?` to true,
   declare its `:capabilities`, `:defaults`, and any `:flags` overrides,
   and the executor picks it up without code changes.

   The executor record and its constructors live here. The definitions they
   are built from are split by concern into `oci-cli.process`,
   `oci-cli.env`, `oci-cli.git-credentials`, `oci-cli.image`,
   `oci-cli.container`, `oci-cli.capsule-git`, `oci-cli.acquisition`,
   `oci-cli.launch` and `oci-cli.git-helper`; this namespace refers to
   them."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition
    :refer [default-acquisition-timeout-ms removing-unless-ok without-interrupt]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git
    :refer [bootstrap-workspace! recorded-remote refused-credential remote-credential-env
            with-git-credentials workspace-exec-fn workspace-opts]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container
    :refer [container-git-count container-name-for copy-from-container copy-to-container create-container
            exec-in-container inspect-container open-egress? remove-attempt-containers remove-container
            stop-container]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.exec-args :refer [exec-args]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings :as git-helper-settings]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image
    :refer [container-image-digest ensure-image! ensure-task-image! image-env resolve-image-digest!
            task-runner-images]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch
    :refer [acquire-by-deadline default-workdir gate-before-deadline security-gate-check]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-exec-timeout-ms default-stop-timeout exec-deadline runtime-cmd]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.workspace :as workspace]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ensure-all-images!
  "Ensure all task runner images are available.

   Arguments:
   - descriptor: Runtime descriptor
   - opts: {:force? bool} - force rebuild all

   Returns map of image-key -> result."
  [descriptor & {:keys [force?] :or {force? false}}]
  (into {}
        (for [image-key (keys task-runner-images)]
          [image-key (ensure-image! descriptor image-key :force? force?)])))

;; ============================================================================
;; OciCliExecutor Record
;; ============================================================================
(defrecord ^{:stratum 0} OciCliExecutor [config descriptor image network git-remotes git-helpers session-root]
  ;; `session-root` is a delay of the host directory that holds each
  ;; container's session files (`session-files`); nil (as in tests that
  ;; build the record directly) mounts none.
  ;;
  ;; `git-remotes` is an atom of environment-id -> `git-remote`, recorded at
  ;; bootstrap so persist/restore can authenticate push and fetch per
  ;; command; nil (as in tests that build the record directly) disables it.
  ;;
  ;; Per-operation timeout guards (2026-07-18, follow-up to 2026-05-16 dogfood):
  ;; `acquire-environment!` is bounded by `with-acquisition-timeout` (PR #895).
  ;; `execute!`, `release-environment!`, `copy-to!`, and `copy-from!` each route
  ;; through `run-runtime-timed` / `run-runtime-process-timed` which use the
  ;; bounded `.waitFor(ms, TimeUnit/MILLISECONDS)` + `destroy-process-tree!` path,
  ;; so a stuck Docker daemon or hung pty causes a clean timeout error instead of
  ;; parking the JVM thread indefinitely.
  proto/TaskExecutor

  (executor-type [_this]
    (descriptor/kind descriptor))

  (available? [_this]
    (try
      ;; A governed run's registry config carries its :deadline-ms.
      (result/ok (if-let [deadline-ms (:deadline-ms config)]
                   (descriptor/runtime-info descriptor deadline-ms)
                   (descriptor/runtime-info descriptor)))
      (catch Exception e
        (result/ok {:available? false :reason (.getMessage e)}))))

  (acquire-environment! [this task-id env-config]
    ;; Bounded so a stuck daemon or hung image pull fails fast (default
    ;; 120 s, or env-config :acquisition-timeout-ms) instead of blocking the
    ;; workflow indefinitely, and by env-config's :deadline-ms when that is
    ;; sooner: an acquire running at the run's deadline stops then.
    (acquire-by-deadline
      env-config default-acquisition-timeout-ms (System/currentTimeMillis)
      (fn []
        ;; Lazy image build: a task image missing locally is built from its
        ;; bundled Dockerfile and never pulled, so a failed build ends the
        ;; acquire (`ensure-task-image!`).
        ;; Capsule security gate (runtime-* policies): resolve the pinned image
        ;; digest and check the plan BEFORE launch. A hard-stop (forbidden)
        ;; aborts the acquire without creating a container.
        ;; The image is built, its digest resolved (resolving pulls only a
        ;; digest-pinned image that is not a task image) and its ENV read
        ;; first, so the time left before a run's deadline is read after all
        ;; three and the capsule stops by that deadline. With none left, at
        ;; that read or after the gate, nothing launches.
        (let [built (ensure-task-image! descriptor image)
              digest (when (result/ok? built) (resolve-image-digest! descriptor image))
              env (when digest (image-env descriptor digest))
              session-config (session-files/with-session-mount
                              env-config (some-> session-root deref) (container-name-for task-id))
              gate-result (result/and-then
                           built
                           (fn [_]
                             (gate-before-deadline
                              session-config #(System/currentTimeMillis)
                              #(security-gate-check descriptor image %
                                                    (constantly digest) (constantly env)))))]
          (if (result/err? gate-result)
            gate-result
            (let [container-name (container-name-for task-id)
                  ;; Throws, so acquire fails before create, when a capsule
                  ;; of this name already holds the directory.
                  session-dir (some-> (:session-host-dir session-config) session-files/claim-dir! str)
                  workdir (get env-config :workdir default-workdir)
                  ;; Launch FROM the gate-checked plan: its digest as the
                  ;; immutable image reference, the plan itself as the
                  ;; execution plan — what runs is what was checked.
                  launch-plan (get-in gate-result [:data :launch-plan])
                  ;; A create that fails or throws, an interrupted one
                  ;; included, can leave the container it made. This
                  ;; attempt's containers are removed, out of reach of an
                  ;; interrupt, and once none is left the directory is too,
                  ;; so a later acquire of this name can claim it.
                  attempt (str (random-uuid))
                  release-attempt! (fn []
                                     (without-interrupt
                                      #(when (get-in (remove-attempt-containers descriptor attempt)
                                                     [:data :released?])
                                         (some-> session-dir session-files/delete-tree!))))
                  create-result (try+ (create-container descriptor
                                                        container-name
                                                        (:image-digest launch-plan)
                                                        workdir
                                                        (:env env-config)
                                                        (:resources env-config)
                                                        network
                                                        :attempt attempt
                                                        :execution-plan launch-plan)
                                      (catch Object _
                                        (release-attempt!)
                                        (throw+)))]
              (if (result/ok? create-result)
                ;; Only an ok result gives the caller an environment id to
                ;; release, so a bootstrap or record step that fails or
                ;; throws removes the container that started, and its git
                ;; helper. Its directory, and so its name's claim, is kept
                ;; while the container is not gone, as in
                ;; `release-environment!`.
                (let [helper (volatile! nil)]
                  (removing-unless-ok
                   #(let [removed (remove-container descriptor container-name)]
                      (some->> @helper (git-helper/remove! descriptor))
                      (when (get-in removed [:data :released?])
                        (some-> session-dir session-files/delete-tree!)))
                   (fn []
                     ;; A capsule with a repository gets a git helper
                     ;; (`git-helper/launch!`), launched before the clone.
                     (let [launched (if (:repo-url env-config)
                                      (git-helper/launch! descriptor container-name attempt
                                                          (:time-limit-ms launch-plan)
                                                          (config/load-config-resource git-helper-settings/resource-path))
                                      (result/ok nil))
                           _ (when (result/ok? launched) (vreset! helper (:data launched)))
                           ;; Bootstrap workspace: clone repo into container if repo-url provided (N11 §4.2)
                           bootstrap-result (if (result/ok? launched)
                                              (bootstrap-workspace! descriptor container-name workdir env-config)
                                              launched)]
                       (if (result/ok? bootstrap-result)
                         (let [clone-url (get-in bootstrap-result [:data :clone-url])
                               bootstrap-metadata (dissoc (:data bootstrap-result) :clone-url)
                               ;; Capture image SHA256 digest for evidence record (N11 §11 SHOULD)
                               image-digest (container-image-digest descriptor container-name)
                               ;; Surface the gate's non-blocking findings (rootless
                               ;; warning, host-mount review) on the environment record.
                               gate-warnings (get-in gate-result [:data :security/warnings])
                               gate-review   (get-in gate-result [:data :security/review])
                               ;; :egress/open? says whether the capsule can reach any
                               ;; host, for the governed open-egress warning
                               ;; (N11-delta-2 EG.41).
                               metadata (cond-> (merge (get create-result :data {})
                                                        bootstrap-metadata
                                                        {:egress/open? (open-egress? descriptor launch-plan)})
                                          image-digest (assoc :image-digest image-digest)
                                          (seq gate-warnings) (assoc :security/warnings gate-warnings)
                                          (seq gate-review)   (assoc :security/review gate-review))
                               remote   (recorded-remote env-config clone-url)]
                           (when remote
                             (some-> git-remotes (swap! assoc container-name remote)))
                           (when-let [helper (:data launched)]
                             (some-> git-helpers (swap! assoc container-name helper)))
                           ;; The record is returned to callers, so it carries the
                           ;; repo URL without any user:password@ it was given.
                           (result/ok (proto/create-environment-record
                                       container-name (descriptor/kind descriptor) task-id workdir
                                       (cond-> (assoc env-config :metadata metadata)
                                         remote (assoc :repo-url (:repo-url remote))))))
                         bootstrap-result)))))
                (do (release-attempt!)
                    create-result))))))
      ;; An acquire that finishes after the deadline, ok, holds a container
      ;; the caller has no id for: release it.
      #(when (result/ok? %)
         (proto/release-environment! this (get-in % [:data :environment-id])))))

  (execute! [_this environment-id command opts]
    (try
      ;; The credential lookup runs within the call's deadline, and the
      ;; command gets what is left of it. A refused token fails the command.
      (let [started  (System/nanoTime)
            until    (exec-deadline started opts)
            cred-env (delay (remote-credential-env descriptor git-remotes environment-id until))]
        (or (refused-credential (:git-credentials? opts) cred-env)
            (exec-in-container descriptor environment-id command
                               (with-git-credentials
                                 opts cred-env
                                 (delay (container-git-count descriptor environment-id until)))
                               started)))
      (catch Exception e
        (result/err :exec-failed (.getMessage e)))))

  (exec-argv [_this environment-id command opts]
    (if (seq (:env opts))
      (result/err :env-unsupported
                  (messages/t :executor/exec-argv-env {:names (str (vec (sort-by str (keys (:env opts)))))}))
      ;; execute!'s deadline, its default included (`exec-deadline`).
      (result/ok {:argv (apply runtime-cmd descriptor
                               (exec-args environment-id command opts
                                          (get opts :timeout-ms default-exec-timeout-ms) []))})))

  (copy-to! [_this environment-id local-path remote-path]
    (try
      (copy-to-container descriptor environment-id local-path remote-path)
      (catch Exception e
        (result/err :copy-failed (.getMessage e)))))

  (copy-from! [_this environment-id remote-path local-path]
    (try
      (copy-from-container descriptor environment-id remote-path local-path)
      (catch Exception e
        (result/err :copy-failed (.getMessage e)))))

  (write-session-files! [_this environment-id session-id files]
    (try+
      (session-files/write-files! (some-> session-root deref) environment-id session-id files)
      (catch java.io.IOException e
        (result/err :session-files-failed (.getMessage e)))))

  (remove-session-files! [_this environment-id session-id]
    (try+
      (session-files/remove-files! (some-> session-root deref) environment-id session-id)
      (catch java.io.IOException e
        (result/err :session-files-failed (.getMessage e)))))

  (release-environment! [_this environment-id]
    (try
      (stop-container descriptor environment-id default-stop-timeout)
      (let [removed (remove-container descriptor environment-id)
            helper  (some-> git-helpers deref (get environment-id))
            ;; The git helper goes once the capsule is gone, and stays
            ;; recorded until it is gone too, so a later release retries it.
            helper-removed (when (and helper (get-in removed [:data :released?]))
                             (git-helper/remove! descriptor helper))]
        ;; Keep the recorded remote until the container is really gone: a
        ;; capsule that is still there may still have work to persist.
        (when (get-in removed [:data :released?])
          (some-> git-remotes (swap! dissoc environment-id))
          (when (and session-root (realized? session-root))
            (some-> (session-files/mounted-dir @session-root environment-id) session-files/delete-tree!)))
        (when (get-in helper-removed [:data :released?])
          (swap! git-helpers dissoc environment-id))
        (if (and helper-removed (not (get-in helper-removed [:data :released?])))
          helper-removed
          removed))
      (catch Exception e
        (result/err :release-failed (.getMessage e)))))

  (environment-status [_this environment-id]
    (try
      (inspect-container descriptor environment-id)
      (catch Exception e
        (result/ok {:status :unknown :error (.getMessage e)}))))

  (persist-workspace! [_this environment-id opts]
    (let [cred-env (delay (remote-credential-env descriptor git-remotes environment-id nil))
          exec!    (workspace-exec-fn descriptor environment-id
                                      (get opts :workdir default-workdir) cred-env
                                      (some-> git-remotes deref (get environment-id)))]
      (or (refused-credential (get opts :push? true) cred-env)
          (workspace/git-persist! exec! (workspace-opts opts git-remotes environment-id)))))

  (restore-workspace! [_this environment-id opts]
    (let [cred-env (delay (remote-credential-env descriptor git-remotes environment-id nil))
          exec!    (workspace-exec-fn descriptor environment-id
                                      (get opts :workdir default-workdir) cred-env
                                      (some-> git-remotes deref (get environment-id)))]
      (or (refused-credential true cred-env)
          (workspace/git-restore! exec! (workspace-opts opts git-remotes environment-id))))))

;------------------------------------------------------------------------------ Layer 1

;; ============================================================================
;; Factory
;; ============================================================================
(defn ^{:stratum 1} create-oci-cli-executor
  "Create an OCI-CLI executor for the runtime kind named by `:runtime-kind`
   on the config map.

   Config:
   - :runtime-kind — :docker (default) or :podman. :nerdctl is known but
                     not yet supported.
   - :executable   — explicit path to the runtime CLI binary
   - :image        — container image for tasks (default from images.edn :default entry)
   - :network      — network name to attach to (legacy; execution-plan
                     network-profile takes precedence when present)"
  [config]
  (let [descriptor (descriptor/make-descriptor config)]
    (map->OciCliExecutor
     {:config      config
      :descriptor  descriptor
      :image       (get config :image (images/default-image))
      :network     (:network config)
      :git-remotes (atom {})
      :git-helpers (atom {})
      :session-root (delay (session-files/root!))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-docker-executor
  "Create a Docker-backed OCI-CLI executor.

   Preserved as the back-compat factory name for callers that predate
   N11-delta. Equivalent to `create-oci-cli-executor` with
   `{:runtime-kind :docker}`.

   Config:
   - :image       — container image for tasks (default from images.edn :default entry)
   - :network     — network to attach to
   - :docker-path — path to the docker binary (legacy alias for :executable)"
  [config]
  (create-oci-cli-executor (assoc config :runtime-kind :docker)))
