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
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes
  "Kubernetes executor implementation.

   Provides task isolation via Kubernetes Jobs. Each task gets its own
   Job/Pod with configurable resource limits and environment variables.

   The executor creates a Job that runs a sleep container, then uses
   kubectl exec to run commands in it. This allows interactive execution
   similar to Docker containers.

   The canonical job configuration is documented in:
   resources/executor/kubernetes/job-template.yaml"
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-acquisition :as acquisition]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-admission :as admission]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-defaults :as defaults]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-creation :as creation]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources :as resources]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-run-deadline :as run-deadline]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-settings :as settings]
   [ai.miniforge.dag-executor.protocols.impl.unavailable :as unavailable]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-merge :as capsule-merge]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.workspace :as workspace]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Configuration
;; ============================================================================
(def ^{:stratum 0 :private true} job-prefix
  "Preserve legacy names while server receipts distinguish Job incarnations."
  "miniforge-task-")

(def ^{:stratum 0 :private true} task-id-width
  "Retain the existing eight-character task suffix without changing workload names."
  8)

;; ============================================================================
;; Job Spec Generation
;; ============================================================================
(defn ^{:stratum 0} build-job-spec
  "Build a Kubernetes Job spec for task execution.

   The `task` container runs 'sleep infinity' to keep the pod alive for
   interactive command execution, as uid 1000 on a read-only root with
   writable /tmp, HOME and the workdir (`resources/capsule-workdir`), where
   the workspace volume is mounted. Its emptyDir volumes are root's, so
   its env marks the workdir safe for git (`workspace/safe-workdir-env`),
   and the `git-config` init container writes the image's global git
   config to HOME. The `session-writer` container, as another user, writes
   the session files `task` mounts read-only.

   The spec matches the canonical template at:
   resources/executor/kubernetes/job-template.yaml"
  [job-name namespace image workdir env-map resources task-id]
  {:apiVersion creation/api-version
   :kind creation/resource-kind
   :metadata {:name job-name
              :namespace namespace
              :labels {:app "miniforge"
                       :component "task-executor"
                       :task-id (str task-id)}
              :annotations {:miniforge.ai/task-id (str task-id)
                            :miniforge.ai/created-by "dag-executor"}}
   :spec {:activeDeadlineSeconds (:resources/timeout-seconds resources)
          :ttlSecondsAfterFinished 300  ; Cleanup completed jobs after 5 min
          :backoffLimit 0               ; No retries - handled at DAG scheduler level
          :completions 1
          :parallelism 1
          :template
          {:metadata {:labels {:app "miniforge"
                               :component "task-executor"
                               :job-name job-name}
                      ;; kubectl exec and cp reach the task container. A
                      ;; keyword key, as the Job's other keys: the Job
                      ;; round-trips through JSON, which keywordizes keys.
                      :annotations {:kubectl.kubernetes.io/default-container "task"}}
           :spec {:restartPolicy "Never"
                  :automountServiceAccountToken false
                  :terminationGracePeriodSeconds 10
                  :securityContext {:runAsUser resources/capsule-uid
                                    :runAsGroup resources/capsule-uid
                                    :fsGroup resources/capsule-uid
                                    :runAsNonRoot true
                                    :seccompProfile {:type "RuntimeDefault"}}
                  :initContainers
                  [{:name "git-config"
                    :image image
                    :imagePullPolicy "IfNotPresent"
                    :command ["sh" "-c" resources/git-config-script]
                    :env [{:name "HOME" :value capsule-paths/home}]
                    :resources {:limits {:memory "32Mi" :cpu "50m"}
                                :requests {:memory "16Mi" :cpu "10m"}}
                    :securityContext resources/container-security
                    :volumeMounts [{:name "home" :mountPath capsule-paths/home}]}]
                  :containers
                  [{:name "task"
                    :image image
                    :imagePullPolicy "IfNotPresent"
                    :workingDir (resources/capsule-workdir workdir)
                    :command resources/keep-alive
                    :env (resources/build-env-vars
                          (-> (update-vals (update-keys env-map name) str)
                              (assoc "HOME" capsule-paths/home)
                              (workspace/safe-workdir-env {} (resources/capsule-workdir workdir))))
                    :resources (resources/build-resource-spec resources)
                    :securityContext resources/container-security
                    :volumeMounts [{:name "workspace" :mountPath (resources/capsule-workdir workdir)}
                                   {:name "tmp" :mountPath "/tmp"}
                                   {:name "home" :mountPath capsule-paths/home}
                                   {:name "session" :mountPath capsule-paths/session-mount
                                    :readOnly true}]}
                   {:name resources/session-writer
                    :image image
                    :imagePullPolicy "IfNotPresent"
                    :command resources/keep-alive
                    :resources {:limits {:memory "32Mi" :cpu "50m"}
                                :requests {:memory "16Mi" :cpu "10m"}}
                    :securityContext (assoc resources/container-security
                                            :runAsUser resources/writer-uid :runAsGroup resources/writer-uid)
                    :volumeMounts [{:name "session" :mountPath capsule-paths/session-mount}]}]
                  :volumes [{:name "workspace" :emptyDir {:sizeLimit "1Gi"}}
                            {:name "tmp" :emptyDir {:sizeLimit "512Mi"}}
                            {:name "home" :emptyDir {:sizeLimit "512Mi"}}
                            {:name "session" :emptyDir {:sizeLimit "16Mi"}}]}}}})

;; ============================================================================
;; Kubernetes Operations
;; ============================================================================
(defn- ^{:stratum 0} marked-lookup
  "POD-RESULT, `client/get-pod-for-job`'s result, with `:timed-out? true`
   when the lookup ran out of the call's time (`:pod-timeout`), as the
   other executors mark a call that did."
  [pod-result]
  (cond-> pod-result
    (= :pod-timeout (get-in pod-result [:error :code])) (assoc :timed-out? true)))

(defn ^{:stratum 0} copy-to-pod
  "Copy files from host to pod."
  [kubectl-path namespace pod-name local-path remote-path]
  (let [result (client/run-kubectl-bounded kubectl-path client/copy-timeout-ms nil "cp" "-c" "task" local-path
                                           (str namespace "/" pod-name ":" remote-path))]
    (if (zero? (:exit result))
      (result/ok {:copied-bytes -1})
      (result/err :copy-failed (:err result)))))

(defn ^{:stratum 0} copy-from-pod
  "Copy files from pod to host."
  [kubectl-path namespace pod-name remote-path local-path]
  (let [result (client/run-kubectl-bounded kubectl-path client/copy-timeout-ms nil "cp" "-c" "task"
                                           (str namespace "/" pod-name ":" remote-path)
                                           local-path)]
    (if (zero? (:exit result))
      (result/ok {:copied-bytes -1})
      (result/err :copy-failed (:err result)))))

(defn ^{:stratum 0} delete-job
  "Delete a job and its pods."
  [kubectl-path namespace job-name]
  (let [result (client/run-kubectl kubectl-path
                                   "delete" "job" job-name "-n" namespace
                                   "--grace-period=5")]
    (result/ok {:released? (zero? (:exit result))})))

(defn ^{:stratum 0} get-job-status
  "Get the status of a job."
  [kubectl-path namespace job-name]
  (let [result (client/run-kubectl kubectl-path
                                   "get" "job" job-name "-n" namespace
                                   "-o" "jsonpath={.status.conditions[0].type}")]
    (if (zero? (:exit result))
      (result/ok {:status (case (str/trim (:out result))
                            "Complete" :stopped
                            "Failed" :error
                            "" :running
                            :unknown)
                  :raw (:out result)})
      (result/ok {:status :unknown :error (:err result)}))))

;------------------------------------------------------------------------------ Layer 1

;; ============================================================================
;; KubernetesExecutor Record
;; ============================================================================
(defrecord ^{:stratum 1} KubernetesExecutor [config operator-budget namespace image kubectl-path
                               ;; Runtime state: job-name -> pod-name mapping
                                             pod-cache]
  proto/TaskExecutor

  (executor-type [_this] :kubernetes)

  (available? [_this]
    (try+
      ;; A governed run's registry config carries its :deadline-ms.
      (result/ok (client/cluster-info kubectl-path (run-deadline/ms-left config (run-deadline/now-ms))))
      (catch Exception e
        (result/ok {:available? false :reason (.getMessage e)}))))

  (acquire-environment! [_this task-id env-config]
    ;; A run's deadline bounds the Job, its creation, the wait for its pod
    ;; and the pod's observation, each by the time left when it starts
    ;; (N11 §2.2); past it no Job is created.
    (let [left (run-deadline/ms-left env-config (run-deadline/now-ms))
          effective (settings/task-resources config operator-budget (:resources env-config) left)
          job-name (str job-prefix (subs (str task-id) 0 task-id-width))
          workdir (get env-config :workdir (resources/default-workdir))
          job-spec (build-job-spec job-name namespace image workdir
                                   (:env env-config)
                                   (:data effective)
                                   task-id)
          context {:job-name job-name
                   :task-id task-id
                   :workdir (resources/capsule-workdir workdir)
                   :namespace namespace
                   :options env-config}]
      (cond
        ;; Its Job's workspace is an empty volume that nothing clones into,
        ;; so a task with a repository would run without it and its persist
        ;; would find no repository: refused before any Job exists. The URL
        ;; is not echoed, since it can carry a credential.
        (some? (:repo-url env-config))
        (result/err :repo-url-unsupported (messages/t :kubernetes/repo-url-unsupported))

        (and left (not (pos? left))) (run-deadline/passed-result env-config)
        (result/err? effective) effective
        (resources/workdir-refusal workdir) (resources/workdir-refusal workdir)
        ;; Its Job does not merge a DAG task's parents into the workspace,
        ;; so a task that needs them is refused, not run on one parent.
        (capsule-merge/parents-given? env-config)
        (result/err :merge-parents-unsupported (messages/t :kubernetes/merge-parents-unsupported)
                    {:merge/parents (:workspace/merge-parents env-config)})
        :else
        (acquisition/acquire! #(creation/create! kubectl-path job-spec
                                                 (:kubernetes/creation-request-timeout-ms
                                                  (run-deadline/step-config config env-config)))
                              #(client/wait-for-pod-ready kubectl-path namespace job-name
                                                          (run-deadline/step-config config env-config))
                              (constantly nil)
                              (fn [created observed]
                                (admission/retain! pod-cache context kubectl-path
                                                   (:kubernetes/pod-observation-request-timeout-ms
                                                    (run-deadline/step-config config env-config))
                                                   created observed))))))

  (execute! [_this environment-id command opts]
    ;; The pod's workspace git config can't be checked here, as the OCI
    ;; executor checks it before a command with a credential: refuse.
    (if (proto/credentialed? opts)
      (result/err :credential-unsupported (messages/t :kubernetes/credential-unsupported))
      (try+
        (let [started (System/nanoTime)]
          (if-let [pod-name (get @pod-cache environment-id)]
            (kubernetes-exec/exec-in-pod kubectl-path namespace pod-name command opts started)
            ;; Not cached: the lookup runs within the call's deadline, and the
            ;; command gets what is left of it.
            (let [until (env-deadline/call-deadline started (:timeout-ms opts))
                  pod-result (client/get-pod-for-job kubectl-path namespace environment-id until)]
              (if (result/ok? pod-result)
                (let [pod-name (:pod-name (:data pod-result))]
                  (swap! pod-cache assoc environment-id pod-name)
                  (kubernetes-exec/exec-in-pod kubectl-path namespace pod-name command opts started))
                (marked-lookup pod-result)))))
        (catch Exception e
          (result/err :exec-failed (.getMessage e))))))

  (exec-argv [_this environment-id command opts]
    (try+
      (if (seq (:env opts))
        (result/err :env-unsupported
                    (messages/t :executor/exec-argv-env {:names (str (vec (sort-by str (keys (:env opts)))))}))
        ;; As execute!: the lookup runs within the call's deadline, and the
        ;; supervisor gets what is left of it.
        (let [until (env-deadline/call-deadline (System/nanoTime) (:timeout-ms opts))
              pod-result (if-let [pod-name (get @pod-cache environment-id)]
                           (result/ok {:pod-name pod-name})
                           (client/get-pod-for-job kubectl-path namespace environment-id until))]
          ;; The transport answers an interrupt with a failed reply and the
          ;; thread's flag set; here it stays an interrupt, flag and all.
          (when (.isInterrupted (Thread/currentThread))
            (throw (InterruptedException. (messages/t :kubernetes/pod-interrupted))))
          (if (result/ok? pod-result)
            (let [pod-name (get-in pod-result [:data :pod-name])]
              (swap! pod-cache assoc environment-id pod-name)
              (result/ok {:argv (kubernetes-exec/exec-argv (client/executable kubectl-path) namespace
                                                           pod-name (some-> until env-deadline/budget-ms) command)}))
            pod-result)))
      (catch InterruptedException interrupted
        (.interrupt (Thread/currentThread))
        (throw interrupted))
      (catch Error fatal (throw fatal))
      (catch Object _
        (result/err :exec-failed (ex-message (:throwable &throw-context))))))

  (copy-to! [_this environment-id local-path remote-path]
    (try+
      (if-let [pod-name (get @pod-cache environment-id)]
        (copy-to-pod kubectl-path namespace pod-name local-path remote-path)
        (result/err :pod-not-found (messages/t :kubernetes/pod-not-cached)))
      (catch Exception e
        (result/err :copy-failed (.getMessage e)))))

  (copy-from! [_this environment-id remote-path local-path]
    (try+
      (if-let [pod-name (get @pod-cache environment-id)]
        (copy-from-pod kubectl-path namespace pod-name remote-path local-path)
        (result/err :pod-not-found (messages/t :kubernetes/pod-not-cached)))
      (catch Exception e
        (result/err :copy-failed (.getMessage e)))))

  ;; run-kubectl-bounded returns a failed reply rather than throwing.
  (write-session-files! [_this environment-id session-id files]
    (if-let [bad (capsule-paths/invalid-names session-id files)]
      (result/err :invalid-session-files
                  (messages/t :executor/session-names-invalid {:names (str/join ", " (map pr-str bad))}))
      (if-let [pod-name (get @pod-cache environment-id)]
        (let [dir (capsule-paths/session-dir session-id)
              failed (some (fn [[file-name content]]
                             (let [r (client/run-kubectl-bounded kubectl-path client/copy-timeout-ms
                                                                 (.getBytes ^String content "UTF-8")
                                                                 "exec" "-i" pod-name "-n" namespace
                                                                 "-c" resources/session-writer "--" "sh" "-c"
                                                                 resources/write-session-file-script "sh" dir file-name)]
                               (when-not (zero? (:exit r)) r)))
                           files)]
          (if failed
            (result/err :session-files-failed (:err failed))
            (result/ok {:dir dir})))
        (result/err :pod-not-found (messages/t :kubernetes/pod-not-cached)))))

  (remove-session-files! [_this environment-id session-id]
    (if-let [bad (capsule-paths/invalid-names session-id {})]
      (result/err :invalid-session-files
                  (messages/t :executor/session-names-invalid {:names (str/join ", " (map pr-str bad))}))
      (if-let [pod-name (get @pod-cache environment-id)]
        (let [r (client/run-kubectl-bounded kubectl-path client/copy-timeout-ms nil
                                            "exec" pod-name "-n" namespace "-c" resources/session-writer
                                            "--" "rm" "-rf" (capsule-paths/session-dir session-id))]
          (if (zero? (:exit r))
            (result/ok {:removed? true})
            (result/err :session-files-failed (:err r))))
        (result/err :pod-not-found (messages/t :kubernetes/pod-not-cached)))))

  (release-environment! [_this environment-id]
    (try+
      ;; Remove from cache
      (swap! pod-cache dissoc environment-id)
      ;; Delete the job (will also delete pods)
      (delete-job kubectl-path namespace environment-id)
      (catch Exception e
        (result/err :release-failed (.getMessage e)))))

  (environment-status [_this environment-id]
    (try+
      (get-job-status kubectl-path namespace environment-id)
      (catch Exception e
        (result/ok {:status :unknown :error (.getMessage e)}))))

  ;; K8s persistence: git push (same as Docker). Fleet tier will use object store.
  (persist-workspace! [this environment-id opts]
    (let [exec! (fn [cmd] (proto/execute! this environment-id cmd
                                          {:workdir (get opts :workdir (resources/default-workdir))}))]
      (workspace/git-persist! exec! opts)))

  (restore-workspace! [this environment-id opts]
    (let [exec! (fn [cmd] (proto/execute! this environment-id cmd
                                          {:workdir (get opts :workdir (resources/default-workdir))}))]
      (workspace/git-restore! exec! opts))))

;------------------------------------------------------------------------------ Layer 2

;; ============================================================================
;; Factory
;; ============================================================================
(defn ^{:stratum 2} create-kubernetes-executor
  "Keep rejected budget settings in the registry as a non-dispatching executor."
  [config]
  (let [configured (settings/configure config)]
    (if (result/err? configured)
      (unavailable/->UnavailableExecutor (:error configured))
      (let [packaged (defaults/data)
            effective (:data configured)]
        (map->KubernetesExecutor
         {:config effective
          ;; What the operator set, apart from the packaged defaults.
          :operator-budget (select-keys config [:resources/timeout-seconds])
          :namespace (get config :namespace (:namespace packaged))
          :image (get config :image (:image packaged))
          :kubectl-path (:kubectl-path config)
          :pod-cache (atom {})})))))

(comment (create-kubernetes-executor {}))
