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
   environment, on the RuntimeClass its isolation level maps to. Every call
   on an existing environment first checks the cluster and namespace UIDs
   its UID names, and exec and file calls the profile hash; a namespace
   that cannot be read is an anomaly, never taken as absent."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.files :as files]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]))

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

(defn- ^{:stratum 0} step [name outcome] {:step/name name :step/outcome outcome})

(defn- ^{:stratum 0} missing [target]
  (anomaly/sub-anomaly :not-found :anomalies.agent-environment-kubernetes/target-missing
                       (msg/t :anomalies.agent-environment-kubernetes/target-missing) {:target target}))

(defn- ^{:stratum 0} cluster-mismatch
  "The read reached a cluster other than the one the target's UID names, or
   the UID names none."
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
  "`target` as its namespace sees it: its UID the namespace's own, as the
   manifests and file calls take it."
  [target bound]
  (assoc target :target/uid (:handle/namespace-uid bound)))

(defn- ^{:stratum 0} workload-exec
  "Run `argv` with `stdin` in the workload pod of `placed`, a target as its
   namespace sees it."
  [run placed argv stdin]
  (cluster/exec run (:target/namespace placed) (manifests/pod-name (:target/uid placed)) argv stdin))

(defn- ^{:stratum 0} exec-result [result]
  (if (anomaly/anomaly? result)
    (cluster/marked-if-unseen result)
    {:exec/exit (:kubectl/exit result) :exec/stdout (:kubectl/out result) :exec/stderr (:kubectl/err result)}))

(defn- ^{:stratum 0} runner-for
  "The kubectl port for one call; a call with its own deadline carries it."
  [{:keys [settings runner]} timeout-ms]
  (partial runner (cond-> settings timeout-ms (assoc :kubernetes/command-timeout-ms timeout-ms))))

(defn- ^{:stratum 0} deletion-deadline-ms
  "Room for the delete's own wait plus one ordinary call on either side."
  [settings]
  (+ (* 1000 (:kubernetes/delete-timeout-seconds settings)) (:kubernetes/command-timeout-ms settings)))

(defn- ^{:stratum 0} namespace-outcome
  "Applied with the created UID, failed when no create was sent or the API
   refused it. A create whose answer was lost is uncertain even when the
   name then reads absent, since the request may still commit; the
   lifecycle recovers it by generation and cleans it up."
  [created uid]
  (cond
    uid :outcome/applied
    (or (nil? created) (cluster/refused? created)) :outcome/failed
    :else :outcome/uncertain))

(defn- ^{:stratum 0} created-outcome
  "Applied when the API answered with the object, failed when it refused,
   uncertain when the answer was lost."
  [result]
  (cond
    (cluster/ok? result) :outcome/applied
    (cluster/refused? result) :outcome/failed
    :else :outcome/uncertain))

(defn- ^{:stratum 0} capabilities-of
  "What the settings offer: each isolation level they map, and the ceilings."
  [settings]
  (let [offered (set (keys (:kubernetes/runtimes settings)))]
    {:capabilities/provider :provider/kubernetes
     :capabilities/isolation offered
     :capabilities/max-limits (:kubernetes/max-limits settings)}))

(defn- ^{:stratum 0} observed-state
  "What `observe` reports for a namespace read as `known`: its UID joined to
   the cluster's. Ready only when the namespace's own isolation label, set
   at provision, is mapped in the settings, the namespace records the
   profile hash that level has now, and its UID-bound pod is Ready, carries
   that same label and runs on that mapping's RuntimeClass: a replacement
   pod labelled or placed for weaker isolation, or a namespace made under
   other settings, is never ready."
  [settings run namespace known]
  (let [uid (:namespace/uid known)
        label (:namespace/isolation known)
        runtime (when label (get-in settings [:kubernetes/runtimes (keyword "isolation" label)]))
        pod (when uid (cluster/pod-state run namespace (manifests/pod-name uid)))
        environment-uid (when uid (handle/environment-uid (:cluster/uid known) uid))
        ready? (boolean (and runtime
                             (handle/current-profile? settings known)
                             (:pod/ready? pod)
                             (= label (:pod/isolation pod))
                             (= (:runtime/class runtime) (:pod/runtime-class pod))))]
    {:observed/uid environment-uid :observed/generation (:namespace/generation known) :observed/ready? ready?}))

(defn- ^{:stratum 0} dispatched
  "A call's result once it was sent into the pod, told apart from a refusal
   before dispatch."
  [result]
  {:dispatched result})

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
   dispatch or the script itself exited with another status."
  [stopped]
  (let [result (:dispatched stopped)]
    (cond
      (nil? result) :outcome/failed
      (anomaly/anomaly? result) :outcome/uncertain
      (cluster/ok? result) :outcome/applied
      (= still-running-exit (:kubectl/exit result)) :outcome/uncertain
      :else :outcome/failed)))

(defn- ^{:stratum 1} guarded
  "`(f run placed)`, `placed` the target as its namespace sees it, only
   while a read on the target's own cluster shows its namespace still
   carrying its namespace UID and, when `checks` is `:checks/profile`, the
   hash of the profile its isolation level has now. Otherwise the
   read's anomaly when it failed; `target-missing` when the target names no
   UID or the namespace is gone or recreated; `cluster-mismatch` when the
   read reached another cluster or the UID names none; `profile-changed`
   when the settings no longer build what the namespace runs. Cancel passes
   `:checks/identity`: stopping work is how an environment made under older
   settings is retired."
  [{:keys [settings] :as provider} target timeout-ms checks f]
  (let [run (runner-for provider timeout-ms)
        uid (:target/uid target)
        bound (handle/parts uid)
        known (cluster/namespace-identity run (:target/namespace target))]
    (cond
      (anomaly/anomaly? known) known
      (nil? uid) (missing target)
      (not= (:handle/cluster-uid bound) (:cluster/uid known)) (cluster-mismatch target known)
      (not= (:handle/namespace-uid bound) (:namespace/uid known)) (missing target)
      (and (= :checks/profile checks) (not (handle/current-profile? settings known))) (profile-changed target known)
      :else (f run (on-namespace target bound)))))

(defn- ^{:stratum 1} preflight-failures [{:keys [settings] :as provider} request]
  (let [run (runner-for provider nil)
        {:runtime/keys [class node-selector]} (get-in settings [:kubernetes/runtimes (:environment/isolation request)])]
    (cond
      (not (cluster/ok? (run ["get" "--raw" "/readyz"] nil))) [:anomalies.agent-environment-kubernetes/cluster-unreachable]
      (and class (not (cluster/runtime-class? run class))) [:anomalies.agent-environment-kubernetes/runtime-class-missing]
      (not (cluster/eligible-nodes? run node-selector)) [:anomalies.agent-environment-kubernetes/no-eligible-nodes]
      :else [])))

(defn- ^{:stratum 1} provision
  "Read the cluster's UID, then create the namespace, annotated with the
   requested isolation level's profile hash, and its pod. The UID returned
   joins the cluster's UID to the namespace's. When the cluster's UID
   cannot be read nothing is created and the namespace step fails."
  [{:keys [settings] :as provider} target request]
  (let [run (runner-for provider nil)
        isolation (:environment/isolation request)
        runtime (get-in settings [:kubernetes/runtimes isolation])
        profile (handle/profile-hash settings isolation)
        cluster-uid (:cluster/uid (cluster/namespace-identity run (:target/namespace target)))
        created (when cluster-uid (cluster/create! run (manifests/namespace-manifest target request profile)))
        uid (some-> created cluster/parsed :metadata :uid)
        namespace-step (step :step/namespace (namespace-outcome created uid))
        pod (when uid (cluster/create! run (manifests/pod-manifest settings runtime (assoc target :target/uid uid) request)))
        pod-step (when pod (step :step/workload (created-outcome pod)))
        environment-uid (when uid (handle/environment-uid cluster-uid uid))
        steps (filterv some? [namespace-step pod-step])]
    {:provision/uid environment-uid
     :provision/steps steps}))

(defn- ^{:stratum 1} observe
  "The namespace's state, or `cluster-mismatch` when the target has a UID
   and the read reached a cluster other than the one it names: an
   environment on another cluster is never reported absent."
  [{:keys [settings] :as provider} target]
  (let [run (runner-for provider nil)
        namespace (:target/namespace target)
        uid (:target/uid target)
        known (cluster/namespace-identity run namespace)]
    (cond
      (anomaly/anomaly? known) known
      (and uid (not= (:handle/cluster-uid (handle/parts uid)) (:cluster/uid known))) (cluster-mismatch target known)
      :else (observed-state settings run namespace known))))

(defn- ^{:stratum 1} deprovision
  "Delete the target's namespace only under its namespace UID, confirmed
   gone only by a read on its own cluster, under any profile. A target
   whose UID names no cluster and namespace shows no ownership, so nothing
   is deleted by name and the step fails."
  [{:keys [settings] :as provider} target]
  (let [run (runner-for provider (deletion-deadline-ms settings))
        bound (handle/parts (:target/uid target))
        outcome (if bound
                  (release/delete-namespace! run (:target/namespace target) bound (:kubernetes/delete-timeout-seconds settings))
                  :outcome/failed)]
    {:deprovision/steps [(step :step/namespace-deleted outcome)]}))

;------------------------------------------------------------------------------ Layer 2

(defrecord ^{:stratum 2} KubernetesProvider [settings runner]
  protocol/EnvironmentProvider
  (capabilities [_] (capabilities-of settings))
  (probe [this request] (preflight-failures this request))
  (provision! [this target request] (provision this target request))
  (observe [this target] (observe this target))
  (exec! [this target command]
    (guarded this target (:exec/timeout-ms command) :checks/profile
             #(exec-result (workload-exec %1 %2 (:exec/argv command) (:exec/stdin command)))))
  (write-file! [this target path text]
    (or (files/scope-refusal path) (guarded this target nil :checks/profile (partial files/written path text))))
  (read-file [this target path]
    (or (files/scope-refusal path) (guarded this target nil :checks/profile (partial files/read-back path))))
  (cancel! [this target]
    (let [stopped (guarded this target nil :checks/identity
                           #(dispatched (workload-exec %1 %2 ["sh" "-c" cancel-script "sh" proc-root] nil)))]
      {:cancel/steps [(step :step/workload-stopped (cancel-outcome stopped))]}))
  (deprovision! [this target] (deprovision this target)))
