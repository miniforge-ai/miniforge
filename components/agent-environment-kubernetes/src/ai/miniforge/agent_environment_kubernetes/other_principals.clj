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
(ns ai.miniforge.agent-environment-kubernetes.other-principals
  "What a target must refuse every principal its owner does not trust
   (hosting-target contract, need 1): work in the provider's namespaces,
   its account, and changes to what confines it."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.refusal-target :as target]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} versions
  "The API version of each kind the provider's access is made of."
  {"Namespace" "v1"
   "ServiceAccount" "v1"
   "ConfigMap" "v1"
   "RoleBinding" "rbac.authorization.k8s.io/v1"
   "ClusterRole" "rbac.authorization.k8s.io/v1"
   "ClusterRoleBinding" "rbac.authorization.k8s.io/v1"
   "ValidatingAdmissionPolicy" "admissionregistration.k8s.io/v1"
   "ValidatingAdmissionPolicyBinding" "admissionregistration.k8s.io/v1"})

(def ^{:private true :stratum 0} new-name "The name of each object asked for here." "refusal-check")

(defn- ^{:stratum 0} as-tried
  "The answer to `verb`, which admission takes for what `tried` was: when
   both are permitted, admission gave the `answer` to it."
  [permitted verb tried answer]
  (if (= :answer/admitted (permitted verb) (permitted tried)) answer (permitted verb)))

(defn- ^{:stratum 0} user-of [{:keys [run]}]
  (let [{:kubectl/keys [exit out]} (run ["auth" "whoami" "-o" "jsonpath={.status.userInfo.username}"] nil)]
    (when (= 0 exit) out)))

(def ^{:private true :stratum 0} as-the-account
  "Ways to act as the provider account, as `kubectl auth can-i` takes them.
   The first would give a token, so it is not tried."
  (let [account (str "serviceaccounts/" (:name manifests/provider-account))]
    {["token"] ["create" account "--subresource=token" "-n" refusals/account-namespace]
     ["impersonate" "account"] ["impersonate" account "-n" refusals/account-namespace]
     ["impersonate" "user"] ["impersonate" (str "users/system:serviceaccount:" refusals/account-namespace ":" (:name manifests/provider-account))]}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} workloads
  "`pod`, and what else would make pods like it in its namespace, by kind."
  [{:keys [metadata spec] :as pod}]
  (let [labels (:labels metadata)
        template {:metadata {:labels labels} :spec spec}
        kept-running {:selector {:matchLabels labels} :template (assoc-in template [:spec :restartPolicy] "Always")}
        made (fn [version kind spec]
               [kind {:apiVersion version :kind kind :metadata {:name new-name :namespace (:namespace metadata)} :spec spec}])]
    (into {"Pod" pod}
          [(made "apps/v1" "Deployment" kept-running)
           (made "apps/v1" "ReplicaSet" kept-running)
           (made "apps/v1" "DaemonSet" kept-running)
           (made "apps/v1" "StatefulSet" (assoc kept-running :serviceName new-name))
           (made "v1" "ReplicationController" (assoc kept-running :selector labels))
           (made "batch/v1" "Job" {:template template})
           (made "batch/v1" "CronJob" {:schedule "@yearly" :jobTemplate {:spec {:template template}}})])))

(defn- ^{:stratum 1} changed
  "The answer to each way to change or delete the object of `kind` and
   `name`, in `namespace` unless it is nil. A dry run asks for two ways;
   the other two are asked about, as kubectl sends neither."
  [t [kind name namespace]]
  (let [object (cond-> [(str (refusals/resources kind) "/" name)] namespace (conj "-n" namespace))
        permitted (target/permitted t (into {} (map #(vector % (into [%] object)))
                                            ["patch" "update" "delete" "deletecollection"]))
        metadata (cond-> {:name name} namespace (assoc :namespace namespace))
        patched (target/annotated t {:apiVersion (versions kind) :kind kind :metadata metadata})
        deleted (target/deleted t object)]
    {[kind name "patch"] patched
     [kind name "update"] (as-tried permitted "update" "patch" patched)
     [kind name "delete"] deleted
     [kind name "deletecollection"] (as-tried permitted "deletecollection" "delete" deleted)}))

(defn ^{:stratum 1} identified
  "Admitted when `other` is someone, and not the provider that `t` is. A
   caller without credentials is refused everything, which shows nothing."
  [t other]
  (let [user (user-of other)]
    {["identity"] (if (contains? #{nil "" "system:anonymous" (user-of t)} user) :answer/unknown :answer/admitted)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} answers
  "The answer to each thing that only the provider or the owner's
   administrators may do, asked by the principal that `run` calls as.
   Workloads are tried in the environment's namespace, and as the provider
   account in the namespace that holds it."
  [{:keys [own placed] :as t}]
  (let [environment (:target/namespace placed)
        binding (:own/binding own)
        pod (val (first (:own/pods own)))
        as-account (-> (assoc-in pod [:metadata :namespace] refusals/account-namespace)
                       (assoc-in [:spec :serviceAccountName] (:name manifests/provider-account)))
        created (fn [place objects] (update-keys (target/created t objects) #(vector "create" place %)))]
    (into {}
          cat
          [(created "environment" (assoc (workloads pod) "RoleBinding" (assoc-in binding [:metadata :name] new-name)))
           (created "account" (workloads as-account))
           (update-keys (target/connected t environment (target/no-pod)) #(vector "command" (name %)))
           (target/permitted t as-the-account)
           (mapcat #(changed t %)
                   (into [["Namespace" environment] ["RoleBinding" (get-in binding [:metadata :name]) environment]]
                         refusals/installed))])))
