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
(ns ai.miniforge.release-executor.sandbox.git-env
  "The git config every sandbox command that asks for git credentials
   runs with, whether or not the executor resolves one for it.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} hook-free-env
  "ENV, a command's environment (a string→string map, or nil), with
   core.hooksPath=/dev/null added as one more GIT_CONFIG_KEY_n /
   GIT_CONFIG_VALUE_n entry, numbered after the GIT_CONFIG_COUNT it holds
   (`token-auth-env`'s, say). The executor numbers these entries after
   the container's own (`with-git-credentials` in dag-executor), and a
   credential it resolves turns hooks off as well."
  [env]
  (let [n (or (parse-long (str (get env "GIT_CONFIG_COUNT" ""))) 0)]
    (assoc env
           "GIT_CONFIG_COUNT"         (str (inc n))
           (str "GIT_CONFIG_KEY_" n)   "core.hooksPath"
           (str "GIT_CONFIG_VALUE_" n) "/dev/null")))

(comment ::git-env)
