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
(ns ai.miniforge.agent-environment-kubernetes.room
  "Bootstrap a keyed namespace before its workload exists. Only the kubelet
   handles the projected token. Withdrawal removes its UID-specific binding.
   The workload's deadline bounds its runtime, and each token
   expires 600 seconds after issue, the shortest the API server grants."
  (:require
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} account "miniforge-room")

(def ^{:stratum 0} label "miniforge.ai/namespace-key")

(def ^{:stratum 0} role "miniforge-agent-environment-room")

(def ^{:stratum 0} mount-path "/var/run/secrets/kubernetes.io/serviceaccount")

(def ^{:stratum 0} volume-name "room-key")

(def ^{:stratum 0} config-annotation "miniforge.ai/room-config")

(def ^{:stratum 0} local-peer {:podSelector {}})

(def ^{:stratum 0} dns
  {:to [{:namespaceSelector {:matchLabels {"kubernetes.io/metadata.name" "kube-system"}}
         :podSelector {:matchLabels {"k8s-app" "kube-dns"}}}]
   :ports [{:protocol "UDP" :port 53} {:protocol "TCP" :port 53}]})

(defn ^{:stratum 0} requested? [request] (true? (:environment/namespace-key? request)))

(defn ^{:stratum 0} supported?
  "Controller pods use default placement. Do not promise other isolation,
   or a room with no longest lease to bound its workload's deadline."
  [settings]
  (let [runtime (get-in settings [:kubernetes/runtimes :isolation/shared-kernel])]
    (and (some? (:kubernetes/room-api settings)) (some? runtime) (empty? (:kubernetes/services settings))
         (pos-int? (get-in settings [:kubernetes/room-limits :room/max-lease-seconds]))
         (nil? (:runtime/class runtime)) (empty? (:runtime/node-selector runtime)) (empty? (:runtime/tolerations runtime)))))

(defn ^{:stratum 0} binding-name [target] (str "room-key-" (:target/uid target)))

(defn- ^{:stratum 0} endpoint [{:keys [ip port]}]
  {:to [{:ipBlock {:cidr (str ip "/32")}}] :ports [{:protocol "TCP" :port port}]})

(defn- ^{:stratum 0} quota [limits defaults]
  (into {"requests.cpu" (str (:limits/cpu-millicores limits) "m")
         "limits.cpu" (str (:limits/cpu-millicores limits) "m")
         "limits.ephemeral-storage" (str (:limits/ephemeral-storage-mib limits) "Mi")
         "limits.memory" (str (:limits/memory-mib limits) "Mi")}
        (map (fn [[kind n]] [(str "count/" (name kind)) (str n)]))
        (:room/counts defaults)))

(defn- ^{:stratum 0} container-defaults [defaults]
  {:type "Container"
   :default {:cpu (str (:limits/cpu-millicores defaults) "m")
             :ephemeral-storage (str (:limits/ephemeral-storage-mib defaults) "Mi")}})

(defn ^{:stratum 0} deadline-seconds
  "Whole seconds from `now` to the lease's end, rounded down. Below 1 when
   under a second is left; the API server refuses a pod with that deadline."
  [request now]
  (Math/floorDiv (- (inst-ms (:environment/expires-at request)) (inst-ms now)) 1000))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} client-config
  "A namespace-local context. The client re-reads the projected file on rotation."
  [space]
  (json/generate-string
   {:apiVersion "v1" :kind "Config" :current-context "room"
    :clusters [{:name "local" :cluster {:server "https://kubernetes.default.svc"
                                        :certificate-authority (str mount-path "/ca.crt")}}]
    :contexts [{:name "room" :context {:cluster "local" :user account :namespace space}}]
    :users [{:name account :user {:tokenFile (str mount-path "/token")}}]}))

(def ^{:stratum 1} projection
  {:name volume-name
   :projected {:sources [{:serviceAccountToken {:path "token" :expirationSeconds 600}}
                         {:configMap {:name "kube-root-ca.crt" :items [{:key "ca.crt" :path "ca.crt"}]}}
                         {:downwardAPI {:items [{:path "namespace" :fieldRef {:apiVersion "v1" :fieldPath "metadata.namespace"}}
                                                {:path "config" :fieldRef {:apiVersion "v1"
                                                                           :fieldPath (str "metadata.annotations['" config-annotation "']")}}]}}]}})

(defn ^{:stratum 1} unavailable?
  "A key is asked for and this provider cannot offer one: another isolation
   level, unsupported settings, or a lease longer, from `now`, than the
   room's maximum, compared to the millisecond before any rounding."
  [settings request now]
  (and (requested? request)
       (or (not= :isolation/shared-kernel (:environment/isolation request)) (not (supported? settings))
           (< (* 1000 (get-in settings [:kubernetes/room-limits :room/max-lease-seconds]))
              (- (inst-ms (:environment/expires-at request)) (inst-ms now))))))

(defn ^{:stratum 1} resources
  "Quota and network isolation precede the account. Bind last."
  [settings target]
  (let [space (:target/namespace target)
        defaults (:kubernetes/room-limits settings)
        metadata {:namespace space :name account :labels {"miniforge.ai/room-uid" (:target/uid target)}}
        network {:apiVersion "networking.k8s.io/v1" :kind "NetworkPolicy" :metadata metadata}]
    [[:step/room-quota {:apiVersion "v1" :kind "ResourceQuota" :metadata metadata
                        :spec {:hard (quota (:kubernetes/max-limits settings) defaults)}}]
     [:step/room-network (assoc network :spec {:podSelector {} :policyTypes ["Ingress" "Egress"]
                                               :ingress [{:from [local-peer]}] :egress [{:to [local-peer]} dns]})]
     [:step/room-api (assoc network :metadata (assoc metadata :name "miniforge-api")
                            :spec {:podSelector {:matchLabels {label "true"}} :policyTypes ["Egress"]
                                   :egress (mapv endpoint (:kubernetes/room-api settings))})]
     [:step/room-defaults {:apiVersion "v1" :kind "LimitRange" :metadata metadata
                           :spec {:limits [(container-defaults defaults)]}}]
     [:step/room-account {:apiVersion "v1" :kind "ServiceAccount" :metadata metadata :automountServiceAccountToken false}]
     [:step/room-key {:apiVersion "rbac.authorization.k8s.io/v1" :kind "RoleBinding"
                      :metadata (assoc metadata :name (binding-name target))
                      :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole" :name role}
                      :subjects [{:kind "ServiceAccount" :name account :namespace space}]}]]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} project
  "Mount the rotating credentials only on the workload, which the kubelet
   starts stopping at the deadline with no requested termination grace."
  [spec deadline]
  (-> spec
      (assoc :serviceAccountName account :activeDeadlineSeconds deadline :terminationGracePeriodSeconds 0)
      (update :volumes conj projection)
      (assoc-in [:containers 0 :env] [{:name "KUBECONFIG" :value (str mount-path "/config")}])
      (update-in [:containers 0 :volumeMounts] conj {:name volume-name :mountPath mount-path :readOnly true})))

(comment
  (binding-name {:target/uid "room-id"})
  :rcf)
