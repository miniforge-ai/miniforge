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
(ns ai.miniforge.agent-environment-kubernetes.manifests-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-13T00:00:00Z"))

(def ^{:stratum 0} kata-runtime {:runtime/class fx/kata :runtime/node-selector fx/kata-nodes})

(def ^{:stratum 0} default-runtime {:runtime/class nil :runtime/node-selector {}})

(deftest ^{:stratum 0} test-namespace-is-labelled-with-its-owner-and-generation
  (let [labels (get-in (manifests/namespace-manifest fx/placed fx/request fx/stale-profile) [:metadata :labels])]
    (is (= manifests/managed-by (get labels "app.kubernetes.io/managed-by")))
    (is (= "1" (get labels "miniforge.ai/lease-generation")))
    (is (= (str (:environment/tenant-id fx/request)) (get labels "miniforge.ai/tenant-id")))
    (is (= "restricted" (get labels "pod-security.kubernetes.io/enforce")))
    (is (= "latest" (get labels "pod-security.kubernetes.io/enforce-version")))))

(deftest ^{:stratum 0} test-namespace-records-its-profile-hash-when-it-has-one
  (is (= {"miniforge.ai/profile-hash" fx/stale-profile} (get-in (manifests/namespace-manifest fx/placed fx/request fx/stale-profile) [:metadata :annotations])))
  (is (not (contains? (:metadata (manifests/namespace-manifest fx/placed fx/request nil)) :annotations))))

(deftest ^{:stratum 0} test-pod-access-binds-the-pod-role-to-the-providers-own-account
  (let [binding (manifests/pod-access-manifest fx/placed fx/request)]
    (testing "given an environment → a RoleBinding in its namespace, labelled as the provider's"
      (is (= "RoleBinding" (:kind binding)))
      (is (= (:target/namespace fx/placed) (get-in binding [:metadata :namespace])))
      (is (= manifests/managed-by (get-in binding [:metadata :labels "app.kubernetes.io/managed-by"]))))
    (testing "the role and the one subject the admission policy allows"
      (is (= {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole" :name "miniforge-agent-environment-provider-pods"}
             (:roleRef binding)))
      (is (= [{:kind "ServiceAccount" :name "provider" :namespace "miniforge-agent-environment"}] (:subjects binding))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-pod-names-the-runtime-class-it-requires
  (let [spec (:spec (manifests/pod-manifest (fx/settings) kata-runtime fx/placed fx/request now))]
    (testing "given a dedicated-kernel runtime → its RuntimeClass and nodes, never the node default"
      (is (= fx/kata (:runtimeClassName spec)))
      (is (= fx/kata-nodes (:nodeSelector spec))))
    (testing "given any pod → no token, no host paths, non-root, no privilege escalation"
      (is (false? (:automountServiceAccountToken spec)))
      (is (every? :emptyDir (:volumes spec)))
      (is (true? (get-in spec [:securityContext :runAsNonRoot])))
      (is (false? (get-in spec [:containers 0 :securityContext :allowPrivilegeEscalation]))))
    (is (= {:cpu "500m" :memory "512Mi" :ephemeral-storage "1024Mi"} (get-in spec [:containers 0 :resources :limits])))))

(deftest ^{:stratum 1} test-every-mount-is-a-declared-scratch-volume
  (let [spec (:spec (manifests/pod-manifest (fx/settings) default-runtime fx/placed fx/request now))
        declared (set (map :name (:volumes spec)))
        container (get-in spec [:containers 0])
        mounted (set (map :mountPath (:volumeMounts container)))]
    (is (every? (comp declared :name) (:volumeMounts container)))
    (is (contains? mounted (:workingDir container)))
    (is (= declared (set (map :name (:volumeMounts container)))))))

(deftest ^{:stratum 1} test-the-pod-name-is-bound-to-the-namespace-uid
  (is (= fx/pod (get-in (manifests/pod-manifest (fx/settings) default-runtime fx/placed fx/request now) [:metadata :name]))))

(deftest ^{:stratum 1} test-the-pod-is-owned-by-the-namespace-uid-it-was-made-for
  (let [owner {:apiVersion "v1"
               :kind "Namespace"
               :name (:target/namespace fx/placed)
               :uid (:target/uid fx/placed)
               :controller true}
        spec {:pod/image "i"
              :pod/argv ["a"]}
        check-pod (manifests/check-pod-manifest (fx/settings) default-runtime fx/placed "check-x" spec 1)]
    (testing "the workload pod and a check pod each name their namespace as controller, so no other controller adopts them"
      (is (= [[owner] [owner]]
             [(get-in (manifests/pod-manifest (fx/settings) default-runtime fx/placed fx/request now) [:metadata :ownerReferences])
              (get-in check-pod [:metadata :ownerReferences])])))))

(deftest ^{:stratum 1} test-node-default-runtime-omits-the-runtime-class
  (let [spec (:spec (manifests/pod-manifest (fx/settings) default-runtime fx/placed fx/request now))]
    (is (not (contains? spec :runtimeClassName)))
    (is (not (contains? spec :nodeSelector)))))

(deftest ^{:stratum 1} test-pod-tolerates-only-the-runtime-specified-taint
  (let [tolerations [fx/workload-pool-toleration]
        runtime (assoc kata-runtime :runtime/tolerations tolerations)
        spec (:spec (manifests/pod-manifest (fx/settings) runtime fx/placed fx/request now))]
    (is (= tolerations (:tolerations spec)))
    (is (not (contains? (manifests/placement kata-runtime) :tolerations)))))

(deftest ^{:stratum 1} test-each-declared-service-is-a-probed-container-with-its-own-tmp
  (let [spec (:spec (manifests/pod-manifest (assoc (fx/settings) :kubernetes/services fx/services) default-runtime fx/placed fx/request now))
        [workload db cache] (:containers spec)
        tmp-of #(set (map :name (:volumeMounts %)))]
    (testing "given two services → the workload first, then each service by name"
      (is (= ["workload" "db" "cache"] (mapv :name (:containers spec)))))
    (testing "given a command probe and a TCP probe → each container's readiness probe, on the settings' timing"
      (is (= (get-in fx/services [0 :service/ready :probe/exec]) (get-in db [:readinessProbe :exec :command])))
      (is (= (get-in fx/services [1 :service/ready :probe/tcp-port]) (get-in cache [:readinessProbe :tcpSocket :port])))
      (is (= (:kubernetes/probe-period-seconds (fx/settings)) (get-in cache [:readinessProbe :periodSeconds])))
      (is (= (:kubernetes/probe-timeout-seconds (fx/settings)) (get-in cache [:readinessProbe :timeoutSeconds]))))
    (testing "given a command and environment variables → both, the variables in name order"
      (is (= (get-in fx/services [0 :service/command]) (:command db)))
      (is (= [{:name "A_USER" :value "agent"} {:name "Z_MODE" :value "test"}] (:env db)))
      (is (not (contains? cache :command))))
    (testing "given any service → hardened as the workload, with a /tmp no other container mounts"
      (is (= (:securityContext workload) (:securityContext db)))
      (is (= ["FallbackToLogsOnError"] (distinct (map :terminationMessagePolicy [workload db cache]))))
      (is (= #{"tmp-db"} (tmp-of db)))
      (is (= #{"tmp-cache"} (tmp-of cache)))
      (is (not-any? #{"tmp-db" "tmp-cache"} (tmp-of workload)))
      (is (every? :emptyDir (:volumes spec)))
      (is (= {:cpu "100m" :memory "128Mi" :ephemeral-storage "64Mi"} (get-in cache [:resources :limits]))))))

(deftest ^{:stratum 1} test-a-check-pod-carries-only-what-the-provider-and-admission-need
  (let [placed (assoc fx/placed :target/isolation "dedicated-kernel")
        spec {:pod/image "registry.example/probe@sha256:0" :pod/argv ["probe"]}
        pod (manifests/check-pod-manifest (fx/settings) kata-runtime placed "check-x" spec 16)
        container (get-in pod [:spec :containers 0])
        limits (manifests/quantities (:kubernetes/check-limits (fx/settings)))]
    (testing "labelled with its isolation level and as a readiness check only, never with the workload's or provider's labels"
      (is (= {"miniforge.ai/isolation" "dedicated-kernel"
              manifests/check-label "true"}
             (get-in pod [:metadata :labels]))))
    (testing "named as given, owned by its namespace's UID, ended by its deadline, placed for its isolation level"
      (is (= ["check-x" fx/namespace-name [fx/uid] 16 fx/kata fx/kata-nodes "Never"]
             [(get-in pod [:metadata :name]) (get-in pod [:metadata :namespace]) (mapv :uid (get-in pod [:metadata :ownerReferences]))
              (get-in pod [:spec :activeDeadlineSeconds]) (get-in pod [:spec :runtimeClassName]) (get-in pod [:spec :nodeSelector])
              (get-in pod [:spec :restartPolicy])])))
    (testing "the spec's image and argv, non-root on a read-only root with only an emptyDir /tmp, no token, fixed limits"
      (is (= [(:pod/image spec) (:pod/argv spec) manifests/container-security manifests/pod-security false false]
             [(:image container) (:command container) (:securityContext container) (get-in pod [:spec :securityContext])
              (get-in pod [:spec :automountServiceAccountToken]) (get-in pod [:spec :enableServiceLinks])]))
      (is (= [[{:name "tmp" :emptyDir {}}] [{:name "tmp" :mountPath "/tmp"}]]
             [(get-in pod [:spec :volumes]) (:volumeMounts container)]))
      (is (= {:requests limits :limits limits} (:resources container))))
    (testing "a readiness gate nothing sets, so it is never a ready endpoint"
      (is (= [{:conditionType manifests/check-readiness-gate}] (get-in pod [:spec :readinessGates]))))))

(deftest ^{:stratum 1} test-a-keyed-workload-stops-at-its-lease-end
  (let [keyed (assoc fx/request :environment/isolation :isolation/shared-kernel :environment/namespace-key? true
                     :environment/expires-at (.plusMillis now 3599999))
        deadline #(get-in (manifests/pod-manifest (fx/settings) default-runtime fx/placed % now) [:spec :activeDeadlineSeconds])]
    (testing "given a lease ending 3599.999 seconds from now → 3599 whole seconds, rounded down"
      (is (= 3599 (deadline keyed))))
    (testing "given the same end as a Date → the same deadline"
      (is (= 3599 (deadline (update keyed :environment/expires-at #(Date/from %))))))
    (testing "given an ordinary request → no deadline"
      (is (nil? (deadline fx/request))))))
