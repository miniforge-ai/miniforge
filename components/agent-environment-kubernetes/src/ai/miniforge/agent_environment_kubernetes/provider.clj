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
(ns ai.miniforge.agent-environment-kubernetes.provider
  "The Kubernetes environment provider: one namespace and one pod per
   environment. An acquire returns once the workload and every declared
   service are ready, or fails at the bound. Every later call first checks
   the cluster and namespace UID the handle names, and the profile for exec,
   file and check calls; an unreadable namespace is an anomaly, never absent.
   For the readiness judge it reads the namespace's objects in one list and
   runs TCP and HTTP checks in check pods, command checks in the workload
   container; a cancel also deletes the check pods."
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.kubectl :as kubectl]
   [ai.miniforge.agent-environment-kubernetes.check-pod :as check-pod]
   [ai.miniforge.agent-environment-kubernetes.checks :as checks]
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.files :as files]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-kubernetes.observation :as observation]
   [ai.miniforge.agent-environment-kubernetes.readiness :as readiness]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.agent-environment-kubernetes.step :as step]
   [ai.miniforge.agent-environment-kubernetes.termination :as termination]
   [ai.miniforge.agent-environment-kubernetes.worker-guard :as guard]
   [ai.miniforge.agent-environment-kubernetes.workload :as workload]
   [ai.miniforge.agent-environment-kubernetes.workload-input :as input]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} still-running-exit
  "Exit status of `cancel-script` when a workload process is still running
   after the signal."
  3)

(def ^{:stratum 0} proc-root
  "Where the container's process table is mounted. It is passed to
   `cancel-script` as an argument, never read from the environment, which
   the workload's image sets."
  "/proc")

(defn- ^{:stratum 0} missing [target]
  (anomaly/sub-anomaly :not-found :anomalies.agent-environment-kubernetes/target-missing
                       (msg/t :anomalies.agent-environment-kubernetes/target-missing) {:target target}))

(defn- ^{:stratum 0} cluster-mismatch
  [target known]
  (anomaly/sub-anomaly :conflict :anomalies.agent-environment-kubernetes/cluster-mismatch
                       (msg/t :anomalies.agent-environment-kubernetes/cluster-mismatch)
                       {:target target :cluster/uid (:cluster/uid known)}))

(defn- ^{:stratum 0} profile-changed
  [target known]
  (anomaly/sub-anomaly :conflict :anomalies.agent-environment-kubernetes/profile-changed
                       (msg/t :anomalies.agent-environment-kubernetes/profile-changed)
                       {:target target :namespace/profile (:namespace/profile known)}))

(defn- ^{:stratum 0} on-namespace
  "`target` with its namespace's own UID, as manifests and file calls take it, and the isolation level `known`, the
   namespace as read, records, which a check pod is labelled and placed for."
  [target bound known]
  (assoc target :target/uid (:handle/namespace-uid bound) :target/isolation (:namespace/isolation known)))

(defn- ^{:stratum 0} workload-exec
  [run placed argv stdin]
  (cluster/exec run (:target/namespace placed) (manifests/pod-name (:target/uid placed)) argv stdin))

(defn- ^{:stratum 0} exec-result [result]
  (if (anomaly/anomaly? result)
    (cluster/marked-if-unseen result)
    {:exec/exit (:kubectl/exit result) :exec/stdout (:kubectl/out result) :exec/stderr (:kubectl/err result)}))

(defn- ^{:stratum 0} runner-for
  "The kubectl port for one operation, pinned to the API server and TLS
   hostname the context names at its start, so a kubeconfig retargeted
   mid-operation cannot redirect later calls; or
   `server-unresolved` for every call. A deadline given bounds each call;
   with `:operation` it bounds the whole operation, every call getting what
   is left of one deadline."
  ([provider timeout-ms] (runner-for provider timeout-ms nil))
  ([{:keys [settings runner]} timeout-ms bound]
   (let [timed (cond-> settings
                 (= :operation bound) (assoc :kubernetes/deadline-nanos (kubectl/deadline-in timeout-ms)))
         endpoint (cluster/endpoint (partial runner timed))
         pinned (cond-> (merge timed endpoint)
                  timeout-ms (assoc :kubernetes/command-timeout-ms timeout-ms))]
     (if (anomaly/anomaly? endpoint) (constantly endpoint) (partial runner pinned)))))

(defn- ^{:stratum 0} approved-cluster? [provider run]
  (if-let [{:keys [cluster]} (::acquisition provider)]
    (let [result (cluster/parsed (run ["get" "namespace" handle/cluster-namespace "-o" "json"] nil))
          metadata (:metadata result)]
      (and (= handle/cluster-namespace (:name metadata)) (= cluster (:uid metadata))))
    true))

(defn- ^{:stratum 0} deadline-ms
  "An operation's budget: a wait of `seconds` plus one ordinary call's
   timeout for all its other calls, which take well under a second each."
  [settings seconds]
  (+ (* 1000 seconds) (:kubernetes/command-timeout-ms settings)))

(defn- ^{:stratum 0} namespace-outcome
  "Applied with the created UID, failed when none was sent, it never
   started, or it was refused.
   A create whose answer was lost is uncertain even when the name then
   reads absent, since the request may still commit; the lifecycle
   recovers it by generation and cleans it up."
  [created uid]
  (cond
    uid :outcome/applied
    (or (nil? created) (cluster/refused? created) (cluster/unsent? created)) :outcome/failed
    :else :outcome/uncertain))

(defn- ^{:stratum 0} revoke!
  "Delete by the verified namespace UID. Repeating an acknowledged delete succeeds."
  [run target]
  (let [args ["rolebinding" (room/binding-name target) "-n" (:target/namespace target) "--ignore-not-found"]
        deleted (run (into ["delete"] (conj args "--wait=false")) nil)
        after (when (cluster/ok? deleted) (run (into ["get"] (conj args "-o" "name")) nil))]
    (if (and after (cluster/ok? after) (= "" (:kubectl/out after))) :outcome/applied :outcome/uncertain)))

(defn ^{:stratum 0} system-now
  "The provider's clock: the current time."
  []
  (Instant/now))

(defn- ^{:stratum 0} capabilities-of
  "What the settings offer: each isolation level they map, and the ceilings."
  [settings]
  (let [offered (set (keys (:kubernetes/runtimes settings)))]
    (cond-> {:capabilities/provider :provider/kubernetes
             :capabilities/isolation offered
             :capabilities/max-limits (:kubernetes/max-limits settings)}
      (room/supported? settings) (assoc :capabilities/namespace-key? true))))

(defn- ^{:stratum 0} observed-state
  "What `observe` reports for a namespace read as `known`. Ready only when
   the namespace's own isolation label, set at provision, is mapped in the
   settings, its profile hash is current, and its UID-bound pod is Ready,
   carries that same label, runs on that mapping's RuntimeClass and shows
   every declared service ready: a replacement pod labelled or placed for
   weaker isolation is never ready."
  [settings run {:target/keys [namespace] :as target} known guarded?]
  (let [uid (:namespace/uid known)
        label (:namespace/isolation known)
        runtime (when label (get-in settings [:kubernetes/runtimes (keyword "isolation" label)]))
        read-pod (if guarded? cluster/observe-pod cluster/pod-state)
        identify (if guarded? cluster/guarded-identity cluster/namespace-identity)
        pod (when uid (read-pod run namespace (manifests/pod-name uid)))
        environment-uid (when uid (handle/environment-uid (:cluster/uid known) uid))
        ready? (and (not (:namespace/terminating? known))
                    (handle/current-profile? settings known) (readiness/ready? settings runtime label pod)
                    (guard/allowed? settings run target known pod identify))]
    (cond
      (anomaly/anomaly? pod) pod
      (and guarded? (:pod/uid pod) (:target/workload-uid target)
           (not= (:target/workload-uid target) (:pod/uid pod))) (cluster/unreadable {})
      (and guarded? (anomaly/anomaly? ready?)) ready?
      :else {:observed/uid environment-uid :observed/generation (:namespace/generation known) :observed/ready? (true? ready?)})))

(defn- ^{:stratum 0} namespace-read
  "Through `run`, the observed state of `placed`'s namespace for `target`,
   from one list of its objects and one of the nodes' architectures; or the
   first read's anomaly."
  [settings target run placed]
  (let [namespace (:target/namespace placed)
        listed (run ["get" observation/listed-kinds "-n" namespace "-o" "json"] nil)
        nodes (when (cluster/ok? listed) (run observation/node-query nil))
        objects (cluster/parsed listed)]
    (cond
      (not (cluster/ok? listed)) (cluster/unreadable listed)
      (anomaly/anomaly? objects) objects
      (not (cluster/ok? nodes)) (cluster/unreadable nodes)
      :else (observation/observed-state (:target/uid target) namespace (:kubernetes/cluster-domain settings)
                                        (observation/node-architectures (:kubectl/out nodes)) objects))))

(defn- ^{:stratum 0} observe-answer
  "A namespace read's `state` as the port promises: `observe-interrupted`
   while the thread's interrupt is set, which stays set; `observe-timeout`
   once `deadline` has passed, for a state built late as for a failed read;
   else as it is."
  [state timeout-ms deadline]
  (cond
    (.isInterrupted (Thread/currentThread)) (env/port-anomaly :anomalies.agent-environment/observe-interrupted {})
    (<= deadline (System/nanoTime)) (env/port-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms timeout-ms})
    :else state))

(defn- ^{:stratum 0} check-answer
  "A check's `result` as the port promises: `check-interrupted`, marked as a
   call whose end was unseen, while the thread's interrupt is set, which
   stays set; else as it is."
  [result]
  (if (.isInterrupted (Thread/currentThread))
    (env/port-anomaly :anomalies.agent-environment/check-interrupted {:call/may-still-run? true})
    result))

(defn- ^{:stratum 0} check-pods-outcome
  "Applied once the check pods are gone. Failed when none was deleted: the
   cancel refused first, `cleared` then nil, or the delete refused or never
   started. Uncertain otherwise, as when the wait timed out with one left."
  [cleared]
  (if (nil? cleared) :outcome/failed (cluster/created-outcome cleared)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} cancel-script
  "Signal every process in the process table at $1 but the keep-alive
   (PID 1), this shell and its own children, wait a second, then exit
   `still-running-exit` if any is left. Each status is read whole, then
   past its last `)`, so a process name holding spaces, parentheses or
   newlines cannot pose as another state or parent. A zombie is spared only
   when every thread in its group is a zombie too: a leader whose main
   thread exited shows `Z` while its other threads run, and one whose
   threads cannot be listed is not spared. A process or thread gone before
   it is read is spared; one still listed whose status cannot be read or
   parsed is not. Exact only while the
   keep-alive starts no children, which the shipped one does not."
  (str "r=$1; "
       "live() { for t in \"$r/$1\"/task/[0-9]*; do [ -e \"$t\" ] || return 0; "
       "u=$(cat \"$t/stat\" 2>/dev/null) || { [ -e \"$t\" ] && return 0; continue; }; set -- ${u##*) }; "
       "[ \"$1\" = Z ] || [ \"$1\" = X ] || return 0; done; return 1; }; "
       "spared() { [ \"$1\" = 1 ] || [ \"$1\" = $$ ] || { q=$1; s=$(cat \"$r/$q/stat\" 2>/dev/null) || { [ -e \"$r/$q\" ] && return 1; return 0; }; "
       "set -- ${s##*) }; [ \"$2\" = $$ ] || { [ \"$1\" = Z ] && ! live \"$q\"; }; }; }; "
       "for p in \"$r\"/[0-9]*; do spared \"${p##*/}\" || kill -TERM \"${p##*/}\" 2>/dev/null; done; "
       "sleep 1; for p in \"$r\"/[0-9]*; do spared \"${p##*/}\" || exit " still-running-exit "; done"))

(defn- ^{:stratum 1} cancel-outcome
  "Applied only when nothing but the keep-alive is left. Uncertain when
   something still runs after the signal, or when the call was sent but its
   answer lost (a timeout or interrupt) or its exit unreported, since the
   signal may have gone out. Failed when the call was refused before
   dispatch (nil) or never started, or the script exited another way."
  [result]
  (cond
    (or (nil? result) (cluster/unsent? result)) :outcome/failed
    (anomaly/anomaly? result) :outcome/uncertain
    (cluster/ok? result) :outcome/applied
    (= still-running-exit (:kubectl/exit result)) :outcome/uncertain
    :else :outcome/failed))

(defn- ^{:stratum 1} stopped
  "Run `argv`, which signals the workload container's processes, through
   `run`, then delete `placed`'s check pods and wait. Each call's result."
  [argv run placed]
  (let [workload (workload-exec run placed argv nil)
        check-pods (check-pod/cleared! run (:target/namespace placed))]
    {:stop/workload workload
     :stop/check-pods check-pods}))

(defn ^{:stratum 1} observe-termination! [provider environment]
  (if (termination/bound-environment? environment)
    (let [budget (get-in provider [:settings :kubernetes/command-timeout-ms])]
      (termination/observe! (runner-for provider budget :operation) environment))
    termination/unresolved))

(defn- ^{:stratum 1} guarded
  "`(f run placed)` only while a read through `run` on the target's cluster
   shows its namespace UID and, for `:checks/profile`, the current profile
   hash; `placed` is the target with that namespace UID. Otherwise the
   read's anomaly, `target-missing`, `cluster-mismatch` or `profile-changed`;
   a target whose namespace is not a string is missing, read by no call.
   Cancel passes `:checks/identity`, so work under old settings can be stopped."
  [{:keys [settings]} target run checks f]
  (let [uid (:target/uid target)
        bound (handle/parts uid)
        known (when (string? (:target/namespace target)) (cluster/namespace-identity run (:target/namespace target)))]
    (cond
      (nil? known) (missing target)
      (anomaly/anomaly? known) known
      (nil? uid) (missing target)
      (not= (:handle/cluster-uid bound) (:cluster/uid known)) (cluster-mismatch target known)
      (not= (:handle/namespace-uid bound) (:namespace/uid known)) (missing target)
      (and (= :checks/profile checks) (not (handle/current-profile? settings known))) (profile-changed target known)
      (and (= :checks/profile checks) (or (:target/placement-id target) (:namespace/placement-id known))
           (not (:observed/ready? (observed-state settings run target known false))))
      (env/port-anomaly :anomalies.agent-environment/environment-not-ready {})
      :else (f run (on-namespace target bound known)))))

(defn- ^{:stratum 1} preflight-failures [{:keys [settings clock] :as provider} request]
  (let [run (runner-for provider nil)
        {:runtime/keys [class] :as runtime} (get-in settings [:kubernetes/runtimes (:environment/isolation request)])]
    (cond
      (guard/unavailable? settings request) [:anomalies.agent-environment-kubernetes/invalid-settings]
      (room/unavailable? settings request (clock)) [:anomalies.agent-environment/namespace-key-unavailable]
      (not (approved-cluster? provider run)) [:anomalies.agent-environment-kubernetes/cluster-mismatch]
      (not (cluster/ok? (run ["get" "--raw" "/readyz"] nil))) [:anomalies.agent-environment-kubernetes/cluster-unreachable]
      (and class (not (cluster/runtime-class? run class))) [:anomalies.agent-environment-kubernetes/runtime-class-missing]
      (not (cluster/placement-available? run runtime)) [:anomalies.agent-environment-kubernetes/no-eligible-nodes]
      :else [])))

(defn- ^{:stratum 1} submit
  "Read the cluster's UID, then create the namespace with its profile hash,
   the provider's pod access there, and the pod; nothing when that UID is
   unreadable. The returned delay waits up to the ready timeout to
   add the readiness steps, so a service that never passes its probe fails
   the acquire. Returns the joined UID."
  [{:keys [settings clock] :as provider} target request]
  (let [run (runner-for provider (deadline-ms settings (:kubernetes/ready-timeout-seconds settings)) :operation)
        isolation (:environment/isolation request)
        profile (handle/profile-hash settings isolation)
        {:keys [cluster allowed?] :as guard} (::acquisition provider)
        identify (if guard cluster/guarded-identity cluster/namespace-identity)
        cluster-uid (:cluster/uid (identify run (:target/namespace target)))
        refused? (and guard (not (and (= cluster cluster-uid) (true? (allowed?)))))
        created (when (and cluster-uid (not refused?))
                  (cluster/create! run (manifests/namespace-manifest target request profile)))
        uid (if guard
              (when created (cluster/created-namespace created (:target/namespace target) (:target/generation target)))
              (some-> created cluster/parsed :metadata :uid))
        placed (when uid (assoc target :target/uid uid :target/cluster-uid cluster-uid
                                :target/placement-id (:environment/placement-id request)))
        environment-uid (when uid (handle/environment-uid cluster-uid uid))
        pending (when placed (workload/start! settings run isolation placed request clock (some? guard)))
        first-step (step/named :step/namespace (namespace-outcome created uid))]
    (if (or refused? (and guard (cluster/unsent? created)))
      (doto (delay protocol/not-submitted) force)
      (delay
        (let [pod (when pending @pending)
              steps (into [first-step] (:provision/steps pod))]
          (cond-> (assoc pod :provision/uid environment-uid :provision/steps steps)
            (and guard (some #(= :outcome/uncertain (:step/outcome %)) steps))
            (assoc :provision/reconcile? true)))))))

(defn- ^{:stratum 1} observe
  "The namespace's state, or `cluster-mismatch` when the target's UID names
   another cluster: an environment there is never reported absent."
  [{:keys [settings] :as provider} target run & [verify-namespace?]]
  (let [namespace (:target/namespace target)
        uid (:target/uid target)
        identify (if (::acquisition provider) cluster/guarded-identity cluster/namespace-identity)
        known (identify run namespace)]
    (cond
      (anomaly/anomaly? known) known
      (and (::acquisition provider)
           (not= (get-in provider [::acquisition :cluster]) (:cluster/uid known))) (cluster-mismatch target known)
      (and uid (not= (:handle/cluster-uid (handle/parts uid)) (:cluster/uid known))) (cluster-mismatch target known)
      :else (let [seen (observed-state settings run target known (::acquisition provider))]
              (if (and verify-namespace? (:observed/ready? seen))
                (anomaly/let-ok [current (identify run namespace)]
                  (assoc seen :observed/ready? (= known current)))
                seen)))))

(defn- ^{:stratum 1} deprovision
  "Delete the target's namespace only under its UID, on its cluster. A target
   whose UID names no cluster shows no ownership, so nothing is deleted by
   name and the step fails."
  [{:keys [settings] :as provider} target]
  (let [run (runner-for provider (deadline-ms settings (:kubernetes/delete-timeout-seconds settings)) :operation)
        bound (handle/parts (:target/uid target))
        outcome (if bound
                  (release/delete-namespace! run (:target/namespace target) bound (:kubernetes/delete-timeout-seconds settings))
                  :outcome/failed)]
    {:deprovision/steps [(step/named :step/namespace-deleted outcome)]}))

;------------------------------------------------------------------------------ Layer 2

(defrecord ^{:stratum 2} KubernetesProvider [settings runner clock]
  protocol/RecoveryBinding
  (recovery-binding [this]
    (if-let [{:keys [cluster transport-hash]} (::acquisition this)]
      (let [profiles (for [level (keys (:kubernetes/runtimes settings))] [level (handle/profile-hash settings level)])
            egress (:kubernetes/worker-egress settings)]
        (hash/content-hash (cond-> [:kubernetes/cluster-uid (parse-uuid cluster) transport-hash (into (sorted-map) profiles)]
                             egress (conj egress))))
      :recovery/unbound))

  protocol/WorkloadInput
  (exec-on-workload! [this target command until]
    (input/execute! {:clock clock :open! #(runner-for this % :operation)
                     :guard! #(guarded this target %1 :checks/profile %2)
                     :send! #(exec-result (workload-exec %1 %2 %3 %4))}
                    target command until))
  protocol/StagedProvision
  (start-provision! [this target request]
    (cond
      (guard/unavailable? settings request)
      (delay {:provision/uid nil :provision/steps [(step/named :step/worker-policy :outcome/failed)]})
      (room/unavailable? settings request (clock))
      (delay {:provision/uid nil :provision/steps [(step/named :step/room-key :outcome/failed)]})
      :else (submit this target request)))
  protocol/EnvironmentProvider
  (capabilities [_] (capabilities-of settings))
  (probe [this request] (preflight-failures this request))
  (provision! [this target request]
    @(protocol/start-provision! this target request))
  (observe [this target] (observe this target (runner-for this nil)))
  (exec! [this target command]
    (guarded this target (runner-for this (:exec/timeout-ms command)) :checks/profile
             #(exec-result (workload-exec %1 %2 (:exec/argv command) (:exec/stdin command)))))
  (write-file! [this target path text]
    (or (files/scope-refusal path) (guarded this target (runner-for this nil) :checks/profile #(files/written %2 path text %1))))
  (read-file [this target path]
    (or (files/scope-refusal path) (guarded this target (runner-for this nil) :checks/profile #(files/read-back %2 path %1))))
  (cancel! [this target]
    (let [argv ["sh" "-c" cancel-script "sh" proc-root]
          results (guarded this target (runner-for this nil) :checks/identity (partial stopped argv))]
      {:cancel/steps [(step/named :step/workload-stopped (cancel-outcome (:stop/workload results)))
                      (step/named :step/check-pods-stopped (check-pods-outcome (:stop/check-pods results)))]}))
  (deprovision! [this target] (deprovision this target))

  protocol/ModelObservationProvider
  (observe-model-target [this target timeout-ms]
    (let [deadline (kubectl/deadline-in timeout-ms)]
      (observe-answer (observe this target (runner-for this timeout-ms :operation) true) timeout-ms deadline)))

  protocol/NamespaceKeyProvider
  (revoke-key! [this target]
    (guarded this target (runner-for this nil) :checks/identity revoke!))

  ;; A read of the namespace ends within its budget, all its calls on one
  ;; deadline. A check is stopped in the pod at its timeout; its call, the
  ;; identity read included, may take `:kubernetes/check-grace-ms` longer,
  ;; and `:kubernetes/check-start-ms` more for a check run in a pod of its own.
  protocol/ReadinessProvider
  (observe-state [this target timeout-ms]
    (let [deadline (kubectl/deadline-in timeout-ms)]
      (observe-answer (guarded this target (runner-for this timeout-ms :operation) :checks/identity
                               (partial namespace-read settings target))
                      timeout-ms deadline)))
  (run-check! [this target check timeout-ms]
    (check-answer (guarded this target (runner-for this (checks/call-ms settings check timeout-ms) :operation)
                           :checks/profile #(checks/ran settings %1 %2 check timeout-ms)))))
