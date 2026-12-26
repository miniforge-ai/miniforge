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
(ns ai.miniforge.agent-environment-kubernetes.provider-confinement-test
  "The provider account's confinement, on a kind target only: the fixture
   installs the access for this run's settings, makes two RuntimeClasses
   and provisions as the provider's account by impersonation. Each refused
   pod shape, RoleBinding and pod read must be refused by its own rule, and
   only the provider may label a pod as a readiness check."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as cluster-target]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kind-cluster (cluster-target/kind-target))

(def ^{:stratum 0 :dynamic true} *confined*
  "What the fixture made: `:settings`, `:as-provider` (a runner of args and
   stdin), `:envs` (each `{:target :outcomes}`) and `:env`, the
   dedicated-kernel environment's target as manifests take it."
  nil)

(def ^{:stratum 0} pod-policy "miniforge-agent-environment-provider-pods")

(def ^{:stratum 0} pod-rules
  "A fragment of each pod rule's message: the first rule a pod breaks is the one its refusal names."
  {:level "labelled with an isolation level" :class "on the RuntimeClass" :selector "with the node selector"
   :exact "exact NoSchedule ones" :listed "with the tolerations its" :placement "name no node"
   :account "mount no service account token" :grace "at most 30 seconds to stop" :container "probe only by exec"})

(def ^{:stratum 0} grace-bound
  "The most seconds the provider pod policy lets a pod take to stop: the Kubernetes default."
  30)

(def ^{:stratum 0} day-seconds (* 24 60 60))

(def ^{:stratum 0} binding-policy "miniforge-agent-environment-provider-rolebindings")

(def ^{:stratum 0} check-policy "miniforge-agent-environment-check-pods")

(def ^{:stratum 0} controller-account
  "The account the ReplicaSet controller creates its pods as."
  "system:serviceaccount:kube-system:replicaset-controller")

(def ^{:stratum 0} sandbox-class "miniforge-confinement-sandbox")

(def ^{:stratum 0} other-class "miniforge-confinement-other")

(def ^{:stratum 0} control-plane "node-role.kubernetes.io/control-plane")

(def ^{:stratum 0} unmanaged-pod
  "A pod an administrator makes in a namespace the provider did not make."
  {:apiVersion "v1" :kind "Pod" :metadata {:name "confinement-unmanaged" :namespace "default"}
   :spec {:containers [{:name "c" :image "docker.io/library/busybox:1.36"}]}})

(defn- ^{:stratum 0} request [isolation]
  {:environment/isolation isolation :environment/tenant-id (random-uuid) :environment/run-id (random-uuid)
   :environment/task-id (random-uuid)
   :environment/limits {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64}})

(defn- ^{:stratum 0} admitted? [result] (= 0 (:kubectl/exit result)))

(defn- ^{:stratum 0} forbidden? [result] (str/includes? (str (:kubectl/err result)) "(Forbidden)"))

(defn- ^{:stratum 0} installed?
  "Every install step applied: the steps stop at the first failure, so the grant last and applied."
  [install]
  (= [:step/grant-applied :outcome/applied] ((juxt :step/name :step/outcome) (peek (:install/steps install)))))

(defn- ^{:stratum 0} polled
  "`(poll)` until `done?` holds, at most 30 tries a second apart: policies and parameters load asynchronously."
  [done? poll]
  (loop [n 30]
    (let [r (poll)]
      (if (or (done? r) (zero? n)) r (do (Thread/sleep 1000) (recur (dec n)))))))

(defn- ^{:stratum 0} binding-shapes [own unmanaged]
  (let [stranger {:kind "ServiceAccount" :name "default" :namespace "miniforge-agent-environment"}]
    {"another role" (assoc own :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole" :name "system:basic-user"})
     "an unmanaged namespace" unmanaged
     "another account in the provider's namespace" (assoc own :subjects [stranger])
     "an account named provider elsewhere" (assoc-in own [:subjects 0 :namespace] (get-in own [:metadata :namespace]))
     "a second subject" (update own :subjects conj stranger)
     "a group" (assoc own :subjects [{:kind "Group" :apiGroup "rbac.authorization.k8s.io" :name "system:serviceaccounts"}])
     "a user named provider" (assoc own :subjects [(assoc stranger :kind "User" :apiGroup "rbac.authorization.k8s.io" :name "provider")])}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refused-by? [policy result & [fragment]]
  (let [err (str (:kubectl/err result))]
    (and (not (admitted? result)) (str/includes? err (str "ValidatingAdmissionPolicy '" policy "'")) (str/includes? err (str fragment)))))

(def ^{:stratum 1} admin (partial cluster-target/pinned-run kubernetes/kubectl-run kind-cluster))

(def ^{:stratum 1} runtime-classes
  "A sandbox stand-in whose own scheduling adds a selector and a toleration
   the settings also name, and another class."
  [{:apiVersion "node.k8s.io/v1" :kind "RuntimeClass" :metadata {:name sandbox-class} :handler "runc"
    :scheduling {:nodeSelector {"kubernetes.io/os" "linux"}
                 :tolerations [{:key "miniforge.ai/confinement" :operator "Equal" :value "sandbox" :effect "NoSchedule"}]}}
   {:apiVersion "node.k8s.io/v1" :kind "RuntimeClass" :metadata {:name other-class} :handler "runc"}])

(defn- ^{:stratum 1} settings []
  (assoc-in (:cluster/settings kind-cluster) [:kubernetes/runtimes :isolation/dedicated-kernel]
            {:runtime/class sandbox-class :runtime/node-selector {}
             :runtime/tolerations [{:key "miniforge.ai/confinement" :operator "Equal" :value "sandbox" :effect "NoSchedule"}
                                   {:key "miniforge.ai/confinement-pool" :operator "Equal" :value "agents" :effect "NoSchedule"}]}))

(defn- ^{:stratum 1} dry-run
  "Create `manifest` as the provider in a server dry run: admission runs, nothing is stored."
  [manifest]
  ((:as-provider *confined*) ["create" "-f" "-" "--dry-run=server" "-o" "name"] (json/generate-string manifest)))

(defn- ^{:stratum 1} probe-pod [isolation]
  (let [{:keys [settings env]} *confined*]
    (-> (manifests/pod-manifest settings (get-in settings [:kubernetes/runtimes isolation]) env (request isolation) (Instant/now))
        (assoc-in [:metadata :name] "confinement-probe"))))

(defn- ^{:stratum 1} check-pod
  "The provider's own pod for one check, named `pod`, in the dedicated-kernel environment."
  [pod]
  (let [{:keys [settings env]} *confined*]
    (manifests/check-pod-manifest settings (get-in settings [:kubernetes/runtimes :isolation/dedicated-kernel])
                                  (assoc env :target/isolation "dedicated-kernel") pod
                                  {:pod/image (:kubernetes/check-image settings) :pod/argv ["true"]} 30)))

(defn- ^{:stratum 1} probe-binding [namespace]
  (-> (manifests/pod-access-manifest {:target/namespace namespace :target/generation 1} (request :isolation/shared-kernel))
      (assoc-in [:metadata :name] "confinement-probe")))

(defn- ^{:stratum 1} pod-shapes
  "Each refused shape by name, with the rule that must refuse it."
  [dedicated shared]
  (let [on #(update %1 :spec merge %2)
        tolerating #(update-in dedicated [:spec :tolerations] conj %)
        toward-control-plane {:nodeSelectorTerms [{:matchExpressions [{:key control-plane :operator "Exists"}]}]}]
    {"no isolation label" [:level (update-in shared [:metadata :labels] dissoc "miniforge.ai/isolation")]
     "an isolation level the parameter does not name" [:level (assoc-in shared [:metadata :labels "miniforge.ai/isolation"] "microvm")]
     "no runtime class" [:class (update dedicated :spec dissoc :runtimeClassName)]
     "another runtime class" [:class (on dedicated {:runtimeClassName other-class})]
     "a runtime class where none is named" [:class (on shared {:runtimeClassName sandbox-class})]
     "another node selector" [:selector (on shared {:nodeSelector {control-plane ""}})]
     "an Exists toleration on a key" [:exact (tolerating {:key control-plane :operator "Exists" :effect "NoSchedule"})]
     "an Exists toleration on no key" [:exact (tolerating {:operator "Exists"})]
     "a NoExecute toleration" [:exact (tolerating {:key "miniforge.ai/confinement-pool" :operator "Equal" :value "agents" :effect "NoExecute"})]
     "an unbounded not-ready toleration" [:exact (on shared {:tolerations [{:key "node.kubernetes.io/not-ready" :operator "Exists" :effect "NoExecute"}]})]
     "an exact toleration not listed" [:listed (tolerating {:key control-plane :operator "Equal" :value "" :effect "NoSchedule"})]
     "a listed toleration missing" [:listed (update-in dedicated [:spec :tolerations] #(vec (butlast %)))]
     "a node name" [:placement (on dedicated {:nodeName "mf-ae-control-plane"})]
     "affinity" [:placement (on shared {:affinity {:nodeAffinity {:requiredDuringSchedulingIgnoredDuringExecution toward-control-plane}}})]
     "a spread constraint" [:placement (on shared {:topologySpreadConstraints [{:maxSkew 1 :topologyKey "kubernetes.io/hostname" :whenUnsatisfiable "DoNotSchedule"}]})]
     "another scheduler" [:placement (on shared {:schedulerName "other-scheduler"})]
     "a mounted token" [:account (on shared {:automountServiceAccountToken true})]
     "another service account" [:account (on shared {:serviceAccountName "confinement-other"})]
     "a grace period just over the bound" [:grace (on shared {:terminationGracePeriodSeconds (inc grace-bound)})]
     "a grace period of a day" [:grace (on shared {:terminationGracePeriodSeconds day-seconds})]
     "a gRPC readiness probe" [:container (assoc-in shared [:spec :containers 0 :readinessProbe] {:grpc {:port 9090}})]}))

(defn- ^{:stratum 1} provisioned [provider isolation]
  (let [target {:target/namespace (str "mf-env-confine-" (subs (str (random-uuid)) 0 8)) :target/generation 1}
        result (protocol/provision! provider target (request isolation))]
    {:target (assoc target :target/uid (:provision/uid result)) :outcomes (mapv :step/outcome (:provision/steps result))}))

(deftest ^{:stratum 1} test-the-providers-own-environments-pass-as-its-account
  (when kind-cluster
    (doseq [{:keys [target outcomes]} (:envs *confined*)]
      (testing (str "given " (:target/namespace target) " → every step applied, exec allowed")
        (is (= (repeat 5 :outcome/applied) outcomes))
        (is (= 0 (:exec/exit (protocol/exec! (:provider *confined*) target {:exec/argv ["true"] :exec/timeout-ms 30000}))))))))

(deftest ^{:stratum 1} test-pod-reads-reach-only-the-providers-namespaces
  (when kind-cluster
    (let [as-account (:as-provider *confined*)]
      (testing "given a namespace the provider did not make, or every namespace → forbidden"
        (is (forbidden? (as-account ["get" "pods" "-n" "kube-system" "-o" "name"] nil)))
        (is (forbidden? (as-account ["get" "pods" "-A" "-o" "name"] nil))))
      (testing "given its own namespace → listed"
        (is (admitted? (as-account ["get" "pods" "-n" (get-in *confined* [:env :target/namespace]) "-o" "name"] nil)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-refusal-checks-pass-for-the-providers-account
  (when kind-cluster
    (let [checked #(kubernetes/run-refusal-checks (:settings *confined*) (partial cluster-target/as-provider admin)
                                                  {:other-class other-class :other-principals {"another" %}})
          stranger (fn [run-settings args stdin]
                     (admin run-settings (into ["--as=system:serviceaccount:default:stranger"] args) stdin))]
      (testing "given the provider's access installed, and an account granted nothing → every refusal check passes"
        (let [results (checked stranger)]
          (is (= 11 (count results)))
          (is (= [] (remove #(= :check/passed (:check/outcome %)) results)))))
      (testing "given the administrator as the other principal → all is admitted, so no request is refused for its form"
        (let [{:check/keys [outcome detail]} (peek (vec (checked admin)))
              unlisted (into {} (for [place ["environment" "account" "cluster"] verb ["patch" "update"]]
                                  [["another" "rebind" place "unlisted" verb] :answer/unknown]))
              probed (apply dissoc (:wrong-answers detail) (keys unlisted))]
          (is (= :check/failed outcome))
          (testing "and a binding no probe names is unknown, as one to a role it may bind may exist"
            (is (= unlisted (select-keys (:wrong-answers detail) (keys unlisted)))))
          (is (< 100 (count probed)))
          (is (= #{:answer/admitted} (set (vals probed)))))))))

(defn- ^{:stratum 2} with-confined-provider
  "Around `f`: make the classes, install the access for `settings`, wait for
   its policies, provision one environment per isolation level as the
   provider. Then release them, install for the target's own settings and
   remove the classes."
  [f]
  (if-not kind-cluster
    (f)
    (let [own (:cluster/settings kind-cluster)
          as-admin #(admin own %1 %2)
          as-account #(cluster-target/as-provider admin own %1 %2)
          provider (kubernetes/create-provider (settings) (partial cluster-target/as-provider admin))]
      (try
        (is (every? #(admitted? (as-admin ["apply" "-f" "-"] (json/generate-string %))) runtime-classes))
        (is (installed? (kubernetes/install-access! (settings) admin)))
        (polled #(refused-by? binding-policy %) #(as-account ["create" "-f" "-" "--dry-run=server"] (json/generate-string (probe-binding "default"))))
        (let [envs (mapv #(provisioned provider %) [:isolation/shared-kernel :isolation/dedicated-kernel])
              env (:target (peek envs))]
          (try
            (binding [*confined* {:settings (settings) :as-provider as-account :envs envs :provider provider
                                  :env (assoc env :target/uid (:handle/namespace-uid (handle/parts (:target/uid env))))}]
              (f))
            (finally
              (doseq [{:keys [target]} envs]
                (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps (protocol/deprovision! provider target)))))))))
        (finally
          (is (installed? (kubernetes/install-access! own admin)) "left installed for the target's own settings")
          (as-admin ["delete" "runtimeclass" sandbox-class other-class "--ignore-not-found=true"] nil))))))

(deftest ^{:stratum 2} test-each-refused-pod-shape-is-refused-by-the-pod-policy
  (when kind-cluster
    (let [dedicated (probe-pod :isolation/dedicated-kernel)
          shared (probe-pod :isolation/shared-kernel)]
      (testing "given the provider's own pod at each isolation level, or with a grace period of 30 seconds → admitted"
        (is (admitted? (dry-run dedicated)))
        (is (admitted? (dry-run shared)))
        (is (admitted? (dry-run (assoc-in shared [:spec :terminationGracePeriodSeconds] grace-bound)))))
      (is (admitted? (admin (:cluster/settings kind-cluster) ["create" "serviceaccount" "confinement-other" "-n" (get-in *confined* [:env :target/namespace])] nil)))
      (doseq [[shape [rule pod]] (pod-shapes dedicated shared)]
        (testing (str "given " shape " → refused by its rule")
          (let [result (dry-run pod)]
            (is (refused-by? pod-policy result (pod-rules rule)) (str (:kubectl/err result)))))))))

(deftest ^{:stratum 2} test-each-refused-binding-is-refused-by-the-binding-policy
  (when kind-cluster
    (let [own (probe-binding (get-in *confined* [:env :target/namespace]))]
      (testing "given the provider's own binding in its namespace → admitted"
        (is (admitted? (dry-run own))))
      (doseq [[shape binding] (binding-shapes own (probe-binding "default"))]
        (testing (str "given " shape " → refused")
          (is (refused-by? binding-policy (dry-run binding))))))))

(deftest ^{:stratum 2} test-without-the-parameter-every-provider-pod-is-refused
  (when kind-cluster
    (let [own (probe-pod :isolation/shared-kernel)
          as-admin #(admin (:cluster/settings kind-cluster) % %2)]
      (is (admitted? (as-admin ["delete" "configmap" "miniforge-agent-environment-provider-placement"
                                "-n" "miniforge-agent-environment"] nil)))
      (testing "given the placement parameter deleted → the provider's own pod refused"
        (is (str/includes? (str (:kubectl/err (polled (complement admitted?) #(dry-run own)))) "no params found")))
      (testing "given the placement parameter deleted → an administrator's pod outside the provider's namespaces admitted"
        (is (admitted? (as-admin ["create" "-f" "-" "--dry-run=server" "-o" "name"] (json/generate-string unmanaged-pod)))))
      (testing "given it installed again → admitted"
        (is (installed? (kubernetes/install-access! (:settings *confined*) admin)))
        (is (admitted? (polled admitted? #(dry-run own))))))))

(deftest ^{:stratum 2} test-only-the-provider-may-label-a-pod-as-a-readiness-check
  (when kind-cluster
    (let [as-admin #(admin (:cluster/settings kind-cluster) %1 %2)
          namespace (get-in *confined* [:env :target/namespace])
          labelled (check-pod "confinement-check")
          unlabelled (update-in (check-pod "confinement-unlabelled") [:metadata :labels] dissoc manifests/check-label)
          created-by #(as-admin (into %1 ["create" "-f" "-" "--dry-run=server" "-o" "name"]) (json/generate-string %2))]
      (testing "given the provider's own check pod → admitted by every policy"
        (is (admitted? (dry-run labelled))))
      (testing "given that pod from an administrator, or from a controller's template → refused"
        (is (refused-by? check-policy (created-by [] labelled)))
        (is (refused-by? check-policy (created-by [(str "--as=" controller-account)] labelled))))
      (testing "given the label added to a pod the provider did not label → refused"
        (is (admitted? (as-admin ["create" "-f" "-" "-o" "name"] (json/generate-string unlabelled))))
        (is (refused-by? check-policy (as-admin ["label" "pod" "confinement-unlabelled" "-n" namespace
                                                 (str manifests/check-label "=true")] nil))))
      (testing "given a pod the provider labelled → another account may still update it"
        (is (admitted? ((:as-provider *confined*) ["create" "-f" "-" "-o" "name"] (json/generate-string labelled))))
        (is (admitted? (as-admin ["annotate" "pod" "confinement-check" "-n" namespace "miniforge.ai/note=kept"] nil)))))))

(deftest ^{:stratum 2} test-no-other-controller-adopts-the-providers-pods
  (when kind-cluster
    (let [as-admin #(admin (:cluster/settings kind-cluster) %1 %2)
          {:keys [settings env]} *confined*
          namespace (:target/namespace env)
          level {"miniforge.ai/isolation" "dedicated-kernel"}
          image (:kubernetes/image settings)
          adopter {:apiVersion "apps/v1"
                   :kind "ReplicaSet"
                   :metadata {:name "confinement-adopter"
                              :namespace namespace}
                   :spec {:replicas 0
                          :selector {:matchLabels level}
                          :template {:metadata {:labels level}
                                     :spec {:containers [{:name "c"
                                                          :image image}]}}}}
          control {:apiVersion "v1"
                   :kind "Pod"
                   :metadata {:name "confinement-adoptable"
                              :namespace namespace
                              :labels level
                              :ownerReferences [(dissoc (manifests/namespace-owner namespace (:target/uid env)) :controller)]}
                   :spec {:securityContext manifests/pod-security
                          :terminationGracePeriodSeconds 1
                          :containers [{:name "c"
                                        :image image
                                        :command ["sleep" "3600"]
                                        :securityContext manifests/container-security}]}}
          created #(admitted? (as-admin ["create" "-f" "-" "-o" "name"] (json/generate-string %)))
          labelled #(:items (json/parse-string (str (:kubectl/out (as-admin ["get" "pods" "-n" namespace "-l" "miniforge.ai/isolation=dedicated-kernel"
                                                                             "-o" "json"] nil)))
                                               true))
          owners #(into {} (map (juxt (comp :name :metadata) (comp :ownerReferences :metadata))) (labelled))
          adopted? #(let [refs (get % "confinement-adoptable" ::gone)]
                      (or (= ::gone refs) (some (fn [ref] (= "ReplicaSet" (:kind ref))) refs)))]
      (is (admitted? ((:as-provider *confined*) ["create" "-f" "-" "-o" "name"] (json/generate-string (check-pod "confinement-adoptee")))))
      (is (created control))
      (let [before (owners)]
        (try
          (is (created adopter))
          (testing "given a ReplicaSet of 0 replicas selecting the isolation label → it adopts a pod its Namespace only owns"
            (is (adopted? (polled adopted? owners))))
          (testing "given that ReplicaSet → the workload pod and a check pod kept, each with its Namespace as controller"
            (let [after (owners)
                  kept (dissoc before "confinement-adoptable")]
              (is (contains? kept "confinement-adoptee"))
              (is (<= 2 (count kept)) "the workload pod too")
              (is (= kept (select-keys after (keys kept))))
              (is (every? #(= [["Namespace" true]] (mapv (juxt :kind :controller) %)) (vals kept)))))
          (finally
            (as-admin ["delete" "replicaset" "confinement-adopter" "-n" namespace "--ignore-not-found=true"] nil)
            (as-admin ["delete" "pod" "confinement-adoptee" "confinement-adoptable" "-n" namespace "--ignore-not-found=true"] nil)))))))

(use-fixtures :once with-confined-provider)
