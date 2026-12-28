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
(ns ai.miniforge.sandbox-lifecycle.runtime-placement
  "Bind independent Kubernetes and runtime observations to one initial placement."
  (:require [ai.miniforge.sandbox-lifecycle.runtime-containers :as containers]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} id [s]
  (when (string? s)
    (when-let [parsed (parse-uuid s)]
      (when (= (str parsed) s) parsed))))

(defn- ^{:stratum 0} owned? [namespace pod]
  (let [name (get namespace "name")
        uid (get namespace "uid")]
    (and (not (contains? namespace "deletionTimestamp")) (not (contains? pod "deletionTimestamp"))
         (string? name) (seq name) (= name (get pod "namespace"))
         (= (str "workload-" uid) (get pod "name"))
         (= [{"apiVersion" "v1" "kind" "Namespace" "name" name "uid" uid "controller" true}]
            (get pod "ownerReferences")))))

(defn- ^{:stratum 0} placed? [{:keys [node profile]} namespace pod spec state]
  (let [annotations (get pod "annotations" {})]
    (and (= node (get spec "nodeName"))
         (= profile (get-in namespace ["annotations" "miniforge.ai/profile-hash"]))
         (map? annotations)
         (not-any? #(contains? % "miniforge.ai/placement-id") [(get namespace "annotations") annotations])
         (= "Running" (get state "phase"))
         (every? #(or (not (contains? spec %)) (= [] (get spec %))) ["initContainers" "ephemeralContainers"]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scope [{:keys [cluster-uid] :as capture} namespace pod]
  (let [labels (get namespace "labels")
        names ["app.kubernetes.io/managed-by" "miniforge.ai/tenant-id" "miniforge.ai/task-id"
               "miniforge.ai/run-id" "miniforge.ai/lease-generation" "miniforge.ai/isolation"]]
    (when (and (id cluster-uid) (id (get namespace "uid"))
               (= (select-keys labels names) (select-keys (get pod "labels") names))
               (= "miniforge-agent-environment" (get labels "app.kubernetes.io/managed-by"))
               (= "shared-kernel" (get labels "miniforge.ai/isolation"))
               (= "1" (get labels "miniforge.ai/lease-generation")))
      (merge (select-keys capture [:target :operation :challenge])
             {:tenant (id (get labels "miniforge.ai/tenant-id"))
              :environment (id (get labels "miniforge.ai/task-id"))
              :run (id (get labels "miniforge.ai/run-id"))
              :uid (str cluster-uid "/" (get namespace "uid"))
              :generation 1 :pod (id (get pod "uid"))}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observation [expected {:keys [node namespace pod runtime] :as capture}]
  (let [meta-ns (get namespace "metadata")
        about (get pod "metadata")
        spec (get pod "spec")
        state (get pod "status")]
    (when (and (= node (:node expected)) (= "Active" (get-in namespace ["status" "phase"]))
               (owned? meta-ns about) (placed? expected meta-ns about spec state))
      {:scope (scope capture meta-ns about)
       :containers (containers/inventory about spec state runtime)})))
