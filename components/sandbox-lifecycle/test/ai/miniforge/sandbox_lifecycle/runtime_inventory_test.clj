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
(ns ai.miniforge.sandbox-lifecycle.runtime-inventory-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.runtime-inventory :as inventory]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} limits [cpu memory storage]
  {:limits/cpu-millicores cpu :limits/memory-mib memory :limits/ephemeral-storage-mib storage})

(defn- ^{:stratum 0} spec [name]
  (let [budget (if (= "workload" name)
                 {"cpu" "800m" "memory" "1856Mi" "ephemeral-storage" "3968Mi"}
                 {"cpu" "100m" "memory" "96Mi" "ephemeral-storage" "64Mi"})]
    {"name" name "resources" {"limits" budget "requests" budget}}))

(defn- ^{:stratum 0} status [name id]
  {"name" name "ready" true "state" {"running" {}} "containerID" (str "containerd://" id)})

(defn- ^{:stratum 0} runtime [pod-name pod ns-name name id]
  (let [workload? (= "workload" name)
        resources {"memory" {"limit" (* 1024 1024 (if workload? 1856 96))}
                   "cpu" {"quota" (if workload? 80000 10000) "period" 100000}}]
    {"status" {"id" id "metadata" {"name" name}
               "state" "CONTAINER_RUNNING"
               "labels" {"io.kubernetes.pod.name" pod-name
                         "io.kubernetes.pod.uid" (str pod)
                         "io.kubernetes.pod.namespace" ns-name}}
     "info" {"runtimeSpec" {"linux" {"resources" resources}}}}))

(defn- ^{:stratum 0} labels [tenant run env]
  {"app.kubernetes.io/managed-by" "miniforge-agent-environment"
   "miniforge.ai/tenant-id" (str tenant) "miniforge.ai/task-id" (str env)
   "miniforge.ai/run-id" (str run) "miniforge.ai/lease-generation" "1"
   "miniforge.ai/isolation" "shared-kernel"})

(defn- ^{:stratum 0} restricted [capture]
  (let [policy {"runAsNonRoot" true "runAsUser" 65534 "runAsGroup" 65534 "fsGroup" 65534
                "seccompProfile" {"type" "RuntimeDefault"}}
        container {"allowPrivilegeEscalation" false "readOnlyRootFilesystem" true "capabilities" {"drop" ["ALL"]}}
        process {"user" {"uid" 65534 "gid" 65534 "additionalGids" [65534]}
                 "noNewPrivileges" true "capabilities" {}}
        secure {"process" process "root" {"readonly" true}}]
    (-> capture
        (update-in [:namespace "metadata" "labels"] assoc "pod-security.kubernetes.io/enforce" "restricted"
                   "pod-security.kubernetes.io/enforce-version" "latest")
        (update-in [:pod "spec"] assoc "securityContext" policy "automountServiceAccountToken" false "enableServiceLinks" false)
        (update-in [:pod "spec" "containers"] (partial mapv #(assoc % "securityContext" container)))
        (update :runtime (partial mapv #(update-in % ["info" "runtimeSpec"] merge secure))))))

(defn- ^{:stratum 0} check-container! [ok? capture i]
  (doseq [[path v] [[["privileged"] true] [["readOnlyRootFilesystem"] false] [["allowPrivilegeEscalation"] true]
                    [["capabilities" "add"] ["NET_ADMIN"]] [["runAsUser"] 0]]]
    (is (false? (ok? (assoc-in capture (into [:pod "spec" "containers" i "securityContext"] path) v))) (str path)))
  (doseq [[path v] [[["root" "readonly"] false] [["process" "user" "uid"] 0] [["process" "user" "gid"] 0]
                    [["process" "user" "additionalGids"] [0]] [["process" "noNewPrivileges"] false]
                    [["process" "capabilities"] nil] [["process" "capabilities" "effective"] nil]
                    [["process" "user" "additionalGids"] false] [["process" "capabilities" "future"] []]
                    [["process" "capabilities" "effective"] ["CAP_NET_RAW"]]
                    [["process" "capabilities" "ambient"] ["CAP_CHOWN"]]]]
    (is (false? (ok? (assoc-in capture (into [:runtime i "info" "runtimeSpec"] path) v))) (str path))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} example []
  (let [cluster (str (random-uuid))
        namespace-uid (str (random-uuid))
        scope {:target (random-uuid) :operation (random-uuid) :challenge (random-uuid)
               :tenant (random-uuid) :run (random-uuid) :environment (random-uuid)
               :generation 1 :uid (str cluster "/" namespace-uid) :pod (random-uuid)}
        ns-name "mf-env-test"
        profile (apply str (repeat 64 "d"))
        pod-name (str "workload-" namespace-uid)
        labels (labels (:tenant scope) (:run scope) (:environment scope))
        ids (mapv #(apply str (repeat 64 %)) ["a" "b" "c"])
        roles ["workload" "api" "db"]
        service (limits 100 96 64)
        owner {"kind" "Namespace" "name" ns-name "uid" namespace-uid "apiVersion" "v1" "controller" true}
        pod {"metadata" {"name" pod-name
                         "namespace" ns-name "uid" (str (:pod scope)) "labels" labels "ownerReferences" [owner]}
             "spec" {"nodeName" "target-a" "containers" (mapv spec roles)}
             "status" {"phase" "Running" "containerStatuses" (mapv status roles ids)}}]
    [{:node "target-a" :profile profile
      :budget {:scope scope :limits {:workload (limits 800 1856 3968) :db service :api service}
               :total (limits 1000 2048 4096)}}
     {:target (:target scope) :operation (:operation scope) :challenge (:challenge scope)
      :cluster-uid cluster :namespace {"metadata" {"uid" namespace-uid "name" ns-name "labels" labels
                                                   "annotations" {"miniforge.ai/profile-hash" profile}}
                                       "status" {"phase" "Active"}}
      :node "target-a" :pod pod :runtime (mapv (partial runtime pod-name (:pod scope) ns-name) roles ids)}]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reject-inconsistent-namespace-and-pod-observations
  (let [[expected capture] (example)
        ok? (fn [value] (inventory/matches? expected value))]
    (doseq [[path v] [[[:cluster-uid] (str (random-uuid))]
                      [[:node] "other"]
                      [[:challenge] (random-uuid)]
                      [[:pod "metadata" "ownerReferences" 0 "controller"] false]
                      [[:namespace "metadata" "annotations" "miniforge.ai/profile-hash"] (apply str (repeat 64 "f"))]
                      [[:namespace "metadata" "annotations"] {}]
                      [[:pod "metadata" "annotations"] ["bad"]]
                      [[:namespace "metadata" "annotations" "miniforge.ai/placement-id"] (apply str (repeat 64 "f"))]
                      [[:pod "metadata" "annotations" "miniforge.ai/placement-id"] (apply str (repeat 64 "f"))]
                      [[:runtime 0 "status" "labels" "io.kubernetes.pod.name"] "wrong"]
                      [[:pod "spec" "containers" 0 "resources" "limits" "cpu"] "0.8"]
                      [[:pod "spec" "containers" 2 "resources" "limits" "memory"] "96MiB"]
                      [[:namespace "metadata" "uid"] (str (random-uuid))]
                      [[:namespace "metadata" "labels" "miniforge.ai/run-id"] (str (random-uuid))]
                      [[:pod "metadata" "uid"] (str (random-uuid))]
                      [[:pod "metadata" "deletionTimestamp"] "now"]
                      [[:pod "spec" "initContainers"] [{"name" "sidecar"}]]
                      [[:namespace "status" "phase"] "Terminating"]
                      [[:pod "spec" "ephemeralContainers"] [{"name" "debug"}]]]]
      (is (false? (ok? (assoc-in capture path v))) (str path)))))

(deftest ^{:stratum 2} test-check-all-three-running-containers
  (let [[expected capture] (example)
        ok? (fn [value] (inventory/matches? expected value))]
    (doseq [[path v] [[[:pod "spec" "containers" 1 "resources" "requests" "cpu"] "5"]
                      [[:pod "status" "containerStatuses" 1 "ready"] false]
                      [[:pod "status" "containerStatuses" 2 "name"] "api"]
                      [[:runtime 1 "status" "metadata" "name"] "db"]
                      [[:runtime 1 "status" "labels" "io.kubernetes.pod.uid"] (str (random-uuid))]
                      [[:runtime 2 "info" "runtimeSpec" "linux" "resources" "cpu" "quota"] -1]
                      [[:runtime 2 "info" "runtimeSpec" "linux" "resources" "memory" "limit"] 10]
                      [[:runtime 2] (first (:runtime capture))]]]
      (is (false? (ok? (assoc-in capture path v))) (str path)))
    (is (false? (ok? (update capture :runtime pop))))
    (is (false? (ok? (update capture :runtime conj (first (:runtime capture))))))
    (doseq [bad [nil {} (sorted-map "x" 1) (dissoc capture :pod) (assoc capture :other true)]]
      (is (false? (ok? bad))))
    (is (true? (ok? capture)))
    (is (true? (ok? (update capture :runtime #(vec (reverse %))))))))

(deftest ^{:stratum 2} test-reject-changed-process-controls
  (let [[expected original] (example)
        capture (restricted original)
        ok? (partial inventory/processes-match? expected)]
    (is (false? (ok? original)))
    (doseq [bad [nil {} (sorted-map "x" 0) (dissoc capture :runtime)
                 (update capture :runtime pop) (update capture :runtime conj (first (:runtime capture)))
                 (assoc-in capture [:runtime 0 "status" "id"] (get-in capture [:runtime 1 "status" "id"]))]]
      (is (false? (ok? bad))))
    (doseq [[path value] [[[:challenge] (random-uuid)]
                          [[:namespace "metadata" "labels" "pod-security.kubernetes.io/enforce"] "baseline"]
                          [[:namespace "metadata" "labels" "pod-security.kubernetes.io/enforce-version"] "v1.21"]
                          [[:pod "spec" "securityContext" "runAsUser"] 0]
                          [[:pod "spec" "securityContext" "seccompProfile" "type"] "Unconfined"]
                          [[:pod "spec" "automountServiceAccountToken"] true]
                          [[:pod "spec" "enableServiceLinks"] true]]]
      (is (false? (ok? (assoc-in capture path value))) (str path)))
    (doseq [flag ["hostPID" "hostIPC" "hostNetwork" "shareProcessNamespace"]]
      (is (false? (ok? (assoc-in capture [:pod "spec" flag] true))) flag))
    (doseq [i (range 3)] (check-container! ok? capture i))
    (is (true? (ok? (assoc-in capture [:runtime 2 "info" "runtimeSpec" "process" "capabilities"] {"effective" []}))))
    (is (true? (ok? capture)))
    (is (true? (ok? (update capture :runtime #(vec (reverse %))))))))

(comment (test-reject-changed-process-controls))
