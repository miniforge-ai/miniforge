;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-fixtures
  (:require [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.capsule-identity :as capsule]
            [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} placement
  {:cluster-uid "cluster-id" :namespace "tasks" :namespace-uid "namespace-id"})

(defn- ^{:stratum 0} resource [api kind name uid namespace]
  {"apiVersion" api "kind" kind
   "metadata" (cond-> {"name" name "uid" uid "resourceVersion" "17"}
                namespace (assoc "namespace" namespace))})

(defn ^{:stratum 0} controller []
  {:issuer "workflow" :custody (signing/memory-custody)})

(defn ^{:stratum 0} exited-pod [pod container-id]
  (let [exit {"name" "task" "state" {"terminated" {"exitCode" 137 "containerID" container-id}}}]
    (assoc pod "spec" {"restartPolicy" "Never" "containers" [{"name" "task"}]}
               "status" {"phase" "Failed" "containerStatuses" [exit]})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acquired [signer {:keys [subject] :as run}]
  (let [attempt (assoc (select-keys subject [:workflow/id :workflow/identity-digest])
                       :workflow/attempt-id (random-uuid) :authority/fence-generation 2)
        task (random-uuid)
        reservation (capsule/reserve placement task 4)
        ns-name (:namespace placement)
        job (resource "batch/v1" "Job" "task" "original" ns-name)
        pod (resource "v1" "Pod" "worker" "worker-id" ns-name)
        owner (merge (select-keys job ["apiVersion" "kind"]) {"controller" true}
                     (select-keys (get job "metadata") ["name" "uid"]))]
    {:host (assoc run :controller signer :attempt attempt :reservation reservation)
     :live {:cluster (resource "v1" "Namespace" "kube-system" (:cluster-uid placement) nil)
            :namespace (resource "v1" "Namespace" ns-name (:namespace-uid placement) nil)
            :job job :pod (assoc-in pod ["metadata" "ownerReferences"] [owner])}
     :receipt {:environment-id "task" :executor-type :kubernetes :task-id task :workdir "private"
               :metadata {:capsule/id (:capsule/id reservation) :capsule/generation (:capsule/generation reservation)
                          :namespace ns-name :job-name "task" :job-uid "original" :pod-name "worker"
                          :pod-uid "worker-id" :job-creation-resource-version "1" :pod-observed-resource-version "3"}}}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scenario [runtime]
  (let [signer (controller)]
    (acquired signer (fixture/signed-run signer runtime))))

(comment ::signed-workflow-and-provider-reads)
