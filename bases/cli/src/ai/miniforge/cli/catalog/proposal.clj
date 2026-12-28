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
(ns ai.miniforge.cli.catalog.proposal
  "Optional evidence in the read-only worker. Never check out or execute a proposal."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.state :as state]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-patch-bytes 32768)

(defn ^{:stratum 0} verify-tip! [config source baseline sha]
  (state/checked [:re #"^[0-9a-f]{40}$"] sha)
  (state/checked [:re #"^refs/remotes/origin/.+"]
                 (state/execute! source "git" "for-each-ref" "--count=1" "--format=%(refname)"
                                 (str "--points-at=" sha) "refs/remotes/origin/"))
  (let [info (state/execute! source "gh" "api" (str "repos/" (:target-repo config) "/commits/" sha)
                             "--jq" "[.sha,.commit.verification.verified,[.parents[].sha]]")]
    (state/checked [:= [sha true [baseline]]] (json/parse-string info))))

(defn ^{:stratum 0} verify-changes! [config raw]
  (let [changes (mapv #(rest (re-matches #":(?:000000|100644) 100644 [a-f0-9]+ [a-f0-9]+ ([AM])\t([^\t]+)" %))
                      (str/split-lines raw))]
    (state/checked [:= true] (every? seq changes))
    (state/checked :nil (publication/publication-refusal config changes))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} worker-input! [config source candidate record retry-id sha]
  (let [original (dissoc candidate :proposal)]
    (if (str/blank? sha)
      original
      (let [baseline (:baseline_commit record)
            diff #(state/execute! source "git" "diff" "--no-ext-diff" "--no-textconv" "--no-renames"
                                  % baseline sha "--")]
        (state/checked [:= true] (and (= retry-id (:id record)) (boolean (seq (:retry_history record)))))
        (verify-tip! config source baseline sha)
        (verify-changes! config (diff "--raw"))
        (let [patch (diff "--patch")]
          (state/checked [:= true] (<= 1 (alength (.getBytes ^String patch "UTF-8")) max-patch-bytes))
          (assoc original :proposal {:commit sha :patch patch}))))))
