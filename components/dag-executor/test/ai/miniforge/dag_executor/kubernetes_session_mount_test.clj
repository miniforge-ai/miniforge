;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.kubernetes-session-mount-test
  "A Kubernetes capsule mounts its session files read-only, runs as uid 1000
   on a read-only root, and has writable /workspace, /tmp and HOME. The Pod
   spec is checked as data; no cluster is used."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token :as task-token]
   [clojure.test :refer [deftest is testing]]
   [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pod-spec []
  (get-in (kubernetes/build-job-spec "job-1" "capsules" "docker.io/library/alpine@sha256:1" "/workspace"
                                     {"HOME" "/root" "A" "1"} {:resources/timeout-seconds 60} "task-1")
          [:spec :template]))

(defn- ^{:stratum 0} container [spec container-name]
  (some #(when (= container-name (:name %)) %) (get-in spec [:spec :containers])))

(defn- ^{:stratum 0} mounts [c]
  (into {} (map (juxt :mountPath identity)) (:volumeMounts c)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-pod-runs-as-uid-1000-on-a-read-only-root
  (let [spec (pod-spec)
        task (container spec "task")
        writer (container spec "session-writer")]
    (testing "given the pod → uid and gid 1000, not root"
      (is (= {:runAsUser 1000 :runAsGroup 1000 :fsGroup 1000 :runAsNonRoot true}
             (get-in spec [:spec :securityContext]))))
    (testing "given each container → a read-only root, no escalation, no capabilities"
      (doseq [c [task writer]]
        (is (= {:runAsNonRoot true :readOnlyRootFilesystem true :allowPrivilegeEscalation false
                :capabilities {:drop ["ALL"]}}
               (:securityContext c)))))
    (testing "given the task container → writable /workspace, /tmp and HOME, the session mount read-only"
      (is (= {"/workspace" nil "/tmp" nil capsule-paths/home nil capsule-paths/session-mount true}
             (update-vals (mounts task) :readOnly)))
      (is (= [{:name "HOME" :value capsule-paths/home}]
             (filter #(= "HOME" (:name %)) (:env task))) "the caller's HOME is replaced")
      (is (some #{{:name "A" :value "1"}} (:env task))))
    (testing "given the root-owned workdir volume → the workdir alone is safe for git"
      (is (= #{{:name "GIT_CONFIG_COUNT" :value "1"} {:name "GIT_CONFIG_KEY_0" :value "safe.directory"}
               {:name "GIT_CONFIG_VALUE_0" :value "/workspace"}}
             (set (filter #(re-find #"^GIT_CONFIG" (:name %)) (:env task))))))
    (testing "given the writer → only the session volume, writable"
      (is (= {capsule-paths/session-mount nil} (update-vals (mounts writer) :readOnly))))
    (testing "given the volumes → all emptyDir, and no service account token reaches the pod"
      (is (= #{"workspace" "tmp" "home" "session"}
             (set (map :name (filter :emptyDir (get-in spec [:spec :volumes]))))))
      (is (task-token/mount-disabled? (walk/stringify-keys (:spec spec)))))
    (testing "given kubectl exec and cp → they reach the task container"
      (is (= "task" (get-in spec [:metadata :annotations "kubectl.kubernetes.io/default-container"]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.kubernetes-session-mount-test)
  :leave-this-here)
