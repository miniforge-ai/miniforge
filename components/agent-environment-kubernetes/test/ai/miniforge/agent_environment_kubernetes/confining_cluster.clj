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
  "A scripted kubectl whose API server takes only what the provider makes."
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} admitted (fx/result 0 ""))

(def ^{:stratum 0} refused (fx/refusal "Forbidden"))

(def ^{:stratum 0} permitted (fx/result 0 "yes"))

(def ^{:stratum 0} not-permitted (fx/result 1 "no"))

(defn ^{:stratum 0} permission? [{:keys [args]}] (= ["auth" "can-i"] (take 2 args)))

(defn ^{:stratum 0} dry-run? [{:keys [args]}] (boolean (some #{"--dry-run=server"} args)))

(defn- ^{:stratum 0} as-read [manifest] (json/parse-string (json/generate-string manifest) true))

(defn- ^{:stratum 0} spec-of [pod] (update-in (:spec pod) [:containers 0] dissoc :resources))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} providers-own?
  "True for an object just as the provider makes it in `namespace`."
  [namespace {:keys [kind metadata] :as manifest}]
  (let [placed {:target/namespace namespace :target/uid fx/uid}
        level (keyword "isolation" (get-in metadata [:labels :miniforge.ai/isolation] "none"))
        runtime (get-in (fx/settings) [:kubernetes/runtimes level])
        own-labels (assoc manifests/pod-security-labels "app.kubernetes.io/managed-by" manifests/managed-by)]
    (case kind
      "Namespace" (every? (fn [[label value]] (= value (get-in metadata [:labels (keyword label)]))) own-labels)
      "RoleBinding" (and (= namespace (:namespace metadata))
                         (= (dissoc (as-read (manifests/pod-access-binding namespace {})) :metadata)
                            (dissoc manifest :metadata)))
      "Pod" (and runtime
                 (= (spec-of (as-read (manifests/pod-manifest (fx/settings) runtime placed fx/request)))
                    (spec-of manifest))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runner
  "A runner for the provider account. Each answer to a dry run or to a
   question about permissions goes through `change`, a function of the call
   `{:args :manifest :server}` and that answer. Records every call in `calls`."
  [calls change]
  (let [made (atom nil)]
    (fn [settings args stdin]
      (let [{:keys [kind metadata] :as manifest} (some-> stdin (json/parse-string true))
            call {:args args :manifest manifest :server (:kubernetes/server settings)}
            namespace (:name @made)
            own-verb? #{["create" "pods" "-n" namespace] ["create" "pods" "--subresource=exec" "-n" namespace]}]
        (swap! calls conj call)
        (cond
          (permission? call) (change call (if (own-verb? (drop 2 args)) permitted not-permitted))
          (dry-run? call) (change call (if (and manifest (providers-own? namespace manifest)) admitted refused))
          (= "config" (first args)) (fx/result 0 fx/server)
          (= "Namespace" kind) (do (reset! made {:name (:name metadata) :uid fx/uid}) (fx/created fx/uid))
          (= ["get" "namespace"] (take 2 args)) (fx/result 0 (fx/listing fx/cluster-uid @made))
          (= ["delete" "--raw"] (take 2 args)) (do (reset! made nil) admitted)
          :else admitted)))))
