;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-observation
  "Project only immutable identity from provider reads, never Job specs or credentials."
  (:require [ai.miniforge.kubernetes-target.interface :as target]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} text? (m/validator target/IdentityText))

(def ^{:stratum 0 :private true} cluster-namespace "kube-system")

(defn- ^{:stratum 0} named? [resource name uid]
  (and (= name (get-in resource ["metadata" "name"]))
       (= uid (get-in resource ["metadata" "uid"]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resource? [resource api kind namespace-name]
  (let [metadata (get resource "metadata")]
    (and (= api (get resource "apiVersion")) (= kind (get resource "kind"))
         (= namespace-name (get metadata "namespace"))
         (every? #(text? (get metadata %)) ["uid" "name" "resourceVersion"]))))

(defn ^{:stratum 1} acquired? [{:keys [task-id environment-id metadata executor-type]} observed]
  (and (= :kubernetes executor-type)
       (= task-id (:task/id observed))
       (= (:capsule/id observed) (:capsule/id metadata))
       (= (:capsule/generation observed) (:capsule/generation metadata))
       (= environment-id (:job-name observed))
       (every? #(text? (get metadata %)) [:job-creation-resource-version :pod-observed-resource-version])
       (every? #(= (get observed %) (get metadata %)) [:namespace :job-name :job-uid :pod-name :pod-uid])))

(defn- ^{:stratum 1} placement? [expected cluster ns-resource]
  (and (named? cluster cluster-namespace (:cluster-uid expected))
       (named? ns-resource (:namespace expected) (:namespace-uid expected))
       (not= cluster-namespace (:namespace expected))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} identify [expected {:keys [cluster namespace job pod]}]
  (let [ns-name (:namespace expected)]
    (when (and (resource? cluster "v1" "Namespace" nil)
               (resource? namespace "v1" "Namespace" nil)
               (placement? expected cluster namespace)
               (resource? job "batch/v1" "Job" ns-name)
               (resource? pod "v1" "Pod" ns-name)
               (target/owns? job pod))
      (assoc expected :capsule/substrate :k8s
             :job-name (get-in job ["metadata" "name"]) :job-uid (get-in job ["metadata" "uid"])
             :pod-name (get-in pod ["metadata" "name"]) :pod-uid (get-in pod ["metadata" "uid"])))))

(comment ::resource-versions-can-change-without-changing-identity)
