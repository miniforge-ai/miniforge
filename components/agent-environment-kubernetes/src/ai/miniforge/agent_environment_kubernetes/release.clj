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
  "Deleting an environment's namespace only while it is the one provisioned.
   The delete carries the namespace UID as an API precondition, so a
   namespace recreated under the same name is never deleted in its place,
   and the delete counts as applied only once that UID is confirmed gone."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} namespace-path [namespace] (str "/api/v1/namespaces/" namespace))

(defn ^{:stratum 0} delete-options
  "DeleteOptions the API server applies only while the object still has `uid`."
  [uid]
  {:apiVersion "v1" :kind "DeleteOptions" :preconditions {:uid uid}})

(defn- ^{:stratum 0} gone?
  "True when a read shows the name no longer carries `uid`: absent, or
   recreated under another UID. A read that failed shows nothing."
  [uid identity]
  (and (not (anomaly/anomaly? identity)) (not= uid (:namespace/uid identity))))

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
  "Delete `namespace` while it still has `uid`, then wait up to
   `timeout-seconds`: `:outcome/applied` once a read shows the name no
   longer carries `uid`, `:outcome/failed` when the API refused the delete
   and a read shows `uid` still there, else `:outcome/uncertain` (accepted
   but not confirmed, unanswered, or unreadable afterwards). `run` must
   allow the wait its full timeout."
  [run namespace uid timeout-seconds]
  (let [deleted (deleted! run namespace uid)
        _ (when (cluster/ok? deleted) (awaited! run namespace timeout-seconds))
        after (cluster/namespace-identity run namespace)]
    (cond
      (gone? uid after) :outcome/applied
      (and (cluster/refused? deleted) (= uid (:namespace/uid after))) :outcome/failed
      :else :outcome/uncertain)))
