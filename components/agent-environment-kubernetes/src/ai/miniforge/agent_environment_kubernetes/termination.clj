;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment-kubernetes.termination
  "Read-only evidence for an exact provider-issued environment. Never
   treat a not-found response or a different incarnation as an exit."
  (:require [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
            [ai.miniforge.agent-environment-kubernetes.handle :as handle]
            [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
            [ai.miniforge.agent-environment-kubernetes.workload :as workload]
            [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.kubernetes-target.interface :as target]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unresolved {:termination/status :unconfirmed})

(defn ^{:stratum 0} bound-environment? [{:environment/keys [lease request uid workload-uid] :as environment}]
  (and (m/validate env/Environment environment)
       (some? workload-uid)
       (handle/parts uid)
       (= uid (:lease/environment-uid lease))
       (= (:environment/run-id request) (:lease/run-id lease))
       (= (:environment/tenant-id request) (:lease/tenant-id lease))
       (= (:environment/task-id request) (:lease/task-id lease))))

(defn- ^{:stratum 0} placement [namespace uid generation request]
  {:namespace namespace :name (manifests/pod-name uid)
   :ownerReferences [(manifests/namespace-owner namespace uid)]
   :labels (manifests/labels {:target/generation generation} request)})

(defn- ^{:stratum 0} exact-pod? [expected uid pod]
  (and (= "v1" (:apiVersion pod)) (= "Pod" (:kind pod))
       (= uid (get-in pod [:metadata :uid]))
       (workload/matches-placement? expected (:metadata pod))))

;; Do not collapse qualified keys (e.g. :old/terminated) onto native fields.
(defn- ^{:stratum 0} exit-fields [pod]
  (walk/postwalk #(if (simple-keyword? %) (name %) %) (select-keys pod [:spec :status])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} evidence [expected {:environment/keys [lease workload-uid]} pod]
  (let [revision (get-in pod [:metadata :resourceVersion])]
    (if (and (exact-pod? expected workload-uid pod)
             (string? revision) (not (str/blank? revision))
             (target/containers-exited? (exit-fields pod) manifests/container-name))
      {:termination/status :containers-exited :environment/lease lease
       :environment/workload-uid workload-uid :pod/resource-version revision}
      unresolved)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe! [run {:environment/keys [namespace uid lease request] :as environment}]
  (let [known (cluster/namespace-identity run namespace)
        generation (:lease/generation lease)
        bound (handle/parts uid)]
    (if (and (= (:handle/cluster-uid bound) (:cluster/uid known))
             (= (:handle/namespace-uid bound) (:namespace/uid known))
             (= generation (:namespace/generation known))
             (= (name (:environment/isolation request)) (:namespace/isolation known)))
      (let [expected (placement namespace (:namespace/uid known) generation request)
            response (run ["get" "pod" (:name expected) "-n" namespace "-o" "json"] nil)]
        (evidence expected environment (cluster/parsed response)))
      unresolved)))

(comment unresolved)
