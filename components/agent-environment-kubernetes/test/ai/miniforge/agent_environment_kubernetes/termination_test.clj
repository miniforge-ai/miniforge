;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment-kubernetes.termination-test
  (:require [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
            [ai.miniforge.agent-environment-kubernetes.handle :as handle]
            [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
            [ai.miniforge.agent-environment.interface :as env]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pod-uid "original-pod-uid")

(def ^{:stratum 0} revision "terminal-resource-version")

(defn- ^{:stratum 0} exited [name]
  {:name name :ready false :state {:terminated {:exitCode 137 :containerID (str "containerd://" name)}}})

(defn- ^{:stratum 0} observe [environment namespace-answer pod-answer]
  (let [calls (atom [])
        answers [[["config" "view"] (fx/result 0 fx/server)]
                 [["get" "namespace"] namespace-answer]
                 [["get" "pod"] pod-answer]]
        provider (kubernetes/create-provider (fx/settings) (fx/provider-runner calls answers))
        result (kubernetes/observe-workload-termination! provider environment)]
    (is (every? #(contains? #{"get" "config"} (first (:args %))) @calls))
    result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} environment []
  (let [uid (handle/environment-uid fx/cluster-uid fx/uid)
        request (assoc fx/request :environment/contract-version env/contract-version
                                  :environment/principal-id (random-uuid)
                                  :environment/expires-at (java.time.Instant/now)
                                  :environment/template-hash (format "%064x" 1)
                                  :environment/policy-hash (format "%064x" 2))]
    {:environment/uid uid :environment/namespace fx/namespace-name
     :environment/workload-uid pod-uid :environment/request request
     :environment/lease {:lease/generation fx/generation :lease/environment-uid uid
                         :lease/tenant-id (:environment/tenant-id request)
                         :lease/run-id (:environment/run-id request)
                         :lease/task-id (:environment/task-id request)}}))

(defn- ^{:stratum 1} terminal-pod []
  (let [target (fx/target-with fx/uid)
        settings (fx/settings)
        runtime (get-in settings [:kubernetes/runtimes (:environment/isolation fx/request)])
        pod (manifests/pod-manifest settings runtime target fx/request)
        completed (-> (exited "init") (assoc :ready true) (assoc-in [:state :terminated :exitCode] 0))]
    (-> pod
        (update :metadata assoc :uid pod-uid :resourceVersion revision)
        (update-in [:spec :containers] conj {:name "service"})
        (assoc-in [:spec :initContainers] [{:name "init"}])
        (assoc-in [:spec :ephemeralContainers] [{:name "debug"}])
        (assoc :status {:phase "Failed" :containerStatuses (mapv exited [manifests/container-name "service"])
                        :initContainerStatuses [completed] :ephemeralContainerStatuses [(exited "debug")]}))))

(defn- ^{:stratum 1} read-pod [environment pod]
  (observe environment (fx/namespace-read fx/uid) (fx/result 0 (json/generate-string pod))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} api-absence-and-cluster-failures-do-not-confirm-termination
  (doseq [failure [fx/not-found fx/kubectl-interrupted (fx/result 0 "")]]
    (is (= :unconfirmed (:termination/status (observe (environment) (fx/namespace-read fx/uid) failure))))))

(deftest ^{:stratum 2} only-current-exits-of-the-original-workload-count
  (let [env (environment)
        pod (terminal-pod)]
    (is (= {:termination/status :containers-exited :environment/lease (:environment/lease env)
            :environment/workload-uid pod-uid :pod/resource-version revision}
           (read-pod env pod)))
    (doseq [[path replacement] [[[:metadata :uid] fx/other-uid]
                                [[:metadata :ownerReferences 0 :uid] fx/other-uid]
                                [[:metadata :resourceVersion] nil]
                                [[:status :phase] "Running"]
                                [[:spec :restartPolicy] "Always"]
                                [[:status :containerStatuses 1 :state] {:running {}}]
                                [[:status :initContainerStatuses] []]
                                [[:status :initContainerStatuses 0 :state] {:waiting {}}]
                                [[:status :initContainerStatuses 0 :state :running] {}]
                                [[:status :ephemeralContainerStatuses] []]
                                [[:status :containerStatuses 0 :name] "service"]
                                [[:status :containerStatuses 0 :state :terminated :containerID] "containerd://service"]]]
      (is (= :unconfirmed (:termination/status (read-pod env (assoc-in pod path replacement)))) (str path)))
    (doseq [other [(dissoc env :environment/workload-uid)
                   (update-in env [:environment/lease :lease/generation] inc)
                   (assoc-in env [:environment/lease :lease/task-id] (random-uuid))]]
      (is (= :unconfirmed (:termination/status (read-pod other pod)))))))

(comment (clojure.test/run-tests 'ai.miniforge.agent-environment-kubernetes.termination-test))
