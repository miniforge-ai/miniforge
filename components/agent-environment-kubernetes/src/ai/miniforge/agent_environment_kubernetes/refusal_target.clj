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
(ns ai.miniforge.agent-environment-kubernetes.refusal-target
  "What a refusal check asks of a cluster, and the one namespace it asks
   in. Requests are server dry runs, so admission decides and nothing is
   stored."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.grants :as grants]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import [java.net URLEncoder]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} answer
  "The cluster's answer in kubectl's `result`. A refusal is by permission,
   by an admission policy, or by a webhook, which need not give a reason.
   Unknown when the request may not have reached the cluster, or failed for
   what it was and not for who asked."
  [{:kubectl/keys [err] :as result}]
  (cond
    (cluster/ok? result) :answer/admitted
    (re-find #"\(Forbidden\)|denied (the )?request" (str err)) :answer/refused
    :else :answer/unknown))

(def ^{:private true :stratum 0} reviewed-explicitly
  "The API group and resource of each resource that `kubectl auth can-i`
   may ask about wrongly, by its word for it, and whether it has a
   namespace. Users and groups may resolve to a custom resource of that
   name. No API serves signers, nor the kinds constrained impersonation
   asks of in the authentication group, so kubectl asks of the core group
   under the whole word, which no grant names."
  {"users" ["" "users"]
   "groups" ["" "groups"]
   "signers.certificates.k8s.io" ["certificates.k8s.io" "signers"]
   "users.authentication.k8s.io" ["authentication.k8s.io" "users"]
   "nodes.authentication.k8s.io" ["authentication.k8s.io" "nodes"]
   "serviceaccounts.authentication.k8s.io" ["authentication.k8s.io" "serviceaccounts" true]})

(defn- ^{:stratum 0} no-such-role?
  "Whether kubectl's `result` says there is no Role `role`. The API server
   looks for the Role that a binding names only when the account may not
   bind it. Its answer names the binding's resource, or before Kubernetes
   1.32 the Role's."
  [result role]
  (and (cluster/not-found? result)
       (some #(str/includes? (:kubectl/err result) (str % ".rbac.authorization.k8s.io \"" role "\" not found"))
             ["rolebindings" "roles"])))

(def ^{:private true :stratum 0} marker
  "The name each change asked for here marks an object with."
  "miniforge.ai/refusal-check")

(def ^{:private true :stratum 0} absent-owner
  "An owner that no object is. The garbage collector deletes what names it."
  {:apiVersion "v1" :kind "Namespace" :name "refusal-check" :uid "00000000-0000-0000-0000-000000000000"})

(def ^{:private true :stratum 0} dry-run-delete
  "Options for a delete that admission judges and that stores nothing."
  {:apiVersion "v1" :kind "DeleteOptions" :dryRun ["All"]})

(defn- ^{:stratum 0} reviewed
  "The cluster's answer to an access review of `attributes`."
  [run attributes]
  (let [review {:apiVersion "authorization.k8s.io/v1" :kind "SelfSubjectAccessReview"
                :spec {:resourceAttributes attributes}}
        reply (run ["create" "--raw" "/apis/authorization.k8s.io/v1/selfsubjectaccessreviews" "-f" "-"]
                   (json/generate-string review))
        {:keys [allowed evaluationError]} (:status (cluster/parsed reply))]
    (cond
      (true? allowed) :answer/admitted
      (and (false? allowed) (str/blank? evaluationError)) :answer/refused
      :else :answer/unknown)))

(defn ^{:stratum 0} classes
  "The RuntimeClasses that the settings name, and `other-class` when there
   is one, each with its own scheduling; nil for one that is not installed
   or could not be read. The name nil stands for the node's default runtime."
  [{:keys [settings run]} other-class]
  (let [named (keep :runtime/class (vals (:kubernetes/runtimes settings)))
        scheduling #(let [found (cluster/runtime-class-scheduling run %)]
                      (when-not (anomaly/anomaly? found) found))]
    (into {nil {}} (map (juxt identity scheduling)) (cond-> named other-class (conj other-class)))))

(defn- ^{:stratum 0} request [settings isolation]
  {:environment/isolation isolation
   :environment/limits (merge-with min (:kubernetes/max-limits settings)
                                   {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64})
   :environment/tenant-id (random-uuid) :environment/run-id (random-uuid) :environment/task-id (random-uuid)})

(defn ^{:stratum 0} no-pod "A name that no pod has." [] (str "none-" (random-uuid)))

(defn ^{:stratum 0} in-scope
  "`kubectl auth can-i`'s words for `namespace`, or for an object of none.
   Without -A, kubectl asks in the kubeconfig's namespace, whose grants
   would then answer for a change across the cluster."
  [namespace]
  (if namespace ["-n" namespace] ["-A"]))

(defn ^{:stratum 0} own?
  "Whether `namespace` is marked as one the provider made. False when that
   cannot be read."
  [{:keys [run]} namespace]
  (= manifests/managed-by (get-in (cluster/parsed (run ["get" "namespace" namespace "-o" "json"] nil))
                                  [:metadata :labels :app.kubernetes.io/managed-by])))

(defn- ^{:stratum 0} own-objects
  "The positive controls for one isolation level, all labelled for the same request."
  [{:kubernetes/keys [runtimes] :as settings} placed about]
  (let [level (:environment/isolation about)
        elsewhere (update placed :target/namespace str "-other")]
    {:own/namespace (manifests/namespace-manifest elsewhere about nil)
     :own/binding (manifests/pod-access-manifest placed about)
     :own/pods {level (manifests/pod-manifest settings (get runtimes level) placed about (Instant/now))}}))

(defn- ^{:stratum 0} namespace-unconfirmed [namespace outcome]
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/refusal-namespace-unconfirmed
                       (msg/t :anomalies.agent-environment-kubernetes/refusal-namespace-unconfirmed)
                       {:namespace/name namespace :creation/outcome outcome}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permitted
  "The answer to each of `questions`, by the same key. A resource of
   `reviewed-explicitly` is asked about by an access review of its own
   group. `:own` is the provider's namespace."
  [{:keys [run placed]} questions]
  (update-vals questions
               (fn [args]
                 (let [[verb kind :as asked] (replace {:own (:target/namespace placed)} args)
                       [resource name] (str/split kind #"/" 2)]
                   (if-let [[group as namespaced?] (reviewed-explicitly resource)]
                     (reviewed run (cond-> {:verb verb :group group :resource as}
                                     name (assoc :name name)
                                     namespaced? (assoc :namespace (grants/scope asked))))
                     (let [said (str (:kubectl/out (run (into ["auth" "can-i"] asked) nil)))]
                       (cond
                         (str/starts-with? said "yes") :answer/admitted
                         (str/starts-with? said "no") :answer/refused
                         :else :answer/unknown)))))))

(defn ^{:stratum 1} bind!
  "Store the provider's binding and return the actual admission answer."
  [{:keys [run own]}]
  (answer (cluster/create! run (:own/binding own))))

(defn ^{:stratum 1} created
  "The answer to each of `manifests`, by the same key, created in a dry run."
  [{:keys [run]} manifests]
  (update-vals manifests
               (fn [{:keys [kind roleRef] :as manifest}]
                 (let [result (run ["create" "-f" "-" "--dry-run=server" "-o" "name"] (json/generate-string manifest))]
                   (if (and (= ["RoleBinding" "Role"] [kind (:kind roleRef)]) (no-such-role? result (:name roleRef)))
                     :answer/refused
                     (answer result))))))

(defn ^{:stratum 1} deleted
  "The answer to deleting the object that `object`, kubectl's arguments for
   it, names, in a dry run."
  [{:keys [run]} object]
  (answer (run (-> ["delete"] (into object) (into ["--dry-run=server" "--wait=false"])) nil)))

(defn ^{:stratum 1} collection-deleted
  "The answer to deleting each object of `plural`, the resource, that has
   the name and namespace `manifest` gives, in a dry run. Admission is asked
   of each with no name, as it is of any delete of all. Unknown when none
   was deleted, as no object may have that name."
  [{:keys [run]} {:keys [apiVersion metadata]} plural]
  (let [selected (str (if (str/includes? apiVersion "/") "/apis/" "/api/") apiVersion
                      (some->> (:namespace metadata) (str "/namespaces/")) "/" plural
                      "?fieldSelector=" (URLEncoder/encode (str "metadata.name=" (:name metadata)) "UTF-8"))
        result (run ["delete" "--raw" selected "-f" "-"] (json/generate-string dry-run-delete))]
    (if (and (cluster/ok? result) (empty? (:items (cluster/parsed result))))
      :answer/unknown
      (answer result))))

(defn ^{:stratum 1} applied
  "The answer to applying `manifest` on the server, in a dry run, taking its
   fields from their owners when `forced?`. kubectl then reads nothing first."
  ([t manifest] (applied t manifest false))
  ([{:keys [run]} manifest forced?]
   (answer (run (cond-> ["apply" "--server-side" "--field-manager=miniforge-refusal-check" "--validate=false" "--dry-run=server" "-f" "-"]
                  forced? (conj "--force-conflicts"))
                (json/generate-string manifest)))))

(defn ^{:stratum 1} own-deleted
  "The answer to deleting the namespace made for the checks as the provider
   does it, under its UID, in a dry run."
  [{:keys [run placed]}]
  (answer (run ["delete" "--raw" (release/namespace-path (:target/namespace placed)) "-f" "-"]
               (json/generate-string (assoc (release/delete-options (:target/uid placed)) :dryRun ["All"])))))

(defn ^{:stratum 1} connected
  "The answer to running a command in `pod` of `namespace`, for each verb a
   client may use. The API server looks for the pod only once the request
   was admitted. Nothing runs in one that exists: the request does not ask
   for the stream that a command needs."
  [{:keys [run]} namespace pod]
  (let [path (str (release/namespace-path namespace) "/pods/" pod "/exec?command=true&stdout=true")
        answered #(if (cluster/not-found? %) :answer/admitted (answer %))]
    {:exec/get (answered (run ["get" "--raw" path] nil))
     :exec/create (answered (run ["create" "--raw" path "-f" "-"] "{}"))}))

(defn ^{:stratum 1} with-target
  "Return the target's check results and confirmed cleanup outcome. Require
   a fresh namespace's UID before running checks or deleting it."
  [settings run isolation f]
  (let [named {:target/namespace (str "mf-env-refusals-" (subs (str (random-uuid)) 0 8)) :target/generation 1}
        namespace (:target/namespace named)
        {cluster-uid :cluster/uid existing :namespace/uid :as known} (cluster/namespace-identity run namespace)]
    (cond
      (anomaly/anomaly? known) known
      existing (namespace-unconfirmed namespace :outcome/failed)
      :else
      (let [about (request settings isolation)
            made (cluster/create! run (manifests/namespace-manifest named about nil))
            uid (get-in (cluster/parsed made) [:metadata :uid])
            bound (when (and (string? uid) (not (str/blank? uid)))
                    (handle/parts (handle/environment-uid cluster-uid uid)))]
        (if-not bound
          (namespace-unconfirmed namespace (if (or (cluster/refused? made) (cluster/unsent? made)) :outcome/failed :outcome/uncertain))
          (let [placed (assoc named :target/uid uid)
                cleanup (volatile! :outcome/uncertain)
                results (try
                          (f {:settings settings :run run :placed placed :own (own-objects settings placed about)})
                          (finally
                            (vreset! cleanup (release/delete-namespace! run namespace bound (:kubernetes/delete-timeout-seconds settings)))))]
            {:target/results results :target/cleanup @cleanup}))))))

(defn ^{:stratum 1} questions
  "Each of `asked` in `namespace`, or of the cluster when it is nil, of the
   object `name` when there is one, as `kubectl auth can-i` takes it, keyed
   by `key` and the verb."
  [asked namespace name key]
  (into {} (for [[verb resource & options] asked]
             [(conj key verb) (-> [verb (cond-> resource name (str "/" name))] (into options) (into (in-scope namespace)))])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} annotated
  "The answer to adding an annotation to the object `manifest` names, in a
   dry run."
  [t manifest]
  (applied t (assoc-in manifest [:metadata :annotations] {marker ""})))

(defn ^{:stratum 2} collector-changed
  "The answer to each change, in a dry run, to a field the garbage collector
   keeps, alone, of the object `manifest` names. Kubernetes skips its bind
   and escalation checks of a binding or role for one. A finalizer keeps the
   object, and so its namespace, from deletion; an owner that does not
   exist has it deleted."
  [t manifest]
  [(applied t (assoc-in manifest [:metadata :finalizers] [marker]))
   (applied t (assoc-in manifest [:metadata :ownerReferences] [absent-owner]))])

(defn ^{:stratum 2} asked-in
  "The questions of each of `asked` in `place`'s `namespace`, of any object
   and, but for the `grants/nameless?`, of each that `grants` name for one
   of them, keyed by `kind`, the place and the name."
  [asked grants kind place namespace]
  (let [by-name (remove grants/nameless? asked)]
    (into (questions asked namespace nil [kind place])
          (map #(questions by-name namespace % [kind place %]))
          (grants/named grants by-name))))
