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
(ns ai.miniforge.agent-environment-kubernetes.release
  "Deleting an environment's namespace only while it is the one provisioned,
   on the handle's own cluster. The delete carries the namespace UID as an
   API precondition, so a namespace recreated under the same name is never
   deleted in its place; it is sent only after a read shows the handle's
   cluster, and counts as applied only once a read there shows the UID gone."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} namespace-path [namespace] (str "/api/v1/namespaces/" namespace))

(defn ^{:stratum 0} delete-options
  "DeleteOptions the API server applies only while the object still has `uid`."
  [uid]
  {:apiVersion "v1" :kind "DeleteOptions" :preconditions {:uid uid}})

(defn- ^{:stratum 0} gone?
  "True when a read on `cluster-uid`'s cluster shows the name no longer
   carries `namespace-uid`: absent, or recreated under another UID. A read
   that failed, or that reached another cluster, shows nothing."
  [{:handle/keys [cluster-uid namespace-uid]} identity]
  (and (= cluster-uid (:cluster/uid identity)) (not= namespace-uid (:namespace/uid identity))))

(defn- ^{:stratum 0} still-there?
  "True when a read on the handle's cluster shows the name still carrying its namespace UID."
  [{:handle/keys [cluster-uid namespace-uid]} identity]
  (and (= cluster-uid (:cluster/uid identity)) (= namespace-uid (:namespace/uid identity))))

(defn- ^{:stratum 0} awaited!
  "Wait for the name to be deleted. Its exit is not trusted: the outcome
   comes from reading the namespace afterwards."
  [run namespace timeout-seconds]
  (run ["wait" "--for=delete" (str "namespace/" namespace) (str "--timeout=" timeout-seconds "s")] nil))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deleted!
  [run namespace uid]
  (run ["delete" "--raw" (namespace-path namespace) "-f" "-"] (json/generate-string (delete-options uid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} delete-namespace!
  "Delete `namespace` while it has the namespace UID `bound` names, then wait
   up to `timeout-seconds`. Applied once a read on the handle's cluster shows
   the UID gone; failed when nothing was sent (the first read failed or
   reached another cluster, or the delete never started) or the API refused
   and the UID is still there; else uncertain. `run` must allow the wait its full timeout."
  [run namespace bound timeout-seconds]
  (if (not= (:handle/cluster-uid bound) (:cluster/uid (cluster/namespace-identity run namespace)))
    :outcome/failed
    (let [uid (:handle/namespace-uid bound)
          deleted (deleted! run namespace uid)
          _ (when (cluster/ok? deleted) (awaited! run namespace timeout-seconds))
          after (cluster/namespace-identity run namespace)]
      (cond
        (gone? bound after) :outcome/applied
        (or (cluster/unsent? deleted) (and (cluster/refused? deleted) (still-there? bound after))) :outcome/failed
        :else :outcome/uncertain))))
