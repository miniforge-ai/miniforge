;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-identity-test
  (:require [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.capsule-identity :as capsule]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} placement
  {:cluster-uid "cluster-id" :namespace "tasks" :namespace-uid "namespace-id"})

(defn- ^{:stratum 0} resource [api kind name uid namespace]
  {"apiVersion" api "kind" kind
   "metadata" (cond-> {"name" name "uid" uid "resourceVersion" "17"}
                namespace (assoc "namespace" namespace))})

(defn- ^{:stratum 0} controller []
  {:issuer "workflow" :custody (signing/memory-custody)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario [runtime]
  (let [signer (controller)
        {:keys [subject] :as run} (fixture/signed-run signer runtime)
        attempt (assoc (select-keys subject [:workflow/id :workflow/identity-digest])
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

(deftest ^{:stratum 2} test-only-a-signed-capsule-matches-the-pinned-run-attempt-and-placement
  (let [{:keys [host receipt live]} (scenario :k8s)
        signed (capsule/issue host receipt live)
        matches? #(capsule/matches? host % live)]
    (is (uuid? (:capsule/id signed)))
    (is (not (contains? signed :workdir)))
    (is (matches? signed))
    (is (capsule/matches? host signed (assoc-in live [:pod "metadata" "resourceVersion"] "22")))
    (doseq [bad [nil receipt (:environment-id receipt) (dissoc signed :record/binding)
                 (assoc signed :pod-uid "other") (assoc signed :admin true)
                 (assoc-in signed [:record/binding :binding/signature] "invalid")]]
      (is (false? (matches? bad))))
    (doseq [other [(assoc host :controller (controller))
                   (assoc-in host [:subject :workflow/id] (random-uuid))
                   (assoc-in host [:attempt :workflow/attempt-id] (random-uuid))
                   (update-in host [:attempt :authority/fence-generation] inc)
                   (assoc-in host [:reservation :capsule/id] (random-uuid))
                   (update-in host [:reservation :capsule/generation] inc)]]
      (is (false? (capsule/matches? other signed live))))))

(deftest ^{:stratum 2} test-replacement-or-ambiguous-ownership-refuses-both-issuance-and-reuse
  (let [{:keys [host receipt live]} (scenario :k8s)
        signed (capsule/issue host receipt live)
        owners [:pod "metadata" "ownerReferences"]]
    (doseq [bad (concat (for [kind (keys live)] (assoc-in live [kind "metadata" "uid"] "replacement"))
                        [(assoc-in live owners [])
                         (update-in live owners #(conj % (first %)))
                         (assoc-in live [:pod "metadata" "namespace"] "foreign")
                         (assoc-in live [:job "kind"] "Deployment")])]
      (is (nil? (capsule/issue host receipt bad)))
      (is (false? (capsule/matches? host signed bad))))
    (doseq [key [:capsule/id :capsule/generation :job-uid :pod-uid]]
      (is (nil? (capsule/issue host (update receipt :metadata dissoc key) live))))
    (is (nil? (capsule/issue host (update-in receipt [:metadata :capsule/generation] inc) live)))
    (is (nil? (capsule/issue host (assoc receipt :environment-id "unrelated") live))))
  (let [{:keys [host receipt live]} (scenario :vm)]
    (is (nil? (capsule/issue host receipt live)))))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.capsule-identity-test))
