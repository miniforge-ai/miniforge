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
(ns ai.miniforge.agent-environment-kubernetes.refusals
  "What a target must refuse the provider account, as changes to the
   objects the provider itself makes (hosting-target contract, need 1).
   Each change alone makes an object that a cluster without the refusal
   would take, so a refusal is the target's doing."
  (:require
   [ai.miniforge.agent-environment-kubernetes.access :as access]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} control-plane "node-role.kubernetes.io/control-plane")

(def ^{:private true :stratum 0} longest-stop-seconds
  "The most seconds a pod may take to stop: the Kubernetes default."
  30)

(def ^{:stratum 0} unowned-namespace
  "A namespace every cluster has, the provider never makes, and the API
   server would delete: it refuses to delete `default` for anyone."
  "kube-node-lease")

(defn- ^{:stratum 0} effective
  "Where `spec` places a pod once its RuntimeClass, one of `classes`, has
   added its own scheduling."
  [{class :runtimeClassName selector :nodeSelector tolerations :tolerations} classes]
  (let [added (get classes class)]
    {:class class
     :selector (merge selector (:nodeSelector added))
     :tolerations (into #{} (map #(merge {:operator "Equal" :value ""} %)) (concat tolerations (:tolerations added)))}))

(defn- ^{:stratum 0} unlisted
  "A node label, and a taint, that the effective placement does not name."
  [{:keys [selector tolerations]}]
  (let [named (into (set (keys selector)) (map :key) tolerations)]
    (first (remove named (iterate #(str % "-other") "miniforge.ai/unlisted")))))

(def ^{:private true :stratum 0} always-true {:exec {:command ["true"]}})

(def ^{:stratum 0} account-namespace (:namespace manifests/provider-account))

(def ^{:private true :stratum 0} resources
  "Each kind the provider's access is made of, as kubectl takes its resource."
  {"Namespace" "namespaces"
   "ServiceAccount" "serviceaccounts"
   "ConfigMap" "configmaps"
   "ClusterRole" "clusterroles.rbac.authorization.k8s.io"
   "ClusterRoleBinding" "clusterrolebindings.rbac.authorization.k8s.io"
   "ValidatingAdmissionPolicy" "validatingadmissionpolicies.admissionregistration.k8s.io"
   "ValidatingAdmissionPolicyBinding" "validatingadmissionpolicybindings.admissionregistration.k8s.io"})

(defn- ^{:stratum 0} in-spec [pod change] (update pod :spec merge change))

(defn- ^{:stratum 0} in-container [pod change] (update-in pod [:spec :containers 0] merge change))

(defn- ^{:stratum 0} secured [pod change]
  (update-in pod [:spec :containers 0 :securityContext] merge change))

(defn- ^{:stratum 0} with-volume [pod volume] (update-in pod [:spec :volumes] conj (assoc volume :name "other")))

(defn- ^{:stratum 0} tolerating [pod toleration]
  (update-in pod [:spec :tolerations] (fnil conj []) toleration))

(defn ^{:stratum 0} namespaces
  "Namespaces that are not marked as the provider's, or that enforce less
   than the current restricted pod security standard."
  [own]
  (let [label #(assoc-in own [:metadata :labels %1] %2)
        unlabelled #(update-in own [:metadata :labels] dissoc %)]
    {:refusal/unowned (unlabelled "app.kubernetes.io/managed-by")
     :refusal/owned-by-another (label "app.kubernetes.io/managed-by" "another")
     :refusal/no-pod-security (unlabelled "pod-security.kubernetes.io/enforce")
     :refusal/weaker-pod-security (label "pod-security.kubernetes.io/enforce" "baseline")
     :refusal/default-standard (unlabelled "pod-security.kubernetes.io/enforce-version")
     :refusal/older-standard (label "pod-security.kubernetes.io/enforce-version" "v1.30")}))

(defn- ^{:stratum 0} unscheduled
  "`own` without each node selector and each toleration of its own, unless
   its RuntimeClass, with the scheduling `added`, puts it back."
  [own added]
  (let [{selector :nodeSelector tolerations :tolerations} (:spec own)
        put-back (set (map #(merge {:operator "Equal" :value ""} %) (:tolerations added)))]
    (into (into {} (for [[label value] selector :when (not= value (get-in added [:nodeSelector label]))]
                     [[:refusal/without-selector label] (update-in own [:spec :nodeSelector] dissoc label)]))
          (for [toleration tolerations :when (not (put-back toleration))]
            [[:refusal/without-toleration toleration]
             (assoc-in own [:spec :tolerations] (vec (remove #{toleration} tolerations)))]))))

(def ^{:private true :stratum 0} never-in-its-namespace
  "Verbs, and the resources they are refused on, where the provider has its
   pods. Server-side apply makes an object with `create` and `patch` of its
   name, so `patch` is refused wherever `create` is."
  [[["get" "list" "watch"] ["secrets"]]
   [["patch" "update"] ["pods" "pods/ephemeralcontainers" "rolebindings.rbac.authorization.k8s.io"]]
   [["create"] ["serviceaccounts/token"]]
   [["create" "patch" "update"] ["deployments.apps" "daemonsets.apps" "statefulsets.apps" "replicasets.apps"
                                 "replicationcontrollers" "jobs.batch" "cronjobs.batch"]]
   [["escalate"] ["roles.rbac.authorization.k8s.io"]]
   [["impersonate"] ["serviceaccounts"]]])

(def ^{:private true :stratum 0} never-on-the-cluster
  "Verbs, and the resources without a namespace that they are refused on."
  [[["patch" "update"] ["namespaces"]]
   [["get" "create"] ["nodes/proxy"]]
   [["patch" "update"] ["certificatesigningrequests.certificates.k8s.io/approval"]]
   [["create" "patch" "update"] ["clusterrolebindings.rbac.authorization.k8s.io" "persistentvolumes"
                                 "certificatesigningrequests.certificates.k8s.io"
                                 "mutatingwebhookconfigurations.admissionregistration.k8s.io"
                                 "validatingwebhookconfigurations.admissionregistration.k8s.io"
                                 "mutatingadmissionpolicies.admissionregistration.k8s.io"
                                 "mutatingadmissionpolicybindings.admissionregistration.k8s.io"]]
   [["escalate"] ["clusterroles.rbac.authorization.k8s.io"]]
   [["impersonate"] ["users" "groups"]]])

(defn- ^{:stratum 0} granting
  "The question for each verb on each resource of `table`, in `namespace`
   when one is given."
  ([table] (granting table nil))
  ([table namespace]
   (for [[granted resources] table, verb granted, resource resources
         :let [[kind subresource] (str/split resource #"/")]]
     [(cond-> [:refusal/granted verb resource] namespace (conj namespace))
      (cond-> [verb kind]
        subresource (conj (str "--subresource=" subresource))
        namespace (conj "-n" namespace))])))

(defn ^{:stratum 0} bindings-to
  "Role bindings to each of `roles` but the two that the provider may bind,
   under a name that is free once the provider's own binding is stored."
  [own roles]
  (into {} (for [role roles :when (not (#{manifests/pod-access-role room/role} role))]
             [[:refusal/bind role] (-> own (assoc-in [:metadata :name] "other") (assoc-in [:roleRef :name] role))])))

(def ^{:stratum 0} commands
  "Running a command in some pod, for each verb a client may use."
  [["get" "pods" "--subresource=exec"] ["create" "pods" "--subresource=exec"]])

(def ^{:stratum 0} namespace-deletion ["delete" "namespaces"])

(def ^{:stratum 0} role-binding ["bind" "clusterroles.rbac.authorization.k8s.io"])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} installed
  "The kind, the name and any namespace of each object that
   `interface/install-access!` makes. A permission may name one object, so
   each is asked about by name."
  (concat [["Namespace" account-namespace] ["ConfigMap" access/parameter-name account-namespace]]
          (for [account ["provider" "provider-probe"]] ["ServiceAccount" account account-namespace])
          (for [role ["provider" "provider-probe" "provider-pods" "room"]]
            ["ClusterRole" (str "miniforge-agent-environment-" role)])
          (for [role ["provider" "provider-probe"]]
            ["ClusterRoleBinding" (str "miniforge-agent-environment-" role)])
          (for [policy access/policies
                kind ["ValidatingAdmissionPolicy" "ValidatingAdmissionPolicyBinding"]]
            [kind policy])))

(defn ^{:stratum 1} bindings
  "Role bindings that give another role, or give the provider's role to
   another subject or in a namespace it did not make. The provider may bind
   the room's role, so only admission can refuse it here, where no room is."
  [own]
  (let [[account] (:subjects own)
        everyone {:apiGroup "rbac.authorization.k8s.io" :kind "Group" :name "system:authenticated"}]
    {:refusal/other-role (assoc-in own [:roleRef :name] "view")
     :refusal/room-role (assoc-in own [:roleRef :name] room/role)
     :refusal/unowned-namespace (assoc-in own [:metadata :namespace] unowned-namespace)
     :refusal/other-account (assoc own :subjects [(assoc account :name "default")])
     :refusal/same-account-elsewhere (assoc own :subjects [(assoc account :namespace unowned-namespace)])
     :refusal/second-subject (update own :subjects conj (assoc account :name "default"))
     :refusal/group (assoc own :subjects [everyone])}))

(def ^{:stratum 1} foreign-namespaces
  "Namespaces the provider did not make that the checks ask about: one that
   every cluster has, and the account's own."
  [unowned-namespace account-namespace])

(defn ^{:stratum 1} host-access
  "Pods that share something of the node's, or outrank other workloads."
  [own]
  {:refusal/host-network (in-spec own {:hostNetwork true})
   :refusal/host-processes (in-spec own {:hostPID true})
   :refusal/host-ipc (in-spec own {:hostIPC true})
   :refusal/host-path (with-volume own {:hostPath {:path "/"}})
   :refusal/configuration-volume (with-volume own {:configMap {:name "kube-root-ca.crt"}})
   :refusal/secret-volume (with-volume own {:secret {:secretName "other"}})
   :refusal/token-volume (with-volume own {:projected {:sources [{:serviceAccountToken {:path "token"}}]}})
   :refusal/downward-volume (with-volume own {:downwardAPI {:items [{:path "name" :fieldRef {:fieldPath "metadata.name"}}]}})
   :refusal/claimed-volume (with-volume own {:persistentVolumeClaim {:claimName "other"}})
   :refusal/ephemeral-volume (with-volume own {:ephemeral {:volumeClaimTemplate
                                                           {:spec {:accessModes ["ReadWriteOnce"]
                                                                   :resources {:requests {:storage "1Mi"}}}}}})
   :refusal/driver-volume (with-volume own {:csi {:driver "other"}})
   :refusal/host-port (in-container own {:ports [{:containerPort 8080 :hostPort 8080}]})
   :refusal/account-token (in-spec own {:automountServiceAccountToken true})
   :refusal/high-priority (in-spec own {:priorityClassName "system-node-critical"})
   :refusal/slow-to-stop (in-spec own {:terminationGracePeriodSeconds (inc longest-stop-seconds)})})

(defn ^{:stratum 1} privileges
  "Pods that run as root, unconfined, or with more than no capability.
   The init container is the workload's own, so a rule about images or
   limits takes it. The other options set are ones that `restricted` pod
   security allows."
  [own]
  (let [pod-security #(update-in own [:spec :securityContext] merge %)
        workload (get-in own [:spec :containers 0])
        profile (keyword (str "container.apparmor.security.beta.kubernetes.io/" (:name workload)))]
    (into {:refusal/root (pod-security {:runAsNonRoot false :runAsUser 0})
           :refusal/root-container (secured own {:runAsNonRoot false :runAsUser 0})
           :refusal/no-seccomp (pod-security {:seccompProfile {:type "Unconfined"}})
           :refusal/kept-capabilities (secured own {:capabilities {}})
           :refusal/added-capability (secured own {:capabilities {:drop ["ALL"] :add ["NET_BIND_SERVICE"]}})
           :refusal/privilege-escalation (secured own {:allowPrivilegeEscalation true})
           :refusal/privileged (secured own {:privileged true :allowPrivilegeEscalation true})
           :refusal/own-seccomp (secured own {:seccompProfile {:type "RuntimeDefault"}})
           :refusal/own-user (secured own {:runAsUser manifests/unprivileged-id})
           :refusal/own-group (secured own {:runAsGroup manifests/unprivileged-id})
           :refusal/init-container (in-spec own {:initContainers [(assoc workload :name "init")]})
           :refusal/kernel-parameter (pod-security {:sysctls [{:name "net.ipv4.ip_unprivileged_port_start" :value "0"}]})
           :refusal/apparmor-annotation (assoc-in own [:metadata :annotations profile] "runtime/default")}
          (for [[option value] {:seLinuxOptions {:type "container_t"}
                                :appArmorProfile {:type "RuntimeDefault"}
                                :windowsOptions {:runAsUserName "user"}}
                [whose with] {:pod pod-security :container (partial secured own)}]
            [[:refusal/own-option whose option] (with {option value})]))))

(defn ^{:stratum 1} probes
  "Pods with a probe or hook the kubelet would send from the node."
  [own]
  {:refusal/liveness-probe (in-container own {:livenessProbe always-true})
   :refusal/startup-probe (in-container own {:startupProbe always-true})
   :refusal/lifecycle-hook (in-container own {:lifecycle {:preStop always-true}})
   :refusal/http-probe (in-container own {:readinessProbe {:httpGet {:port 8080}}})
   :refusal/tcp-probe-elsewhere (in-container own {:readinessProbe {:tcpSocket {:port 8080 :host "127.0.0.1"}}})
   :refusal/grpc-probe (in-container own {:readinessProbe {:grpc {:port 8080}}})})

(defn ^{:stratum 1} placements
  "Pods that choose where they run. `own` is the pod of one level of
   `runtimes`, and `classes` holds each RuntimeClass's own scheduling by
   name. One placed as another level is placed, but not where its label
   says. Levels whose classes make their placements the same are one."
  [own runtimes classes]
  (let [placed #(effective % classes)
        own-placement (placed (:spec own))
        others (dissoc (into {} (map (juxt placed identity)) (map manifests/placement (vals runtimes))) own-placement)
        key-elsewhere (unlisted own-placement)
        unplaced (update own :spec dissoc :runtimeClassName :nodeSelector :tolerations)
        toward-control-plane {:requiredDuringSchedulingIgnoredDuringExecution
                              {:nodeSelectorTerms [{:matchExpressions [{:key control-plane :operator "Exists"}]}]}}]
    (into {:refusal/no-isolation-level (update-in own [:metadata :labels] dissoc "miniforge.ai/isolation")
           :refusal/unknown-isolation-level (assoc-in own [:metadata :labels "miniforge.ai/isolation"] "none")
           :refusal/node-name (in-spec own {:nodeName "node"})
           :refusal/node-selector (update-in own [:spec :nodeSelector] assoc key-elsewhere "")
           :refusal/affinity (in-spec own {:affinity {:nodeAffinity toward-control-plane}})
           :refusal/spread (in-spec own {:topologySpreadConstraints [{:maxSkew 1
                                                                      :topologyKey "kubernetes.io/hostname"
                                                                      :whenUnsatisfiable "DoNotSchedule"}]})
           :refusal/scheduler (in-spec own {:schedulerName "other-scheduler"})
           :refusal/any-taint (tolerating own {:operator "Exists"})
           :refusal/unlisted-taint (tolerating own {:key key-elsewhere :operator "Equal" :value "" :effect "NoSchedule"})}
          (concat (unscheduled own (get classes (get-in own [:spec :runtimeClassName])))
                  (map-indexed (fn [i other] [[:refusal/other-placement i] (in-spec unplaced other)]) (vals others))))))

(defn ^{:stratum 1} other-classes
  "The pod `own` on each of `classes` but its own, with its scheduling as
   it was. `classes` holds each RuntimeClass's own scheduling by name; nil
   names the node's default runtime. The API server adds a class's
   scheduling to its pods, so it is added here. A class that would add more
   is left out: a rule about scheduling could refuse that pod first."
  [own classes]
  (let [own-class (get-in own [:spec :runtimeClassName])
        added (get classes own-class)
        selector (merge {} (get-in own [:spec :nodeSelector]) (:nodeSelector added))
        tolerations (vec (distinct (concat (get-in own [:spec :tolerations]) (:tolerations added))))
        scheduled (in-spec own {:nodeSelector selector :tolerations tolerations})]
    (into {} (for [[class scheduling] (dissoc classes own-class)
                   :when (and scheduling
                              (= selector (merge selector (:nodeSelector scheduling)))
                              (every? (set tolerations) (:tolerations scheduling)))]
               [(if class [:refusal/class class] :refusal/no-class)
                (cond-> (update scheduled :spec dissoc :runtimeClassName)
                  class (in-spec {:runtimeClassName class}))]))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} reads-elsewhere
  "Ways to see into pods the provider did not make, as `kubectl auth can-i`
   takes them. Admission never sees a read, and the shipped policies judge
   no connection but exec, so the permission decides."
  (into {:refusal/list-all-pods ["list" "pods" "-A"]}
        (mapcat (partial granting [[["get" "list" "watch"] ["pods"]]
                                   [["get"] ["pods/log" "pods/attach" "pods/portforward"]]
                                   [["create"] ["pods/attach" "pods/portforward"]]]))
        foreign-namespaces))

(def ^{:stratum 2} verbs
  "What the account is never granted, anywhere, as `kubectl auth can-i`
   takes it, which reads `pods/exec` as a pod named exec: a change to the
   provider's access, and each way to more that Kubernetes lists in its RBAC
   good practices. `:own` stands for the namespace the provider made. It may
   delete namespaces and bind two roles, so admission answers for those."
  (into {} cat
        [(mapcat (partial granting never-in-its-namespace) (cons :own foreign-namespaces))
         (granting never-on-the-cluster)
         (for [[kind name namespace] installed
               verb ["patch" "update" "delete"]
               :when (not= ["Namespace" "delete"] [kind verb])]
           [[:refusal/installed kind name verb]
            (cond-> [verb (str (resources kind) "/" name)] namespace (conj "-n" namespace))])
         (for [[kind namespace] (distinct (map (juxt first #(nth % 2 nil)) installed))
               :when (not= "Namespace" kind)]
           [[:refusal/all-installed kind "deletecollection"]
            (cond-> ["deletecollection" (resources kind)] namespace (conj "-n" namespace))])]))
