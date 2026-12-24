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
(ns ai.miniforge.agent-environment-kubernetes.subjects
  "How a binding may name a principal. Admission may judge each way apart.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} account-user
  "How Kubernetes names a ServiceAccount as a user, its namespace and name last."
  #"^system:serviceaccount:([^:]+):([^:]+)$")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} of
  "The subjects a binding may name `user` by, each under what it adds to an
   answer's key: as a User, adding nothing; as its ServiceAccount when it is
   one; and as each of `groups`, which hold it."
  [user groups]
  (let [[_ namespace account] (re-find account-user user)]
    (cond-> (into {[] {:apiGroup "rbac.authorization.k8s.io" :kind "User" :name user}}
                  (for [group groups] [["Group" group] {:apiGroup "rbac.authorization.k8s.io" :kind "Group" :name group}]))
      account (assoc ["ServiceAccount"] {:kind "ServiceAccount" :name account :namespace namespace}))))
