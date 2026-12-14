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
(ns ai.miniforge.agent-environment-kubernetes.grants
  "What an account is granted, as the API server lists it. Asked about a
   kind as a whole, it says no even when a grant names single objects; only
   this list shows such a grant."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [cheshire.core :as json]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} review-path
  "Where an account asks what it is granted. It asks with `--raw`: kubectl
   would first look up resource definitions, which the provider may not."
  "/apis/authorization.k8s.io/v1/selfsubjectrulesreviews")

(defn- ^{:stratum 0} asked
  "The verb, the resource and its API group that arguments of `kubectl auth
   can-i` ask about."
  [[verb kind & options]]
  (let [[resource group] (str/split kind #"\." 2)
        subresource (some #(second (re-matches #"--subresource=(.+)" (str %))) options)]
    {:verb verb
     :group (str group)
     :resource (cond-> resource subresource (str "/" subresource))
     :any-resource (cond-> #{"*"} subresource (conj (str "*/" subresource)))}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} listed
  "The grants that hold for the account in `namespace`, cluster-wide ones
   included: `{:grants rules :incomplete? bool}`, or nil when there was no
   such answer. A cluster that another service also decides for cannot list
   them all, and says so."
  [run namespace]
  (let [review {:apiVersion "authorization.k8s.io/v1" :kind "SelfSubjectRulesReview" :spec {:namespace namespace}}
        answer (cluster/parsed (run ["create" "--raw" review-path "-f" "-"] (json/generate-string review)))
        {:keys [resourceRules incomplete]} (:status answer)]
    (when (some? incomplete)
      {:grants (vec resourceRules) :incomplete? incomplete})))

(defn- ^{:stratum 1} grants?
  "True when the rule grants what `question` asks, for some object of that
   kind, as RBAC reads a rule."
  [{:keys [verbs apiGroups resources]} question]
  (let [{:keys [verb group resource any-resource]} (asked question)]
    (boolean (and (some #{"*" verb} verbs)
                  (some #{"*" group} apiGroups)
                  (some (conj any-resource resource) resources)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} answers
  "The answer that `grants` give to each of `questions`, by the same key:
   unknown when `grants` is nil, as none were listed."
  [grants questions]
  (update-vals questions #(cond (nil? grants) :answer/unknown
                                (some (fn [rule] (grants? rule %)) grants) :answer/admitted
                                :else :answer/refused)))
