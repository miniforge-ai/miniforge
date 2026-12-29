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
   `oci-cli.container`, `oci-cli.capsule-git`, `oci-cli.acquisition` and
   `oci-cli.launch`; this namespace refers to them."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition
    :refer [attaching-on-throw cleaning-up-on-throw default-acquisition-timeout-ms removing-unless-ok
            without-interrupt]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git
    :refer [bootstrap-workspace! recorded-remote refused-credential remote-credential-env
            with-git-credentials workspace-exec-fn workspace-opts]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container
    :refer [attempt-label container-git-count container-name-for copy-from-container copy-to-container
            create-container exec-in-container inspect-container new-attempt open-egress?
            remove-attempt-containers remove-container stop-container]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.exec-args :refer [exec-args]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire :as gateway-acquire]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image
    :refer [buildable-images container-image-digest ensure-image! ensure-task-image! image-env
            resolve-image! sidecar-image-refusal]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch
    :refer [acquire-by-deadline default-workdir gate-before-deadline security-gate-check]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-exec-timeout-ms default-stop-timeout exec-deadline runtime-cmd]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.workspace :as workspace]
   [ai.miniforge.logging.interface :as log]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ensure-all-images!
  "Ensure every image of the catalog build is available: the task runners
   and the images marked :sidecar? (`buildable-images`).

   Arguments:
   - descriptor: Runtime descriptor
   - opts: {:force? bool} - force rebuild all

   Returns map of image-key -> result."
  [descriptor & {:keys [force?] :or {force? false}}]
  (into {}
        (for [image-key (keys buildable-images)]
          [image-key (ensure-image! descriptor image-key :force? force?)])))

;; ============================================================================
;; OciCliExecutor Record
;; ============================================================================
(defrecord ^{:stratum 0} OciCliExecutor [config descriptor image network git-remotes session-root gateways
                                         runtime-facts]
  ;; `gateways` is an atom of environment-id -> the model gateway's
  ;; `gateway-sidecar/start!` record, put there before the capsule is
  ;; created, so release finds it by environment id; nil (as in tests that
  ;; build the record directly) refuses a launch that names a gateway.
  ;;
  ;; `runtime-facts` derefs to the runtime's live facts
  ;; (`network/runtime-facts`), read by the first gateway launch whose
  ;; profile needs an isolated network (N11-delta-2 §8.1) and kept once a
  ;; read succeeds (`network/kept-once-read`); a failed read is made again
  ;; by the next such launch. nil (as in tests that build the record
  ;; directly) refuses that launch.
  ;;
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
        ;; A launch whose env-config names :model-gateway/backend gets its
        ;; gateway's refusals before either, and an env-config with the
        ;; gateway's URL and token in place of the credential, which the
        ;; gate checks and every later step uses.
        ;; The image is built, its digest resolved (resolving pulls only a
        ;; digest-pinned image that is not a task image) with its sidecar
        ;; label, which refuses it however it was named, with no ENV read,
        ;; and the ENV of any other image read first, so the time left
        ;; before a run's deadline is read after all three, and again just
        ;; before the create, and the capsule stops by that deadline. With
        ;; none left, at a read or after a gate, nothing launches.
       (let [attempt (new-attempt)
             container-name (container-name-for task-id attempt)
             prepared (gateway-acquire/prepare descriptor gateways runtime-facts container-name attempt
                                               env-config (into {} (System/getenv)) (System/currentTimeMillis))
             env-config (get-in prepared [:data :env-config] env-config)
             built (result/and-then prepared (fn [_] (ensure-task-image! descriptor image)))
             resolved (when (result/ok? built) (resolve-image! descriptor image))
             digest (:digest resolved)
             env (when (and digest (not (:sidecar resolved))) (image-env descriptor digest))
             session-config (when (result/ok? built)
                              (session-files/with-session-mount
                                env-config (some-> session-root deref) container-name))
             gate! (fn []
                     (if (:sidecar resolved)
                       (sidecar-image-refusal image)
                       (gate-before-deadline
                        session-config #(System/currentTimeMillis)
                        #(security-gate-check descriptor image %
                                              (constantly digest) (constantly env)))))
             gate-result (result/and-then built (fn [_] (gate!)))]
         (if (result/err? gate-result)
           gate-result
           (let [;; Throws, so acquire fails before create, when a capsule
                  ;; of this name already holds the directory.
                 session-dir (some-> (:session-host-dir session-config) session-files/claim-dir! str)
                 workdir (get env-config :workdir default-workdir)
                  ;; A create that fails or throws, an interrupted one
                  ;; included, can leave the container it made. This
                  ;; attempt's containers are removed, out of reach of an
                  ;; interrupt, and once none is left the directory is too,
                  ;; so a later acquire of this name can claim it. The
                  ;; model gateway's sidecar starts, and is recorded, before
                  ;; the capsule (§5.8.9), and is released after it.
                  ;; Each rollback runs the capsule's removal, releases
                  ;; the gateway, a failed release tried once more and
                  ;; one that fails again naming what it left
                  ;; (`rollback-release!`), then deletes the directory once the
                  ;; capsule is gone, so a directory that cannot be deleted
                  ;; never keeps the gateway. A removal that throws still
                  ;; releases the gateway and keeps the directory, and so
                  ;; does a removal that leaves the capsule: the directory
                  ;; is mounted into it, and its claim keeps the name from
                  ;; another acquire while the capsule may still be there.
                  ;; A gateway release that throws still deletes the
                  ;; directory once the capsule is gone. It returns the
                  ;; gateway's outcome, which the failure it follows keeps;
                  ;; a throw carries that outcome.
                 rollback! (fn [remove-capsule!]
                             (let [release-gateway! #(gateway-acquire/rollback-release! descriptor gateways
                                                                                        container-name attempt)
                                   capsule (cleaning-up-on-throw release-gateway! remove-capsule!)
                                   delete-dir! #(when (get-in capsule [:data :released?])
                                                  (some-> session-dir session-files/delete-tree!))
                                   gateway (cleaning-up-on-throw delete-dir! release-gateway!)]
                               (attaching-on-throw gateway delete-dir!)
                               gateway))
                  ;; A start that fails, returned or thrown, created no
                  ;; capsule, so its rollback lists none.
                 release-start! (fn [] (without-interrupt #(rollback! (constantly (result/ok {:released? true})))))
                 release-attempt! (fn []
                                    (without-interrupt
                                     #(rollback! (partial remove-attempt-containers
                                                          descriptor attempt attempt-label container-name))))
                 started (cleaning-up-on-throw
                          release-start!
                          #(gateway-acquire/start! descriptor gateways (get-in prepared [:data :launch])
                                                   (gateway-acquire/image-wait-ms env-config)))
                  ;; The gate runs again after the gateway's start, with the
                  ;; time left then, so the capsule's keep-alive does not
                  ;; include the time the start took. The keep-alive counts
                  ;; from the capsule's own start, in whole seconds rounded
                  ;; up (`launch/keep-alive-command`). A deadline passed by
                  ;; then launches nothing, and the gateway goes as for a
                  ;; failed start. A launch without a gateway keeps its one
                  ;; gate. The record takes the warnings of the gate the
                  ;; capsule launches from.
                 launch-gate (cond
                               (not (result/ok? started))        started
                               (get-in prepared [:data :launch]) (cleaning-up-on-throw release-start! gate!)
                               :else                             gate-result)
                  ;; Launch FROM the gate-checked plan: its digest as the
                  ;; immutable image reference, the plan itself as the
                  ;; execution plan — what runs is what was checked.
                 launch-plan (get-in launch-gate [:data :launch-plan])
                 create-result (if-not (result/ok? launch-gate)
                                 launch-gate
                                 (cleaning-up-on-throw
                                  release-attempt!
                                  #(create-container descriptor
                                                     container-name
                                                     (:image-digest launch-plan)
                                                     workdir
                                                     (:env env-config)
                                                     (:resources env-config)
                                                     network
                                                     :attempt attempt
                                                     :execution-plan launch-plan)))]
             (if (result/ok? create-result)
                ;; Only an ok result gives the caller an environment id to
                ;; release, so a bootstrap or record step that fails or
                ;; throws removes the container that started. Its directory,
                ;; and so its name's claim, is kept while the container is
                ;; not gone, as in `release-environment!`.
               (removing-unless-ok
                #(rollback! (partial remove-container descriptor container-name))
                (fn []
                   ;; The capsule joins its gateway's network, then bootstraps
                   ;; its workspace: clone repo into container if repo-url
                   ;; provided (N11 §4.2)
                  (let [attached (gateway-acquire/attach! descriptor (:data started)
                                                          (get-in create-result [:data :container-id]))
                        bootstrap-result (if (result/ok? attached)
                                           (bootstrap-workspace! descriptor container-name workdir env-config)
                                           attached)]
                    (if (result/ok? bootstrap-result)
                      (let [clone-url (get-in bootstrap-result [:data :clone-url])
                            bootstrap-metadata (dissoc (:data bootstrap-result) :clone-url)
                             ;; Capture image SHA256 digest for evidence record (N11 §11 SHOULD)
                            image-digest (container-image-digest descriptor container-name)
                             ;; Surface the gate's non-blocking findings (rootless
                             ;; warning, host-mount review) on the environment record.
                            gate-warnings (get-in launch-gate [:data :security/warnings])
                            gate-review   (get-in launch-gate [:data :security/review])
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
                         ;; The record is returned to callers, so it carries the
                         ;; repo URL without any user:password@ it was given.
                        (result/ok (proto/create-environment-record
                                    container-name (descriptor/kind descriptor) task-id workdir
                                    (cond-> (assoc env-config :metadata metadata)
                                      remote (assoc :repo-url (:repo-url remote))))))
                      bootstrap-result)))
                gateway-acquire/merged-release)
               (gateway-acquire/merged-release
                create-result
                (attaching-on-throw create-result (if (result/ok? launch-gate) release-attempt! release-start!))))))))
      ;; An acquire that finishes after its caller stopped waiting (the
      ;; deadline, or an interrupt of the caller), ok, holds a container
      ;; the caller has no id for: release it, logging a release that
      ;; fails or throws. One that failed is logged when its gateway's
      ;; rollback release left a record (`late-failure!`).
     #(if (result/ok? %)
        (let [environment-id (get-in % [:data :environment-id])]
          (gateway-acquire/late-release! (:logger this) gateways environment-id
                                         (fn [] (proto/release-environment! this environment-id))))
        (gateway-acquire/late-failure! (:logger this) %))))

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
    ;; The capsule first, then its model gateway, whether or not the
    ;; capsule's release succeeded (§5.8.9). An Error in the capsule's
    ;; release still releases the gateway, and is rethrown with its outcome.
    ;; A gateway release that throws carries the capsule's result.
    (let [release-gateway! #(gateway-acquire/release! descriptor gateways environment-id nil)
          capsule (cleaning-up-on-throw
                   release-gateway!
                   #(try
                      (stop-container descriptor environment-id default-stop-timeout)
                      (let [removed (remove-container descriptor environment-id)]
                        ;; Keep the recorded remote until the container is really gone: a
                        ;; capsule that is still there may still have work to persist.
                        (when (get-in removed [:data :released?])
                          (some-> git-remotes (swap! dissoc environment-id))
                          (when (and session-root (realized? session-root))
                            (some-> (session-files/mounted-dir @session-root environment-id) session-files/delete-tree!)))
                        removed)
                      (catch Exception e
                        (result/err :release-failed (.getMessage e)))))]
      (gateway-acquire/merged-release capsule (attaching-on-throw capsule release-gateway!))))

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
      :gateways    (atom {})
      :runtime-facts (network/kept-once-read (partial network/runtime-facts descriptor))
      :session-root (delay (session-files/root!))
      :logger      (get config :logger (log/create-logger {:min-level :info :output :edn}))})))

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
