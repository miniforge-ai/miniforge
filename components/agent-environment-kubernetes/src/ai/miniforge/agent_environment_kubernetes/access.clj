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
(ns ai.miniforge.agent-environment-kubernetes.access
  "The placement parameter the provider account's pod policy reads,
   derived from the runtime settings the provider builds its pods from,
   with each RuntimeClass's own scheduling merged in as the API server
   merges it into a pod."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} parameter-name
  "The ConfigMap the pod policy's binding names as its parameter."
  "miniforge-agent-environment-provider-placement")

(def ^{:stratum 0} install-step-label "miniforge.ai/install-step")

(defn ^{:stratum 0} level-data
  "One isolation level's parameter entries: its RuntimeClass, empty for the
   node default; its node selector, as `key=value` lines in key order; and
   its tolerations, each once, as `key|operator|value|effect|seconds` lines
   with absent fields empty. `scheduling`, the class's own, is added to
   both. Between the exact tolerations the pod policy allows, dropping
   duplicates is all the API server's merge does; a selector conflict is
   left to the RuntimeClass admission plugin, which refuses the pod."
  [isolation runtime scheduling]
  (let [level (name isolation)
        selector (merge (:runtime/node-selector runtime) (:nodeSelector scheduling))
        tolerations (distinct (for [t (concat (:runtime/tolerations runtime) (:tolerations scheduling))]
                                (str/join "|" (map #(str (get t %)) [:key :operator :value :effect :tolerationSeconds]))))]
    {(str level ".runtime-class") (str (:runtime/class runtime))
     (str level ".node-selector") (str/join "\n" (map (fn [[k v]] (str k "=" v)) (sort selector)))
     (str level ".tolerations") (str/join "\n" tolerations)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parameter
  "The placement parameter for `settings`: a ConfigMap holding each offered
   isolation level's entries, `by-class` giving each RuntimeClass's own
   scheduling by name."
  [settings by-class]
  (let [entries (mapcat (fn [[isolation runtime]]
                          (level-data isolation runtime (get by-class (:runtime/class runtime))))
                        (:kubernetes/runtimes settings))]
    {:apiVersion "v1"
     :kind "ConfigMap"
     :metadata {:name parameter-name
                :namespace (:namespace manifests/provider-account)
                :labels {install-step-label "policy"}}
     :data (into (sorted-map) entries)}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (level-data :isolation/dedicated-kernel
              {:runtime/class "kata" :runtime/node-selector {"pool" "sandbox"}}
              {:nodeSelector {"katacontainers.io/kata-runtime" "true"} :tolerations []})
  :rcf)
