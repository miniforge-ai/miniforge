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
(ns ai.miniforge.pr-lifecycle.github-review-threads-integration-test
  "Which repository a PR's review threads are read in, with a real git
   repository. It runs git, so it is with the integration tests."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.github :as github]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private no-threads
  "GitHub's answer for a PR without review threads."
  (dag/ok {:data {:repository {:pullRequest {:reviewThreads
                                             {:nodes [] :pageInfo {:hasNextPage false :endCursor nil}}}}}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-threads-are-read-where-git-finds-origin
  (let [dir   (str (fs/create-temp-dir {:prefix "review-threads"}))
        asked (atom [])]
    (try
      (process/shell {:dir dir} "git" "init" "-q")
      (spit (str (fs/path dir ".git/config"))
            "[remote \"origin\"]\n\turl = gh:o/r.git\n[url \"git@github.com:\"]\n\tinsteadOf = gh:\n"
            :append true)
      (with-redefs [github/graphql-query (fn [_query _dir & {:keys [variables]}]
                                           (swap! asked conj (select-keys variables [:owner :repo]))
                                           no-threads)]
        (testing "given an origin whose URL a rule in git's config rewrites → the threads of the repository that the new URL names"
          (is (dag/ok? (github/unresolved-review-threads dir 7)))
          (is (= [{:owner "o" :repo "r"}] @asked))))
      (finally (fs/delete-tree dir)))))
