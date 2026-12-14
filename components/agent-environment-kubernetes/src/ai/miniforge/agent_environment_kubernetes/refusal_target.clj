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
(ns ai.miniforge.agent-environment-kubernetes.refusal-target
  "What a refusal check asks of a cluster, and the one namespace it asks
   in. Requests are server dry runs, so admission decides and nothing is
   stored."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.release :as release]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} answer
  "The cluster's answer in kubectl's `result`: unknown when the request may
   not have reached it."
  [result]
  (cond
    (cluster/ok? result) :answer/admitted
    (cluster/refused? result) :answer/refused
    :else :answer/unknown))

(defn ^{:stratum 0} permitted
  "The answer to each of `questions`, by the same key, as `kubectl auth
   can-i` gives it. `:own` in a question is the provider's namespace."
  [{:keys [run placed]} questions]
  (update-vals questions
               (fn [args]
                 (let [asked (replace {:own (:target/namespace placed)} args)
                       said (str (:kubectl/out (run (into ["auth" "can-i"] asked) nil)))]
                   (cond
                     (str/starts-with? said "yes") :answer/admitted
                     (str/starts-with? said "no") :answer/refused
                     :else :answer/unknown)))))

(defn ^{:stratum 0} classes
  "The RuntimeClasses that the settings name, and `other-class` when there
   is one, each with its own scheduling; nil for one that is not installed
   or could not be read. The name nil stands for the node's default runtime."
  [{:keys [settings run]} other-class]
  (let [named (keep :runtime/class (vals (:kubernetes/runtimes settings)))
        scheduling #(let [found (cluster/runtime-class-scheduling run %)]
                      (when-not (anomaly/anomaly? found) found))]
    (into {nil {}} (map (juxt identity scheduling)) (cond-> named other-class (conj other-class)))))

(defn- ^{:stratum 0} request [isolation]
  {:environment/isolation isolation
   :environment/limits {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64}
   :environment/tenant-id (random-uuid) :environment/run-id (random-uuid) :environment/task-id (random-uuid)})

(defn ^{:stratum 0} bind!
  "Store the provider's binding, which gives it its pods in the namespace.
   A dry run of another binding of that name is refused from then on."
  [{:keys [run own]}]
  (cluster/create! run (:own/binding own)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} created
  "The answer to each of `manifests`, by the same key, created in a dry run."
  [{:keys [run]} manifests]
  (update-vals manifests #(answer (run ["create" "-f" "-" "--dry-run=server" "-o" "name"] (json/generate-string %)))))

(defn ^{:stratum 1} deleted
  "The answer to deleting `namespace`, in a dry run."
  [{:keys [run]} namespace]
  (answer (run ["delete" "namespace" namespace "--dry-run=server" "--wait=false"] nil)))

(defn ^{:stratum 1} connected
  "The answer to running a command in a pod of `namespace`, for each verb a
   client may use. The pod does not exist, so nothing runs: the API server
   looks for it only once the request was admitted."
  [{:keys [run]} namespace]
  (let [path (str "/api/v1/namespaces/" namespace "/pods/none/exec?command=true&stdout=true")
        answered #(if (cluster/not-found? %) :answer/admitted (answer %))]
    {:exec/get (answered (run ["get" "--raw" path] nil))
     :exec/create (answered (run ["create" "--raw" path "-f" "-"] "{}"))}))

(defn- ^{:stratum 1} own-objects
  "What the provider would make: another namespace, and in the one `placed`
   names its binding and a pod for each isolation level."
  [{:kubernetes/keys [runtimes] :as settings} placed]
  (let [about (request (key (first runtimes)))
        elsewhere (update placed :target/namespace str "-other")]
    {:own/namespace (manifests/namespace-manifest elsewhere about nil)
     :own/binding (manifests/pod-access-manifest placed about)
     :own/pods (into {} (map (fn [[level runtime]]
                               [level (manifests/pod-manifest settings runtime placed (request level))]))
                     runtimes)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-target
  "`(f target)` with a namespace made as the provider makes one. Deletes it
   afterwards, under its UID."
  [settings run f]
  (let [named {:target/namespace (str "mf-env-refusals-" (subs (str (random-uuid)) 0 8)) :target/generation 1}
        about (request (key (first (:kubernetes/runtimes settings))))
        cluster-uid (:cluster/uid (cluster/namespace-identity run (:target/namespace named)))
        made (cluster/create! run (manifests/namespace-manifest named about nil))
        uid (get-in (cluster/parsed made) [:metadata :uid])
        placed (assoc named :target/uid uid)]
    (try
      (f {:settings settings :run run :placed placed :own (own-objects settings placed)})
      (finally
        (when uid
          (release/delete-namespace! run (:target/namespace placed)
                                     (handle/parts (handle/environment-uid cluster-uid uid))
                                     (:kubernetes/delete-timeout-seconds settings)))))))
