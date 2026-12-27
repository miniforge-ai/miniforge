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
(ns ai.miniforge.gate.judge-fixtures
  "The verify policy gate on one change to one file, in a real repository,
   with a stub in place of the LLM judge."
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.gate.git-fixtures :refer [head-of temp-git-repo]]
            [ai.miniforge.gate.policy-pack :as policy-pack]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private judge-rule
  "An acting rule with no :custom-fn, so the LLM judge evaluates it."
  {:rule/id          :test/judge
   :rule/enabled?    true
   :rule/severity    :high
   :rule/applies-to  {:phases #{:verify}}
   :rule/detection   {:type :custom}
   :rule/enforcement {:action :hard-halt :message "judge finding"}})

(defn- ^{:stratum 0} finding-of
  "An analyze fn whose judge reports FINDING, its :line and :current quote,
   in FILE."
  [file finding]
  (fn [_llm-client _complete-fn _repo-path rule]
    {:rule/id    (:rule/id rule)
     :status     :completed
     :violations [(merge {:file file :rationale "finding"} finding)]}))

(defn- ^{:stratum 0} scoped-governance
  "LOAD, the governance config loader, with the :policy-judge config's
   finding scope set to FINDING-SCOPE, whatever the host's config says."
  [finding-scope load config-key & opts]
  (if (= :policy-judge config-key)
    {:policy-judge/finding-scope finding-scope}
    (apply load config-key opts)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-change
  "The verify policy gate on the change to FILE from BASE to CHANGED, in a
   repository whose HEAD holds BASE, with the judge reporting FINDING and
   the governance finding scope FINDING-SCOPE, :edited-lines unless given."
  ([file base changed finding] (check-change file base changed finding :edited-lines))
  ([file base changed finding finding-scope]
   (let [dir (temp-git-repo {file base})]
     (try
       (with-redefs [config/load-governance-config
                     (partial scoped-governance finding-scope config/load-governance-config)]
         (policy-pack/check-policy-verify
          {:code/files     [{:path file :content changed :action :modify}]
           :code/base-refs [(head-of dir)]}
          {:policy-packs            [{:pack/id "judge-test" :pack/rules [judge-rule]}]
           :llm-backend             :fake-client
           :semantic-analyze-fn     (finding-of file finding)
           :execution/worktree-path dir}))
       (finally (fs/delete-tree dir))))))
