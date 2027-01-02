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
(ns ai.miniforge.agent-environment-kubernetes.cluster
  "Cluster reads and writes as data, through a `run` port shaped like
   `boundary.kubectl/run`. A failed kubectl call is a value the provider
   turns into a failed step, a preflight reason or an anomaly; nothing here
   throws. A read the API server did not answer is never taken as absence."
  (:require
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-kubernetes.objects :as objects]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.walk :as walk]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ok? [result]
  (and (not (anomaly/anomaly? result)) (= 0 (:kubectl/exit result))))

(def ^{:stratum 0} refusal-reasons
  "kubectl error reasons by which the API server refused a request outright,
   so nothing was created or deleted. An admission policy's refusal is
   Invalid by default, which kubectl prints as `The <kind> \"<name>\" is
   invalid: ...`."
  ["(AlreadyExists)" "(Forbidden)" "(Invalid)" "(BadRequest)" " is invalid: "])

(defn ^{:stratum 0} selector-arg [selector]
  (str/join "," (map (fn [[k v]] (str k "=" v)) (sort selector))))

(defn ^{:stratum 0} ready? [pod]
  (and (not (objects/deleting? pod)) (objects/condition? pod "Ready")))

(defn ^{:stratum 0} containers-ready
  "Each container's readiness by name from a pod's status; a container
   with no status yet is absent."
  [pod]
  (into {} (map (juxt :name (comp true? :ready))) (get-in pod [:status :containerStatuses])))

(defn ^{:stratum 0} await-ready!
  "Wait up to `timeout-seconds` for `pod`'s Ready condition. Its exit is not
   trusted: readiness comes from reading the pod afterwards."
  [run namespace pod timeout-seconds]
  (run ["wait" "--for=condition=Ready" (str "pod/" pod) "-n" namespace (str "--timeout=" timeout-seconds "s")] nil))

(def ^{:stratum 0} remote-exit-line
  "What kubectl exec appends to stderr when the remote command exited
   nonzero: the only report that the exit is the command's own. It follows
   the command's stderr directly, with no newline needed before it
   (observed with kubectl v1.35.0)."
  #"command terminated with exit code ([0-9]+)\n?\z")

(defn- ^{:stratum 0} status-unknown
  "A dispatched exec that kubectl ended nonzero without reporting the
   command's exit: the stream dropped, or the call failed before the
   command started, and kubectl's output cannot tell which."
  [result]
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/exec-status-unknown
                       (msg/t :anomalies.agent-environment-kubernetes/exec-status-unknown)
                       {:kubectl/exit (:kubectl/exit result) :kubectl/err (:kubectl/err result)}))

(def ^{:stratum 0} unsent-reasons
  "Boundary failures before kubectl started, so nothing reached the API
   server: the operation's deadline had passed, or kubectl could not start."
  #{:anomalies.agent-environment-kubernetes/operation-deadline-passed
    :anomalies.agent-environment-kubernetes/kubectl-unavailable})

(def ^{:stratum 0} unseen-endings
  "Boundary failures after kubectl started whose end it did not see: the
   deadline passed, the caller was interrupted, or the output limit stopped
   it. The command it sent into the pod may still run."
  #{:anomalies.agent-environment-kubernetes/kubectl-timeout
    :anomalies.agent-environment-kubernetes/kubectl-interrupted
    :anomalies.agent-environment-kubernetes/output-limit-exceeded
    :anomalies.agent-environment-kubernetes/exec-status-unknown})

(def ^{:stratum 0} endpoint-query
  "Read only the endpoint and its optional TLS hostname from the kubeconfig."
  ["config" "view" "--minify" "-o" "jsonpath={.clusters[0].cluster.server}{\"\\n\"}{.clusters[0].cluster.tls-server-name}"])

(defn ^{:stratum 0} create!
  "Create one manifest; kubectl's result, whose output is the created object."
  [run manifest]
  (run ["create" "-f" "-" "-o" "json"] (json/generate-string manifest)))

(defn- ^{:stratum 0} answered-with?
  "True when the API server answered with an error naming `reason`."
  [reason result]
  (and (not (anomaly/anomaly? result))
       (not (zero? (:kubectl/exit result)))
       (str/includes? (str (:kubectl/err result)) reason)))

(defn ^{:stratum 0} unreadable
  "A read that failed for any reason but not-found: the runner's anomaly
   as it is, or the kubectl error as a `cluster-read-failed` anomaly."
  [result]
  (if (anomaly/anomaly? result)
    result
    (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/cluster-read-failed
                         (msg/t :anomalies.agent-environment-kubernetes/cluster-read-failed)
                         {:kubectl/exit (:kubectl/exit result) :kubectl/err (:kubectl/err result)})))

(defn- ^{:stratum 0} identity-of
  "What a namespace's `metadata` records; all nil for no metadata."
  [metadata]
  (cond-> {:namespace/uid (:uid metadata)
           :namespace/generation (some-> (get-in metadata [:labels :miniforge.ai/lease-generation]) parse-long)
           :namespace/isolation (get-in metadata [:labels :miniforge.ai/isolation])
           :namespace/profile (get-in metadata [:annotations (keyword handle/profile-annotation)])}
    (get-in metadata [:annotations :miniforge.ai/placement-id])
    (assoc :namespace/placement-id (get-in metadata [:annotations :miniforge.ai/placement-id]))
    (:deletionTimestamp metadata) (assoc :namespace/terminating? true)))

(defn- ^{:stratum 0} metadata-by-name
  "Each listed object's metadata by name; a one-name read prints no List."
  [listed]
  (into {} (map (juxt (comp :name :metadata) :metadata)) (get listed :items [listed])))

(defn- ^{:stratum 0} named? [v]
  (and (string? v) (not (str/blank? v))))

(defn- ^{:stratum 0} namespace-object? [{:keys [kind apiVersion metadata]}]
  (let [uid (:uid metadata)]
    (and (= "Namespace" kind) (= "v1" apiVersion)
         (every? #(or (nil? %) (and (map? %) (every? string? (vals %)))) [(:labels metadata) (:annotations metadata)])
         (string? uid) (seq uid) (= uid (str (parse-uuid uid))))))

(defn- ^{:stratum 0} namespace-read [run namespace]
  (run ["get" "namespace" handle/cluster-namespace namespace "-o" "json" "--ignore-not-found=true"] nil))

(defn- ^{:stratum 0} entries? [rows k valid?]
  (and (vector? rows) (= (count rows) (count (set (map k rows))))
       (every? #(and (map? %) (valid? %)) rows)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} complete-names? [listed namespace]
  (let [items (get listed :items [listed])
        meta (:metadata listed)]
    (and (or (not (contains? listed :items)) (and (= "List" (:kind listed)) (= "v1" (:apiVersion listed))))
         (vector? items) (<= 1 (count items) 2) (every? namespace-object? items)
         (not (:continue meta)) (not (:remainingItemCount meta))
         (every? (fn [{:keys [metadata]}]
                   (or (= handle/cluster-namespace (:name metadata)) (= namespace (:name metadata)))) items)
         (= (count items) (count (metadata-by-name listed))))))

(defn- ^{:stratum 1} remote-exit
  "`result` with kubectl's closing line removed when that line reports the
   command's own nonzero exit, else nil."
  [result]
  (let [err (str (:kubectl/err result))
        [line code] (re-find remote-exit-line err)]
    (when (= (str (:kubectl/exit result)) code)
      (assoc result :kubectl/err (subs err 0 (- (count err) (count line)))))))

(defn ^{:stratum 1} marked-if-unseen
  "A dispatched call's runner `result`, with `:call/may-still-run? true` in
   its anomaly data when kubectl started but did not see the call end, so
   the controller keeps the call in flight. Pass only a call sent into the
   pod: a read made before dispatch can end the same way with nothing run."
  [result]
  (if (contains? unseen-endings (anomaly/subtype result))
    (assoc-in result [:anomaly/data :call/may-still-run?] true)
    result))

(defn ^{:stratum 1} unsent? [result] (contains? unsent-reasons (anomaly/subtype result)))

(defn ^{:stratum 1} refused?
  "The API server answered and refused. A timeout, a lost answer or an
   unconfirmed wait is not a refusal."
  [result]
  (boolean (some #(answered-with? % result) refusal-reasons)))

(defn ^{:stratum 1} not-found?
  "The API server answered that there is no such object."
  [result]
  (answered-with? "(NotFound)" result))

(defn ^{:stratum 1} endpoint
  "The API server URL and optional TLS hostname named by the context, or a
   `server-unresolved` anomaly when the kubeconfig cannot resolve the URL."
  [run]
  (let [result (run endpoint-query nil)
        [url tls-name] (when (ok? result) (map str/trim (str/split-lines (:kubectl/out result))))]
    (if (str/blank? url)
      (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/server-unresolved
                           (msg/t :anomalies.agent-environment-kubernetes/server-unresolved) {})
      (cond-> {:kubernetes/server url}
        (not (str/blank? tls-name)) (assoc :kubernetes/tls-server-name tls-name)))))

(defn ^{:stratum 1} parsed
  "The JSON object a successful `-o json` call printed, keys as keywords;
   nil for a failed call; `output-unparseable` when a successful call
   printed anything else, nothing included, so its answer confirms nothing."
  [result]
  (when (ok? result)
    (let [value (try+
                  (json/parse-string (:kubectl/out result) true)
                  (catch Exception _ nil))]
      (if (map? value)
        value
        (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/output-unparseable
                             (msg/t :anomalies.agent-environment-kubernetes/output-unparseable) {})))))

(defn ^{:stratum 1} runtime-class? [run class-name]
  (ok? (run ["get" "runtimeclass" class-name "-o" "name"] nil)))

(defn ^{:stratum 1} runtime-class-scheduling
  "`class-name`'s own scheduling as `{:nodeSelector {key value}
   :tolerations [toleration]}`, both empty when it sets none; nil when no
   such class is installed; the read's anomaly when it failed. Selector
   keys stay strings, since a label key's `/` would become a keyword
   namespace."
  [run class-name]
  (let [result (run ["get" "runtimeclass" class-name "-o" "json" "--ignore-not-found=true"] nil)
        found (when (ok? result) (not-empty (str/trim (str (:kubectl/out result)))))
        scheduling (when found (get (json/parse-string found) "scheduling"))]
    (cond
      (not (ok? result)) (unreadable result)
      found {:nodeSelector (get scheduling "nodeSelector" {})
             :tolerations (mapv walk/keywordize-keys (get scheduling "tolerations"))})))

(defn ^{:stratum 1} placement-available?
  "Require a successful node read. A runtime configured for scale-from-zero
   can submit a pod for its selected pool even when the list is empty."
  [run {:runtime/keys [node-selector allow-scale-from-zero?]}]
  (let [args (cond-> ["get" "nodes" "-o" "name"] (seq node-selector) (into ["-l" (selector-arg node-selector)]))
        result (run args nil)]
    (and (ok? result) (or allow-scale-from-zero? (not (str/blank? (:kubectl/out result)))))))

(defn- ^{:stratum 1} pod-details [pod]
  {:pod/uid (get-in pod [:metadata :uid])
   :pod/metadata (:metadata pod)
   :pod/host-network? (get-in pod [:spec :hostNetwork])
   :pod/ready? (ready? pod)
   :pod/containers (containers-ready pod)
   :pod/runtime-class (get-in pod [:spec :runtimeClassName])
   :pod/isolation (get-in pod [:metadata :labels :miniforge.ai/isolation])})

(defn- ^{:stratum 1} expected-pod? [{:keys [kind apiVersion metadata spec status]} namespace name]
  (let [containers (:containers spec)
        states (get status :containerStatuses [])
        conditions (get status :conditions [])
        names (set (map :name (when (vector? containers) containers)))]
    (and (= "v1" apiVersion) (= "Pod" kind)
         (= namespace (:namespace metadata)) (= name (:name metadata))
         (named? (:uid metadata)) (not (str/includes? (:uid metadata) "/"))
         (map? status) (contains? names manifests/container-name)
         (entries? containers :name #(named? (:name %)))
         (entries? conditions :type #(and (named? (:type %)) (#{"True" "False" "Unknown"} (:status %))))
         (or (and (#{"Pending" "Succeeded" "Failed"} (:phase status))
                  (not (objects/condition? {:status status} "Ready")))
             (and (contains? #{nil "Running"} (:phase status))
                  (some #(and (= "Ready" (:type %)) (#{"True" "False"} (:status %))) conditions)))
         (entries? states :name #(and (names (:name %)) (boolean? (:ready %))))
         (or (not (objects/condition? {:status status} "Ready")) (= (count names) (count states))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} created-namespace [created namespace generation]
  (let [{:keys [metadata] :as object} (parsed created)]
    (when (and (namespace-object? object) (= namespace (:name metadata))
               (nil? (:deletionTimestamp metadata))
               (= (str generation) (get-in metadata [:labels :miniforge.ai/lease-generation])))
      (:uid metadata))))

(defn ^{:stratum 2} created-outcome
  "Applied when the API answered with the object, failed when it refused
   or the call never started, uncertain when the answer was lost."
  [result]
  (cond
    (ok? result) :outcome/applied
    (or (refused? result) (unsent? result)) :outcome/failed
    :else :outcome/uncertain))

(defn ^{:stratum 2} exec
  "Run `argv` in `pod`'s workload container with `stdin`: the command's own
   exit and output, kubectl's closing line removed; the runner's anomaly;
   or `exec-status-unknown` when kubectl exited nonzero without reporting
   the command's exit."
  [run namespace pod argv stdin]
  (let [result (run (into ["exec" "-i" "-n" namespace pod "-c" manifests/container-name "--"] argv) stdin)]
    (cond
      (anomaly/anomaly? result) result
      (zero? (:kubectl/exit result)) result
      :else (or (remote-exit result) (status-unknown result)))))

(defn ^{:stratum 2} namespace-identity
  "The cluster's UID (its kube-system namespace's) with `namespace`'s UID,
   lease generation, isolation and profile hash, read in one call. The
   namespace fields are nil only when a read listed kube-system without it;
   any other read is an anomaly, never absence, whatever its error text says."
  [run namespace]
  (let [result (namespace-read run namespace)
        listed (metadata-by-name (parsed result))
        cluster-uid (get-in listed [handle/cluster-namespace :uid])]
    (if cluster-uid
      (assoc (identity-of (get listed namespace)) :cluster/uid cluster-uid)
      (unreadable result))))

(defn ^{:stratum 2} guarded-identity [run namespace]
  (let [result (namespace-read run namespace)
        value (parsed result)
        listed (when (complete-names? value namespace) (metadata-by-name value))
        uid (get-in listed [handle/cluster-namespace :uid])]
    (if uid
      (assoc (identity-of (get listed namespace)) :cluster/uid uid)
      (unreadable result))))

(defn ^{:stratum 2} pod-state
  "Read readiness, placement and metadata together so the worker policy
   check uses the same pod. An unreadable pod is never ready."
  [run namespace pod]
  (pod-details (parsed (run ["get" "pod" pod "-n" namespace "-o" "json"] nil))))

(defn ^{:stratum 2} observe-pod
  "Guarded recovery needs a positive read or confirmed absence. Only
   a successful named get with ignore-not-found can confirm absence."
  [run namespace name]
  (let [result (run ["get" "pod" name "-n" namespace "-o" "json" "--ignore-not-found=true"] nil)
        pod (when-not (= "" (:kubectl/out result)) (parsed result))]
    (cond
      (not (ok? result)) (unreadable result)
      (= "" (:kubectl/out result)) (pod-details nil)
      (anomaly/anomaly? pod) pod
      (expected-pod? pod namespace name) (pod-details pod)
      :else (unreadable result))))
