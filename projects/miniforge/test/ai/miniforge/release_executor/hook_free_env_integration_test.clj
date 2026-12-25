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
(ns ai.miniforge.release-executor.hook-free-env-integration-test
  "`git-env/hook-free-env`, as the capsule's git gets it, keeps a real
   git push from running the repository's hooks: those in .git/hooks and
   those in a hooks directory the repository's config names. A project
   test: it builds real repositories and pushes, which takes longer than
   a brick test may."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! marker-script! pushed-repo!]]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.release-executor.sandbox.git-env :as git-env]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} push!
  "`git push origin branch` in WORKTREE with ENV over `release/local-git-env`;
   returns the exit code."
  [worktree env]
  (:exit (process/sh {:dir worktree :env (merge (release/local-git-env) env) :out :string :err :string}
                     "git" "push" "-q" "origin" branch)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-push-with-the-hook-free-env-runs-no-hook-test
  (doseq [[label hooks-dir configure!]
          [[".git/hooks" (fn [worktree] (fs/path worktree ".git" "hooks")) (fn [_ _] nil)]
           ["a hooks directory the repository's config names"
            (fn [worktree] (fs/path worktree ".h"))
            (fn [worktree dir] (git! worktree "config" "core.hooksPath" (str dir)))]]]
    (testing label
      (let [{:keys [base worktree remote]} (pushed-repo! "release-hook-free-")
            dir     (doto (hooks-dir worktree) fs/create-dirs)
            markers (for [hook ["pre-push" "reference-transaction"]] (str (fs/path base (str hook "-ran"))))]
        (try
          (configure! worktree dir)
          (doseq [[hook marker] (map vector ["pre-push" "reference-transaction"] markers)]
            (marker-script! (fs/path dir hook) marker))
          (commit-text! worktree "next\n")
          (testing "without it, the hooks run and the pre-push hook stops the push"
            (is (not (zero? (push! worktree nil))))
            (is (fs/exists? (first markers))))
          (run! fs/delete-if-exists markers)
          (testing "with it, alone or after an entry of the env's own, no hook runs and the push lands"
            (doseq [env [(git-env/hook-free-env nil)
                         (git-env/hook-free-env {"GIT_CONFIG_COUNT" "1"
                                                 "GIT_CONFIG_KEY_0" "push.default"
                                                 "GIT_CONFIG_VALUE_0" "simple"})]]
              (is (zero? (push! worktree env)))
              (is (not-any? fs/exists? markers))
              (is (= (git! worktree "rev-parse" "HEAD") (git! remote "rev-parse" branch)))
              (commit-text! worktree (str (random-uuid) "\n"))))
          (finally
            (fs/delete-tree base)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.hook-free-env-integration-test))
