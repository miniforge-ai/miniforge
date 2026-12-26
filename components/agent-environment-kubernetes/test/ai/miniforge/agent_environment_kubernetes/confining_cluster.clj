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
(ns ai.miniforge.agent-environment-kubernetes.confining-cluster
  "A scripted kubectl whose API server takes only what the provider makes.
   As a real one does, it refuses a binding whose name is taken."
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} admitted (fx/result 0 ""))

(def ^{:stratum 0} refused (fx/refusal "Forbidden"))

(def ^{:stratum 0} permitted (fx/result 0 "yes"))

(def ^{:stratum 0} not-permitted (fx/result 1 "no"))

(def ^{:stratum 0} own-grants
  "The grants the API server lists for the provider."
  [{:verbs ["create" "get" "list" "watch"] :apiGroups [""] :resources ["pods"]}
   {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"] :resourceNames [manifests/pod-access-role]}])

(defn ^{:stratum 0} granting
  "The API server's answer that `grants` are all it can list."
  ([grants] (granting grants false))
  ([grants incomplete?] (fx/result 0 (json/generate-string {:status {:resourceRules grants :incomplete incomplete?}}))))

(defn ^{:stratum 0} listing? [{:keys [args manifest]}] (and (= "--raw" (second args)) (= "SelfSubjectRulesReview" (:kind manifest))))

(def ^{:stratum 0} missing
  "What the API server says of a pod that does not exist."
  (fx/refusal "NotFound"))

(defn ^{:stratum 0} exec? [{:keys [args]}] (and (= "--raw" (second args)) (some? (re-find #"/exec\?" (nth args 2)))))

(defn ^{:stratum 0} access-review? [{:keys [manifest]}] (= "SelfSubjectAccessReview" (:kind manifest)))

(defn ^{:stratum 0} dry-run? [{:keys [args manifest]}]
  (or (= ["All"] (:dryRun manifest)) (boolean (some #{"--dry-run=server"} args))))

(defn- ^{:stratum 0} one-namespace? [{[verb kind _ output] :args}] (= ["get" "namespace" "-o"] [verb kind output]))

(defn ^{:stratum 0} raw-delete? [{:keys [args]}] (= ["delete" "--raw"] (take 2 args)))

(def ^{:stratum 0} provider-user
  "The name of the user that `runner` calls as."
  "system:serviceaccount:miniforge-agent-environment:provider")

(defn- ^{:stratum 0} as-read [manifest] (json/parse-string (json/generate-string manifest) true))

(defn- ^{:stratum 0} spec-of [pod] (update-in (:spec pod) [:containers 0] dissoc :resources))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permission? [{:keys [args] :as call}]
  (or (access-review? call) (= ["auth" "can-i"] (take 2 args))))

(defn- ^{:stratum 1} review-answer [answer]
  (cond
    (= permitted answer) (fx/result 0 (json/generate-string {:status {:allowed true}}))
    (= not-permitted answer) (fx/result 0 (json/generate-string {:status {:allowed false}}))
    :else answer))

(defn- ^{:stratum 1} providers-own?
  "True for an object just as the provider makes it, by `settings`, in
   `namespace`."
  [settings {namespace :name labels :labels} {:keys [kind metadata] :as manifest}]
  (let [matching-labels? (= (select-keys labels (map keyword (keys (manifests/labels {:target/generation 1} fx/request))))
                            (:labels metadata))
        placed {:target/namespace namespace :target/uid fx/uid}
        level (keyword "isolation" (get-in metadata [:labels :miniforge.ai/isolation] "none"))
        runtime (get-in settings [:kubernetes/runtimes level])
        own-labels (assoc manifests/pod-security-labels "app.kubernetes.io/managed-by" manifests/managed-by)
        own-binding (as-read (manifests/pod-access-binding namespace {}))]
    (case kind
      "Namespace" (every? (fn [[label value]] (= value (get-in metadata [:labels (keyword label)]))) own-labels)
      "RoleBinding" (and matching-labels? (= (select-keys (:metadata own-binding) [:name :namespace]) (select-keys metadata [:name :namespace]))
                         (= (dissoc own-binding :metadata) (dissoc manifest :metadata)))
      "Pod" (and matching-labels? runtime
                 (= namespace (:namespace metadata))
                 (empty? (:annotations metadata))
                 (= (spec-of (as-read (manifests/pod-manifest settings runtime placed fx/request (Instant/now))))
                    (spec-of manifest)))
      "DeleteOptions" (= {:uid fx/uid} (:preconditions manifest)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runner
  "A runner for the provider account. Each answer to a dry run, an exec or
   a question about permissions, grants or one namespace goes through
   `change`, a function of the call `{:args :manifest :server}` and that
   answer. Records every call in `calls`."
  [calls change]
  (let [made (atom nil)]
    (fn [settings args stdin]
      (let [{:keys [kind metadata] :as manifest} (some-> stdin (json/parse-string true))
            call {:args args :manifest manifest :server (:kubernetes/server settings) :bound? (some? (:bound @made))}
            namespace (:name @made)
            own-verb? (set (for [verb ["create" "get" "list" "watch"]] [verb "pods" "-n" namespace]))]
        (swap! calls conj call)
        (cond
          (access-review? call) (review-answer (change call not-permitted))
          (permission? call) (change call (if (own-verb? (drop 2 args)) permitted not-permitted))
          (and (dry-run? call) (= "RoleBinding" kind) (= namespace (:namespace metadata)) (= (:name metadata) (:bound @made))) (fx/refusal "AlreadyExists")
          (listing? call) (change call (granting (cond->> own-grants
                                                   (or (not (:bound? call)) (not= namespace (get-in manifest [:spec :namespace]))) (filter :resourceNames))))
          (dry-run? call) (change call (if (and manifest (providers-own? settings @made manifest)) admitted refused))
          (exec? call) (change call (if (str/includes? (nth args 2) (str "/" namespace "/")) missing refused))
          (= "config" (first args)) (fx/result 0 fx/server)
          (= ["auth" "whoami"] (take 2 args)) (fx/result 0 provider-user)
          (= ["get" "runtimeclass"] (take 2 args)) (fx/result 0 (json/generate-string {:kind "RuntimeClass"}))
          (= "Namespace" kind) (do (reset! made {:name (:name metadata) :uid fx/uid :labels (:labels metadata)}) (fx/created fx/uid))
          (= "RoleBinding" kind) (let [result (change call admitted)]
                                        (when (= 0 (:kubectl/exit result))
                                          (swap! made assoc :bound (:name metadata)))
                                        result)
          (one-namespace? call) (change call missing)
          (= ["get" "namespace"] (take 2 args)) (fx/result 0 (fx/listing fx/cluster-uid @made))
          (raw-delete? call) (do (reset! made nil) admitted)
          :else admitted)))))
