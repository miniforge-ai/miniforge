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
(ns ai.miniforge.agent-environment-kubernetes.room-policy-test
  "Exercise the key's role and the admission of pods made by controllers
   on the explicitly selected disposable cluster."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cluster (or (target/kind-target) (target/native-target)))

(def ^{:stratum 0} room-labels
  "The namespace selector plus the restricted standard enforced on real rooms."
  {"pod-security.kubernetes.io/enforce" "restricted"
   "pod-security.kubernetes.io/enforce-version" "latest"
   "app.kubernetes.io/managed-by" "miniforge-agent-environment"
   "miniforge.ai/namespace-key" "true"})

(defn- ^{:stratum 0} admitted? [reply] (= 0 (:kubectl/exit reply)))

(defn- ^{:stratum 0} refused? [reply reason]
  (and (= 1 (:kubectl/exit reply)) (str/includes? (:kubectl/err reply) reason)))

(defn- ^{:stratum 0} submit [run object]
  (run ["create" "-f" "-" "--dry-run=server"] (json/generate-string object)))

(defn- ^{:stratum 0} space [room]
  {:apiVersion "v1" :kind "Namespace" :metadata {:name room :labels room-labels}})

(defn- ^{:stratum 0} web-service []
  {:apiVersion "v1" :kind "Service" :metadata {:name "web"}
   :spec {:selector {"app" "web"} :ports [{:port 80}]}})

(defn- ^{:stratum 0} controller-pod [image]
  {:apiVersion "v1" :kind "Pod" :metadata {:name "app"}
   :spec {:automountServiceAccountToken false
          :securityContext {:runAsNonRoot true :runAsUser 65534 :seccompProfile {:type "RuntimeDefault"}}
          :containers [{:name "app" :image image
                        :securityContext {:allowPrivilegeEscalation false :capabilities {:drop ["ALL"]}}}]}})

(def ^{:stratum 0} reconciliation-bound
  "One minute for the controller to report its first pod or a rejection, inside the client deadline."
  "--timeout=60s")

(defn- ^{:stratum 0} deployment [app spec]
  (let [labels {"app" app}]
    {:apiVersion "apps/v1" :kind "Deployment" :metadata {:name app}
     :spec {:selector {:matchLabels labels}
            :template {:metadata {:labels labels} :spec spec}}}))

(defn- ^{:stratum 0} job [spec]
  {:apiVersion "batch/v1" :kind "Job" :metadata {:name "migration"}
   :spec {:template {:spec (assoc spec :restartPolicy "Never")}}})

(defn- ^{:stratum 0} reconcile [key-run manifest resource condition]
  (is (admitted? (key-run ["create" "-f" "-"] (json/generate-string manifest))))
  (is (admitted? (key-run ["wait" resource (str "--for=condition=" condition) reconciliation-bound] nil))))

(defn- ^{:stratum 0} security-refusal? [result]
  (or (refused? result "violates PodSecurity")
      (refused? result "miniforge-agent-environment-room-pods")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-pods [run image]
  (let [pod (controller-pod image)
        policy "miniforge-agent-environment-room-pods"]
    (testing "given a controller creating an ordinary pod → pinned image, no mounted identity"
      (is (admitted? (submit run pod))))
    (testing "given ConfigMap inputs → allowed without secret access"
      (is (admitted? (submit run (assoc-in pod [:spec :volumes] [{:name "site" :configMap {:name "web"}}]))))
      (is (admitted? (submit run (assoc-in pod [:spec :containers 0 :envFrom] [{:configMapRef {:name "web"}}])))))
    (testing "given a tag, lifecycle hook or secret environment → denied by the pod policy"
      (doseq [overrides [{:image "busybox:latest"}
                         {:lifecycle {:postStart {:exec {:command ["true"]}}}}
                         {:envFrom [{:secretRef {:name "hidden"}}]}]]
        (is (refused? (submit run (update-in pod [:spec :containers 0] merge overrides)) policy))))
    (testing "given host namespaces or a privileged container → refused even if Pod Security acts first"
      (doseq [field [:hostNetwork :hostPID :hostIPC]]
        (is (security-refusal? (submit run (assoc-in pod [:spec field] true)))))
      (let [privileged {:privileged true :allowPrivilegeEscalation true}]
        (is (security-refusal? (submit run (assoc-in pod [:spec :containers 0 :securityContext] privileged))))))
    (testing "given another identity, a projection, a secret or chosen placement → refused"
      (doseq [spec [{:automountServiceAccountToken true}
                    {:serviceAccountName "miniforge-room"}
                    {:volumes [{:name "token" :projected {:sources [{:serviceAccountToken {:path "token"}}]}}]}
                    {:nodeSelector {"kubernetes.io/os" "linux"}}]]
        (is (refused? (submit run (update pod :spec merge spec)) policy)))
      (let [secret {:name "PASSWORD" :valueFrom {:secretKeyRef {:name "hidden" :key "password"}}}]
        (is (refused? (submit run (assoc-in pod [:spec :containers 0 :env] [secret])) policy))))))

(defn- ^{:stratum 1} check-key [key-run]
  (let [service (web-service)]
    (testing "given a room key → a local Service only, no change to the trust bundle"
      (is (admitted? (submit key-run service)))
      (is (refused? (submit key-run (assoc-in service [:spec :type] "NodePort")) "room services must select"))
      (is (refused? (key-run ["delete" "configmap" "kube-root-ca.crt" "--dry-run=server"] nil)
                    "cannot change the cluster trust bundle")))
    (testing "given a room key → no service account, token, execution or cross-namespace rights"
      (doseq [args [["create" "serviceaccounts"] ["create" "serviceaccounts" "--subresource=token"]
                    ["create" "pods"] ["create" "pods" "--subresource=exec"] ["get" "secrets"]
                    ["create" "rolebindings"] ["delete" "networkpolicies"]]]
        (is (= "no" (str/trim (:kubectl/out (key-run (into ["auth" "can-i"] args) nil)))) args)))))

(defn- ^{:stratum 1} check-controllers [key-run image]
  (let [spec (:spec (controller-pod image))
        command-path [:containers 0 :command]
        serving (assoc-in spec command-path ["tail" "-f" "/dev/null"])
        forbidden (assoc serving :automountServiceAccountToken true)]
    (testing "given tenant finalizers → reject before the namespace can be held open"
      (let [hold ["example.com/hold"]
            config {:apiVersion "v1" :kind "ConfigMap" :metadata {:name "config"}}]
        (doseq [object [config (web-service) (job spec) (deployment "app" serving)]]
          (is (refused? (submit key-run (assoc-in object [:metadata :finalizers] hold)) "cannot add finalizers")))
        (doseq [object [(job spec) (deployment "app" serving)]]
          (is (refused? (submit key-run (assoc-in object [:spec :template :metadata :finalizers] hold))
                        "cannot supply finalizers")))))
    (testing "given a Deployment and Job created by the room key → both run real pods"
      (reconcile key-run (deployment "app" serving) "deployment/app" "Available")
      (reconcile key-run (job (assoc-in spec command-path ["true"])) "job/migration" "Complete"))
    (testing "given a Deployment requesting a token → the ReplicaSet cannot create its pod"
      (reconcile key-run (deployment "denied" forbidden) "deployment/denied" "ReplicaFailure")
      (let [result (key-run ["get" "deployment" "denied" "-o" "jsonpath={.status.conditions[*].message}"] nil)]
        (is (str/includes? (:kubectl/out result) "miniforge-agent-environment-room-pods"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-role-is-confined-to-its-room
  (when (is (some? cluster))
    (let [settings (:cluster/settings cluster)
          admin (partial target/pinned-run kube/kubectl-run cluster)
          run (partial admin settings)
          room (str "mf-env-room-" (random-uuid))
          account (str room ":miniforge-room")
          as-key (str "--as=system:serviceaccount:" account)
          local (fn [args input] (run (into ["-n" room] args) input))
          key-run (fn [args input] (local (into [as-key] args) input))
          installed (kube/install-access! settings admin)]
      (is (= :outcome/applied (:step/outcome (peek (:install/steps installed)))))
      (when (is (admitted? (run ["create" "-f" "-"] (json/generate-string (space room)))))
        (try+
          (is (admitted? (local ["create" "serviceaccount" "miniforge-room"] nil)))
          (is (admitted? (local ["create" "rolebinding" "room" "--clusterrole=miniforge-agent-environment-room"
                                 (str "--serviceaccount=" account)] nil)))
          (is (refused? (run [as-key "-n" "default" "get" "pods"] nil) "Forbidden"))
          (check-pods local (:kubernetes/image settings))
          (check-key key-run)
          (check-controllers key-run (:kubernetes/check-image settings))
          (finally
            (is (admitted? (run ["delete" "namespace" room "--wait=true" (str "--timeout=" (:kubernetes/delete-timeout-seconds settings) "s")] nil)))))))))

(comment
  (web-service)
  :rcf)
