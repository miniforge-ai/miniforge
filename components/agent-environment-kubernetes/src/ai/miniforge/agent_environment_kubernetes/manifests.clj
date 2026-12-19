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
(ns ai.miniforge.agent-environment-kubernetes.manifests
  "The namespace, pod access and pod one environment is made of, and the
   pods that run its checks: the workload and each declared service, and
   each check, non-root, with no host path or
   automatically mounted service-account token, on the RuntimeClass its isolation level maps to,
   so a missing one fails admission instead of running on the node default.
   `:target/uid` here is the namespace's own UID, not the environment UID."
  (:require
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.room :as room]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} pod-name
  "The workload pod's name in the namespace whose UID is `namespace-uid`: a
   namespace recreated under the same name has another UID, so a call meant
   for the old one finds no pod rather than the newcomer's."
  [namespace-uid]
  (str "workload-" namespace-uid))

(def ^{:stratum 0} container-name "workload")

(def ^{:stratum 0} restart-policy
  "Neither the workload nor a check Pod may restart after exit."
  "Never")

(def ^{:stratum 0} check-container-name "check")

(def ^{:stratum 0} check-pod-prefix "The fixed start of every check pod's name; a random UUID follows it." "check-")

(def ^{:stratum 0} check-label
  "The label every check pod carries, and observation leaves such pods out.
   Admission refuses a pod carrying it from anyone but the provider, and
   its addition to any pod, so no other pod can hide behind it."
  "miniforge.ai/readiness-check")

(def ^{:stratum 0} check-readiness-gate
  "A readiness gate condition nothing ever sets, so a check pod is never
   Ready: a Service whose selector matches it lists it as not ready, unless
   the Service publishes addresses that are not ready."
  "miniforge.ai/serves-traffic")

(def ^{:stratum 0} work-volume
  "The emptyDir volume holding the workload's files; also its working directory."
  {:volume/name "work" :volume/path "/work"})

(def ^{:stratum 0} tmp-volume
  "A writable /tmp, since the root filesystem is read-only."
  {:volume/name "tmp" :volume/path "/tmp"})

(def ^{:stratum 0} unprivileged-id
  "The conventional `nobody` uid and gid every image carries."
  65534)

(def ^{:stratum 0} managed-by
  "Label value marking resources this provider created."
  "miniforge-agent-environment")

(def ^{:stratum 0} pod-security-labels
  "Pod Security Admission labels on every environment namespace. The
   restricted standard, which the provider's pods meet, is enforced, so a
   pod made there with host access or privilege is refused. The version is
   named, since an absent one takes the cluster's configured default, which
   may be an older standard."
  {"pod-security.kubernetes.io/enforce" "restricted"
   "pod-security.kubernetes.io/enforce-version" "latest"})

(def ^{:stratum 0} pod-access-role
  "The ClusterRole holding the provider's pod access. `provider-rbac.yaml`
   grants it only through the RoleBinding the provider makes in each
   namespace it creates."
  "miniforge-agent-environment-provider-pods")

(def ^{:stratum 0} provider-account
  "The service account `provider-rbac.yaml` installs for the provider, as a
   RoleBinding subject."
  {:kind "ServiceAccount" :name "provider" :namespace "miniforge-agent-environment"})

(def ^{:stratum 0} container-security
  {:allowPrivilegeEscalation false
   :readOnlyRootFilesystem true
   :capabilities {:drop ["ALL"]}})

(def ^{:stratum 0} termination-message-policy
  "A container that fails with no termination message of its own gets its
   log's tail as one, so the runtime's `exec format error` for an image
   built for another architecture shows in the pod's status."
  "FallbackToLogsOnError")

(defn ^{:stratum 0} quantities
  [limits]
  {:cpu (str (:limits/cpu-millicores limits) "m")
   :memory (str (:limits/memory-mib limits) "Mi")
   :ephemeral-storage (str (:limits/ephemeral-storage-mib limits) "Mi")})

(defn ^{:stratum 0} volume [v] {:name (:volume/name v) :emptyDir {}})

(defn ^{:stratum 0} mount [v] {:name (:volume/name v) :mountPath (:volume/path v)})

(defn ^{:stratum 0} placement
  "The pod placement configured for an isolation level."
  [{:runtime/keys [class node-selector tolerations]}]
  (cond-> {}
    class (assoc :runtimeClassName class)
    (seq node-selector) (assoc :nodeSelector node-selector)
    (seq tolerations) (assoc :tolerations tolerations)))

(defn ^{:stratum 0} service-volume
  "`base` renamed for one service, so no two containers share it."
  [base service]
  (assoc base :volume/name (str (:volume/name base) "-" (:service/name service))))

(defn ^{:stratum 0} readiness-probe
  "A service's readiness probe on the settings' period and timeout. Until
   it passes the container is not ready, however long it has been running."
  [settings ready]
  (let [check (if-let [argv (:probe/exec ready)]
                {:exec {:command argv}}
                {:tcpSocket {:port (:probe/tcp-port ready)}})]
    (assoc check
           :periodSeconds (:kubernetes/probe-period-seconds settings)
           :timeoutSeconds (:kubernetes/probe-timeout-seconds settings))))

(defn ^{:stratum 0} env-var [[var-name value]] {:name var-name :value value})

(defn ^{:stratum 0} namespace-owner
  "An owner reference from the pod to the namespace it was made for. If
   that namespace is gone, or was recreated under its name before the pod
   was created, no owner has this UID and garbage collection removes the
   pod, so a late create never leaves a pod in a newcomer's namespace. It
   marks the namespace as the pod's controller, so no ReplicaSet, Job or
   other controller whose selector matches the pod's labels adopts it, or
   deletes it as one replica too many."
  [namespace-name namespace-uid]
  {:apiVersion "v1"
   :kind "Namespace"
   :name namespace-name
   :uid namespace-uid
   :controller true})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} scratch-volumes
  "Every volume the pod mounts, all emptyDir: never a host path."
  [work-volume tmp-volume])

(defn ^{:stratum 1} pod-access-binding
  "The RoleBinding giving the provider's own account `pod-access-role` in
   `namespace`, labelled `labels`."
  [namespace labels]
  {:apiVersion "rbac.authorization.k8s.io/v1"
   :kind "RoleBinding"
   :metadata {:name pod-access-role :namespace namespace :labels labels}
   :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole" :name pod-access-role}
   :subjects [provider-account]})

(defn ^{:stratum 1} labels
  [target request]
  {"app.kubernetes.io/managed-by" managed-by
   "miniforge.ai/tenant-id" (str (:environment/tenant-id request))
   "miniforge.ai/run-id" (str (:environment/run-id request))
   "miniforge.ai/task-id" (str (:environment/task-id request))
   "miniforge.ai/lease-generation" (str (:target/generation target))
   "miniforge.ai/isolation" (name (:environment/isolation request))})

(def ^{:stratum 1} pod-security
  {:runAsNonRoot true
   :runAsUser unprivileged-id
   :runAsGroup unprivileged-id
   :fsGroup unprivileged-id
   :seccompProfile {:type "RuntimeDefault"}})

(defn ^{:stratum 1} container
  "The workload container, with `mounts` mounted."
  [settings request mounts]
  (let [resources (quantities (:environment/limits request))]
    {:name container-name
     :image (:kubernetes/image settings)
     :command (:kubernetes/keep-alive settings)
     :workingDir (:volume/path work-volume)
     :resources {:requests resources :limits resources}
     :securityContext container-security
     :terminationMessagePolicy termination-message-policy
     :volumeMounts mounts}))

(defn ^{:stratum 1} service-container
  "A declared service's container: its image and command, its environment
   variables in name order, its own /tmp, and its readiness probe."
  [settings service]
  (let [resources (quantities (:service/limits service))
        env (mapv env-var (sort (:service/env service)))
        probe (readiness-probe settings (:service/ready service))
        scratch (mount (service-volume tmp-volume service))]
    (cond-> {:name (:service/name service)
             :image (:service/image service)
             :resources {:requests resources :limits resources}
             :securityContext container-security
             :terminationMessagePolicy termination-message-policy
             :readinessProbe probe
             :volumeMounts [scratch]}
      (:service/command service) (assoc :command (:service/command service))
      (seq env) (assoc :env env))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} namespace-manifest
  "The environment's namespace, annotated with `profile` when there is one."
  [target request profile]
  (let [metadata (cond-> {:name (:target/namespace target) :labels (merge (labels target request) pod-security-labels)}
                   (room/requested? request) (assoc-in [:labels room/label] "true")
                   (:environment/placement-id request)
                   (assoc-in [:annotations "miniforge.ai/placement-id"] (:environment/placement-id request))
                   profile (assoc-in [:annotations handle/profile-annotation] profile))]
    {:apiVersion "v1"
     :kind "Namespace"
     :metadata metadata}))

(defn ^{:stratum 2} pod-access-manifest
  "The RoleBinding giving the provider's own account `pod-access-role` in
   the environment's namespace, made before the pod, so the provider reads,
   waits on and execs into pods only in namespaces it made. Deleting the
   namespace deletes it."
  [target request]
  (pod-access-binding (:target/namespace target) (labels target request)))

(defn ^{:stratum 2} pod-manifest
  "The environment's single long-lived pod: the workload, then each declared
   service. `runtime` is the isolation level's `{:runtime/class
   :runtime/node-selector}`. A keyed pod's runtime is the remaining lease at `now`."
  [settings runtime target request now]
  (let [services (:kubernetes/services settings)
        workload (container settings request (mapv mount scratch-volumes))
        volumes (into (mapv volume scratch-volumes) (map #(volume (service-volume tmp-volume %))) services)
        owner (cond-> (labels target request) (room/requested? request) (assoc room/label "true"))
        owned-by (namespace-owner (:target/namespace target) (:target/uid target))
        base {:restartPolicy restart-policy
              :automountServiceAccountToken false
              :enableServiceLinks false
              :securityContext pod-security
              :containers (into [workload] (map #(service-container settings %)) services)
              :volumes volumes}
        spec (cond-> (merge base (placement runtime)) (room/requested? request) (room/project (room/deadline-seconds request now)))]
    {:apiVersion "v1"
     :kind "Pod"
     :metadata (cond-> {:name (pod-name (:target/uid target))
                        :namespace (:target/namespace target)
                        :labels owner
                        :ownerReferences [owned-by]}
                 (room/requested? request)
                 (assoc :annotations {room/config-annotation (room/client-config (:target/namespace target))})
                 (:environment/placement-id request)
                 (assoc-in [:annotations "miniforge.ai/placement-id"] (:environment/placement-id request)))
     :spec spec}))

(defn ^{:stratum 2} check-pod-manifest
  "A pod that runs one check to its end: `argv` on `image`, named `pod`, in
   `placed`'s namespace, placed as `runtime` places the isolation level
   `placed` names, for at most `deadline-seconds`. It carries only the
   labels admission needs, never the workload's or the provider's own, so
   no Service selecting either matches it; and its readiness gate is never
   met, so it is never a ready endpoint of a Service that does, unless that
   Service publishes addresses that are not ready. It runs
   non-root on a read-only root with a writable /tmp, under the settings'
   check limits."
  [settings runtime placed pod {:pod/keys [image argv]} deadline-seconds]
  (let [resources (quantities (:kubernetes/check-limits settings))
        isolation (:target/isolation placed)
        owned-by (namespace-owner (:target/namespace placed) (:target/uid placed))
        container {:name check-container-name
                   :image image
                   :command argv
                   :resources {:requests resources
                               :limits resources}
                   :securityContext container-security
                   :volumeMounts [(mount tmp-volume)]}
        base {:restartPolicy restart-policy
              :automountServiceAccountToken false
              :enableServiceLinks false
              :activeDeadlineSeconds deadline-seconds
              :readinessGates [{:conditionType check-readiness-gate}]
              :securityContext pod-security
              :containers [container]
              :volumes [(volume tmp-volume)]}
        spec (merge base (placement runtime))]
    {:apiVersion "v1"
     :kind "Pod"
     :metadata {:name pod
                :namespace (:target/namespace placed)
                :labels {"miniforge.ai/isolation" isolation
                         check-label "true"}
                :ownerReferences [owned-by]}
     :spec spec}))
