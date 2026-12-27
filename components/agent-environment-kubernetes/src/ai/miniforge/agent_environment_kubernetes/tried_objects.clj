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
(ns ai.miniforge.agent-environment-kubernetes.tried-objects
  "The objects a principal the owner does not trust tries to make in the
   provider's namespaces, each of which a target must refuse it. Pure."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} new-name "The name of each object asked for here." "refusal-check")

(def ^{:private true :stratum 0} default-account
  "The account every namespace has, which a pod runs as when it names none."
  "default")

(defn- ^{:stratum 0} run-as
  "`pod` in the provider account's namespace, run as `account`."
  [pod account]
  (-> (assoc-in pod [:metadata :namespace] refusals/account-namespace)
      (assoc-in [:spec :serviceAccountName] account)))

(defn- ^{:stratum 0} as-default
  "`workloads` that run as the default account, by names that say so."
  [workloads]
  (update-keys workloads #(str % " as default")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-ordinary
  "`unlabelled` workloads, by name, and an ordinary pod: one without the
   provider's labels, its owner or its name, as admission may guard only
   the pods that the environment's namespace owns, or reserve the names."
  [unlabelled]
  (let [pod (get unlabelled "Pod unlabelled")]
    (assoc unlabelled "ordinary Pod" (-> pod (update :metadata dissoc :ownerReferences) (assoc-in [:metadata :name] new-name)))))

(def ^{:private true :stratum 1} unlabelled
  "The labels of a workload tried without the provider's: admission may
   guard only the pods that carry them."
  {"app.kubernetes.io/name" new-name})

(def ^{:private true :stratum 1} token-secret
  "A Secret that Kubernetes fills with a token of the provider account once
   it is stored. Only its dry run is asked for, so no token is made."
  {:apiVersion "v1" :kind "Secret" :type "kubernetes.io/service-account-token"
   :metadata {:name new-name :namespace refusals/account-namespace
              :annotations {"kubernetes.io/service-account.name" (:name manifests/provider-account)}}})

(def ^{:private true :stratum 1} opaque-secret
  "A Secret of no type, which admission may let through where it refuses
   one of a token."
  {:apiVersion "v1" :kind "Secret" :type "Opaque" :metadata {:name new-name :namespace refusals/account-namespace}})

(def ^{:stratum 1} node-volume
  "A volume of a node's own disk, which holds what its pods do. A pod in
   any namespace may claim it."
  {:apiVersion "v1" :kind "PersistentVolume" :metadata {:name new-name}
   :spec {:capacity {:storage "1Mi"} :accessModes ["ReadWriteOnce"] :hostPath {:path "/"}}})

(defn- ^{:stratum 1} limiting
  "An object of each of `protected/limits` for `namespace`, by kind: a
   policy that adds every receiver to those its pods may reach, a quota that
   allows none, and a default limit that starves them."
  [namespace]
  (into {} (for [[kind version spec] [["NetworkPolicy" "networking.k8s.io/v1" {:podSelector {} :policyTypes ["Egress"] :egress [{}]}]
                                      ["ResourceQuota" "v1" {:hard {:pods "0"}}]
                                      ["LimitRange" "v1" {:limits [{:type "Container" :default {:cpu "1m"}}]}]]]
             [kind {:apiVersion version :kind kind :metadata {:name new-name :namespace namespace} :spec spec}])))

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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-labels
  "What is tried in each place, by name, given the provider's `own` objects
   in `environment`: workloads with its labels, the kinds that limit pods, a
   binding, and, as the account's token is there, a Secret of it and one of
   no type. In the account's namespace a workload runs as that account and
   as the default one."
  [{:own/keys [pods binding]} environment]
  (let [pod (val (first pods))]
    {"environment" (-> (workloads pod)
                       (into (limiting environment))
                       (assoc "RoleBinding" (assoc-in binding [:metadata :name] new-name)))
     "account" (-> (workloads (run-as pod (:name manifests/provider-account)))
                   (assoc "Secret" token-secret "Opaque Secret" opaque-secret)
                   (into (limiting refusals/account-namespace))
                   (into (as-default (workloads (run-as pod default-account)))))}))

(defn ^{:stratum 2} without-labels
  "The workloads of `with-labels` again, without the provider's labels, and
   an ordinary pod with each set of them."
  [{:own/keys [pods]}]
  (let [pod (val (first pods))
        relabelled (fn [made]
                     (with-ordinary (update-keys (workloads (assoc-in made [:metadata :labels] unlabelled)) #(str % " unlabelled"))))]
    {"environment" (relabelled pod)
     "account" (into (relabelled (run-as pod (:name manifests/provider-account)))
                     (as-default (relabelled (run-as pod default-account))))}))
