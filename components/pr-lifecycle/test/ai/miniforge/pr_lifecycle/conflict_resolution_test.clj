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
(ns ai.miniforge.pr-lifecycle.conflict-resolution-test
  "Stage 3 slices 3a + 3b + 3c: tests for the pure-data classifiers,
   the conflict-input builder, the git-plumbing probes, and the
   resolve-pr-conflicts! orchestrator entry point. Slice 3d wires
   the orchestrator into the attempt-merge path with separate
   integration tests there."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.conflict-resolution :as sut]
   [ai.miniforge.pr-lifecycle.conflict-resolution.git :as git]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Test data
(def ^{:stratum 0} ^:private sample-pr
  {:pr/id        123
   :pr/branch    "feat/widget"
   :pr/base      "main"
   :pr/head-sha  "abc1234deadbeef"
   :pr/base-sha  "def5678cafebabe"})

;------------------------------------------------------------------------------ classify-merge-state
(deftest ^{:stratum 0} classify-merge-state-recognizes-conflicting-test
  (testing "GitHub mergeable=CONFLICTING and/or mergeStateStatus=DIRTY
            classify as :conflicting — the only signals the §6.4
            hook should auto-engage on."
    (is (= :conflicting
           (sut/classify-merge-state
            "{\"mergeable\":\"CONFLICTING\",\"mergeStateStatus\":\"DIRTY\"}")))
    (is (= :conflicting
           (sut/classify-merge-state
            "{\"mergeable\":\"UNKNOWN\",\"mergeStateStatus\":\"DIRTY\"}"))
        "DIRTY alone is enough — GitHub flags conflicts that way")))

(deftest ^{:stratum 0} classify-merge-state-recognizes-mergeable-test
  (testing "Clean mergeable PRs classify as :mergeable so the
            caller's auto-engage check short-circuits."
    (is (= :mergeable
           (sut/classify-merge-state
            "{\"mergeable\":\"MERGEABLE\",\"mergeStateStatus\":\"CLEAN\"}")))))

(deftest ^{:stratum 0} classify-merge-state-defaults-to-unknown-test
  (testing "Anything we can't confidently classify falls into
            :unknown. Nil / blank / weird payloads must not auto-
            trigger resolution — the caller polls or surfaces
            instead."
    (is (= :unknown (sut/classify-merge-state nil)))
    (is (= :unknown (sut/classify-merge-state "")))
    (is (= :unknown (sut/classify-merge-state "  ")))
    (is (= :unknown
           (sut/classify-merge-state
            "{\"mergeable\":\"UNKNOWN\",\"mergeStateStatus\":\"PENDING\"}"))
        "GitHub still computing → :unknown, not :mergeable")))

;------------------------------------------------------------------------------ extract-conflict-paths (real git fixture)
(defn- ^{:stratum 0} run-git! [cwd & args]
  (let [r (apply shell/sh "git" "-C" cwd args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str "git " (str/join " " args) " failed: "
                           (:err r))
                      {:cwd cwd :result r})))
    r))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ build-pr-conflict-input
(deftest ^{:stratum 1} build-pr-conflict-input-shape-test
  (testing "Two-parent shape per spec §6.4: PR branch first (order 0),
            base second (order 1). Order is fixed so replays produce
            the same input-key. Conflicts carry the placeholder
            stages vector that build-resolution-prompt joins with '/'
            for display."
    (let [paths ["src/conflict.txt" "src/other.clj"]
          input (sut/build-pr-conflict-input sample-pr paths)
          parents (:merge/parents input)]
      (is (= "pr-123" (:task/id input)))
      (is (= 2 (count parents))
          "always two-parent for the §6.4 surface")
      (is (= [:pr-branch :pr-base] (mapv :task/id parents)))
      (is (= [0 1] (mapv :order parents))
          "PR branch is order 0; base is order 1")
      (is (= ["feat/widget" "main"] (mapv :branch parents)))
      (is (= ["abc1234deadbeef" "def5678cafebabe"]
             (mapv :commit-sha parents)))
      (is (= :git-merge (:merge/strategy input)))
      (is (str/starts-with? (:merge/input-key input) "pr-123-")
          "input-key carries the head+base pair so different syncs
           produce different keys — no idempotency cache collisions
           across distinct main-tip moves")
      (is (= 2 (count (:merge/conflicts input))))
      (is (= ["src/conflict.txt" "src/other.clj"]
             (mapv :path (:merge/conflicts input)))))))

(deftest ^{:stratum 1} build-pr-conflict-input-empty-paths-test
  (testing "Zero conflict paths still produces a valid shape with
            an empty :merge/conflicts vector. Caller's no-conflicts
            check is what prevents the dead-end resolution
            invocation; the builder itself is total."
    (let [input (sut/build-pr-conflict-input sample-pr [])]
      (is (= [] (:merge/conflicts input))))))

(defn- ^{:stratum 1} temp-conflict-repo!
  "Set up a real repo with an induced conflict on `path` between two
   branches. Returns the repo path; caller deletes when done."
  [path]
  (let [repo (str (fs/create-temp-dir {:prefix "pr-conflict-test-"}))]
    (run-git! repo "init" "-b" "main")
    (run-git! repo "config" "user.email" "test@miniforge.ai")
    (run-git! repo "config" "user.name" "miniforge-test")
    (run-git! repo "config" "commit.gpgsign" "false")
    (run-git! repo "config" "tag.gpgsign" "false")
    (spit (str repo "/README.md") "init\n")
    (run-git! repo "add" "README.md")
    (run-git! repo "commit" "-m" "init")
    (run-git! repo "checkout" "-b" "branch-a" "main")
    (spit (str repo "/" path) "from a\n")
    (run-git! repo "add" path)
    (run-git! repo "commit" "-m" "a")
    (run-git! repo "checkout" "main")
    (spit (str repo "/" path) "from main\n")
    (run-git! repo "add" path)
    (run-git! repo "commit" "-m" "main")
    ;; merge attempt produces the conflict markers + unmerged index
    (let [m (shell/sh "git" "-C" repo "merge" "--no-edit"
                      "--no-gpg-sign" "--no-verify" "branch-a")]
      (assert (not (zero? (:exit m)))
              "fixture expected merge to conflict"))
    repo))

(deftest ^{:stratum 1} extract-conflict-paths-empty-when-no-conflicts-test
  (testing "Clean worktree → empty vector, not nil. Caller branches
            on (empty? paths) and would mis-handle nil."
    (let [repo (str (fs/create-temp-dir {:prefix "pr-clean-test-"}))]
      (try
        (run-git! repo "init" "-b" "main")
        (run-git! repo "config" "user.email" "t@t")
        (run-git! repo "config" "user.name" "t")
        (run-git! repo "config" "commit.gpgsign" "false")
        (spit (str repo "/x.txt") "x\n")
        (run-git! repo "add" "x.txt")
        (run-git! repo "commit" "-m" "x")
        (let [r (git/extract-conflict-paths repo)]
          (is (dag/ok? r))
          (is (= [] (:data r))))
        (finally (fs/delete-tree repo))))))

;------------------------------------------------------------------------------ rev-parse + push-resolution! (push mocked — no remote)
(deftest ^{:stratum 1} rev-parse-resolves-head-test
  (testing "rev-parse against HEAD on a fresh init+commit returns
            the 40-char commit SHA via dag/ok."
    (let [repo (str (fs/create-temp-dir {:prefix "pr-rev-test-"}))]
      (try
        (run-git! repo "init" "-b" "main")
        (run-git! repo "config" "user.email" "t@t")
        (run-git! repo "config" "user.name" "t")
        (run-git! repo "config" "commit.gpgsign" "false")
        (spit (str repo "/x.txt") "x\n")
        (run-git! repo "add" "x.txt")
        (run-git! repo "commit" "-m" "x")
        (let [r (git/rev-parse repo "HEAD")]
          (is (dag/ok? r))
          (is (= 40 (count (:sha (:data r))))
              "rev-parse returns full SHA"))
        (finally (fs/delete-tree repo))))))

(deftest ^{:stratum 1} push-resolution-surfaces-failure-when-no-remote-test
  (testing "push-resolution! against a repo with no `origin` remote
            surfaces git's failure as a dag/err with :command-failed.
            Without this, an unconfigured remote would silently
            succeed-look (no exception thrown) and the orchestrator
            would think the resolution landed."
    (let [repo (str (fs/create-temp-dir {:prefix "pr-push-test-"}))]
      (try
        (run-git! repo "init" "-b" "main")
        (run-git! repo "config" "user.email" "t@t")
        (run-git! repo "config" "user.name" "t")
        (run-git! repo "config" "commit.gpgsign" "false")
        (spit (str repo "/x.txt") "x\n")
        (run-git! repo "add" "x.txt")
        (run-git! repo "commit" "-m" "x")
        (let [r (git/push-resolution! repo "feat/x")]
          (is (dag/err? r))
          (is (= :command-failed (:code (:error r)))))
        (finally (fs/delete-tree repo))))))

(deftest ^{:stratum 1} resolve-pr-conflicts-no-conflicts-detected-test
  (testing "If extract-conflict-paths comes back empty (caller
            staged the wrong worktree, or git already cleaned the
            markers), resolve-pr-conflicts! short-circuits with a
            clear dag/err rather than handing an empty conflict-
            input to the resolver — that would fail downstream
            with a less helpful message."
    (let [repo (str (fs/create-temp-dir {:prefix "pr-empty-test-"}))]
      (try
        (run-git! repo "init" "-b" "main")
        (run-git! repo "config" "user.email" "t@t")
        (run-git! repo "config" "user.name" "t")
        (run-git! repo "config" "commit.gpgsign" "false")
        (spit (str repo "/x.txt") "x\n")
        (run-git! repo "add" "x.txt")
        (run-git! repo "commit" "-m" "x")
        (let [resolve-called? (atom false)
              r (sut/resolve-pr-conflicts!
                 {:worktree-path repo
                  :pr            sample-pr
                  :resolve-fn    (fn [_]
                                   (reset! resolve-called? true)
                                   (dag/ok {}))
                  :context       {}})]
          (is (dag/err? r))
          (is (= :no-conflicts-detected (:code (:error r))))
          (is (false? @resolve-called?)
              "the injected resolver was not called — short-circuit
               happened before the dead-end invocation"))
        (finally (fs/delete-tree repo))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} extract-conflict-paths-returns-unmerged-paths-test
  (testing "extract-conflict-paths reads `git diff --name-only
            --diff-filter=U` so an unmerged index surfaces as a
            vector of relative paths. Real-git fixture rather than
            a mock — the filter behaviour is git's, not ours, so a
            mock would just re-encode our own assumption."
    (let [repo (temp-conflict-repo! "conflict.txt")]
      (try
        (let [r (git/extract-conflict-paths repo)]
          (is (dag/ok? r))
          (is (= ["conflict.txt"] (:data r))))
        (finally (fs/delete-tree repo))))))

(deftest ^{:stratum 2} extract-conflict-paths-keeps-paths-verbatim-test
  (testing "given a conflict on a name git C-quotes by default → the path
            names the file in the worktree, not git's quoted form"
    (let [repo (temp-conflict-repo! "say \"hi\".txt")]
      (try
        (let [r (git/extract-conflict-paths repo)]
          (is (dag/ok? r))
          (is (= ["say \"hi\".txt"] (:data r))))
        (finally (fs/delete-tree repo))))))

(deftest ^{:stratum 2} extract-conflict-paths-keeps-whitespace-test
  (testing "given a conflict on a name with leading whitespace, or of
            whitespace only → the path keeps its whitespace"
    (doseq [path [" lead.txt" " "]]
      (let [repo (temp-conflict-repo! path)]
        (try
          (is (= [path] (:data (git/extract-conflict-paths repo))))
          (finally (fs/delete-tree repo)))))))

;------------------------------------------------------------------------------ resolve-pr-conflicts! (orchestrator)
(deftest ^{:stratum 2} resolve-pr-conflicts-happy-path-test
  (testing "End-to-end on a real conflicted worktree with an injected
            resolve-fn that simulates the merge-resolution sub-
            workflow's success contract: writes a clean file, commits,
            returns dag/ok with :commit-sha. resolve-pr-conflicts!
            then push-resolution!s the result. We mock push by
            redef'ing push-resolution! — the real `git push` would
            fail without a configured remote."
    (let [repo (temp-conflict-repo! "conflict.txt")
          mock-resolve (fn [{:keys [worktree-path]}]
                         (spit (str worktree-path "/conflict.txt")
                               "from a\nfrom main\n")
                         (run-git! worktree-path "add" "conflict.txt")
                         (run-git! worktree-path "commit"
                                   "--no-gpg-sign" "--no-verify"
                                   "-m" "resolution")
                         (let [head (:out (shell/sh "git" "-C" worktree-path
                                                    "rev-parse" "HEAD"))]
                           (dag/ok {:commit-sha (str/trim head)
                                    :iterations 1
                                    :resolved?  true})))]
      (with-redefs [git/push-resolution!
                    (fn [_ pr-branch]
                      (dag/ok {:pushed?    true
                               :pushed-sha "fake-sha"
                               :pr-branch  pr-branch}))]
        (try
          (let [r (sut/resolve-pr-conflicts!
                   {:worktree-path repo
                    :pr            sample-pr
                    :resolve-fn    mock-resolve
                    :context       {}})]
            (is (dag/ok? r))
            (is (true? (:resolved? (:data r))))
            (is (= 1 (:iterations (:data r))))
            (is (= "feat/widget" (:pr-branch (:data r)))))
          (finally (fs/delete-tree repo)))))))

(deftest ^{:stratum 2} resolve-pr-conflicts-forwards-resolver-keys-test
  (testing "resolve-pr-conflicts! must hand the resolver exactly the
            keys workflow.merge-resolution/resolve-conflict!
            destructures: :conflict-input, :host-repo,
            :worktree-path, :task-id (UNNAMESPACED). The earlier
            slice mistakenly passed :task/id (namespaced), which
            would silently bind task-id to nil in the resolver and
            land nil in the commit/anomaly metadata — pin the
            contract so a future regression fires here instead."
    (let [repo (temp-conflict-repo! "conflict.txt")
          captured (atom nil)
          mock-resolve (fn [opts]
                         (reset! captured opts)
                         (dag/ok {:commit-sha "fake" :iterations 1
                                  :resolved? true}))]
      (with-redefs [git/push-resolution!
                    (fn [_ pr-branch]
                      (dag/ok {:pushed? true :pushed-sha "x"
                               :pr-branch pr-branch}))]
        (try
          (sut/resolve-pr-conflicts!
           {:worktree-path repo
            :pr            sample-pr
            :resolve-fn    mock-resolve
            :context       {}})
          (let [opts @captured]
            (is (contains? opts :task-id)
                ":task-id (unnamespaced) — what merge-resolution
                 destructures")
            (is (not (contains? opts :task/id))
                "no namespaced :task/id leaked through; that would
                 silently bind task-id to nil in the resolver")
            (is (= "pr-123" (:task-id opts))
                "value carried from conflict-input's :task/id")
            (is (= repo (:worktree-path opts)))
            (is (= repo (:host-repo opts))
                "host-repo collapses to worktree for the lifecycle
                 path — slice 3d may revisit if the layout changes")
            (is (some? (:conflict-input opts))))
          (finally (fs/delete-tree repo)))))))

(deftest ^{:stratum 2} resolve-pr-conflicts-passes-unresolvable-anomaly-through-test
  (testing "When the injected resolver returns the
            :dag-multi-parent-unresolvable terminal anomaly,
            resolve-pr-conflicts! passes it through unchanged so
            the caller can surface it to the human review path the
            same way it would for a comment-loop failure."
    (let [repo (temp-conflict-repo! "conflict.txt")
          terminal {:anomaly/category :anomalies/dag-multi-parent-unresolvable
                    :anomaly/message  "Merge conflict could not be auto-resolved"
                    :resolution/reason :budget-exhausted}
          r (sut/resolve-pr-conflicts!
             {:worktree-path repo
              :pr            sample-pr
              :resolve-fn    (fn [_] terminal)
              :context       {}})]
      (try
        (is (= terminal r)
            "no wrapping/munging — caller sees the original anomaly")
        (finally (fs/delete-tree repo))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.pr-lifecycle.conflict-resolution-test)

  :leave-this-here)
