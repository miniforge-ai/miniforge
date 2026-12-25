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
(ns ai.miniforge.workflow.default-branch-test
  "The branch a run starts from when it names none."
  (:require [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.default-branch :as default-branch]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} origin-head ["symbolic-ref" "--quiet" "--short" "refs/remotes/origin/HEAD"])

(def ^{:stratum 0} current-branch ["rev-parse" "--abbrev-ref" "HEAD"])

(def ^{:stratum 0} local-develop ["rev-parse" "--verify" "--quiet" "refs/heads/develop"])

(defn- ^{:stratum 0} resolved
  "resolve-default for MODE in a repository where each git command in
   ANSWERS prints its output, and any other fails, with the commands run."
  [answers mode]
  (let [calls (atom [])]
    (with-redefs [boundary/repository-git (fn [_repo & args]
                                            (swap! calls conj (vec args))
                                            (if-let [out (get answers (vec args))]
                                              {:exit 0 :out (str out "\n") :err ""}
                                              {:exit 1 :out "" :err ""}))]
      [(default-branch/resolve-default "/repo" mode) @calls])))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-default-is-the-branch-origin-head-names
  (testing "given origin/HEAD names develop, which the repository has → develop,
            and the branch checked out is not read"
    (let [[branch calls] (resolved {origin-head "origin/develop" local-develop "abc123" current-branch "feature"}
                                   :local)]
      (is (= {:branch "develop" :source :origin-head} branch))
      (is (not-any? #{current-branch} calls))))
  (testing "given a local run in a repository without that branch → the
            remote-tracking ref, which it can cut a worktree from"
    (is (= {:branch "origin/develop" :source :origin-head}
           (first (resolved {origin-head "origin/develop"} :local)))))
  (testing "given a governed run, which clones the remote → the remote's
            name, whatever the host has"
    (let [[branch calls] (resolved {origin-head "origin/develop"} :governed)]
      (is (= {:branch "develop" :source :origin-head} branch))
      (is (= [origin-head] calls)))))

(deftest ^{:stratum 1} test-without-origin-head-the-default-is-the-current-branch
  (testing "given no origin/HEAD, in either mode → the branch checked out"
    (doseq [mode [:local :governed]]
      (is (= {:branch "feature" :source :current-branch}
             (first (resolved {current-branch "feature"} mode)))
          (str mode))))
  (testing "given a detached checkout → HEAD, its commit"
    (is (= {:branch "HEAD" :source :current-branch}
           (first (resolved {current-branch "HEAD"} :local))))))

(deftest ^{:stratum 1} test-a-directory-that-is-not-a-repository-has-no-default
  (testing "given every git command failing → no default"
    (is (nil? (first (resolved {} :local)))))
  (testing "given a git that prints nothing → no default"
    (is (nil? (first (resolved {origin-head "" current-branch "  "} :local))))))
