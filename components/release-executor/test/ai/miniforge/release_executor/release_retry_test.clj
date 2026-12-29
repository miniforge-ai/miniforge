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
(ns ai.miniforge.release-executor.release-retry-test
  "A release that runs again for the same run (phase retry or resume) must
   find its branch and PR, not make new ones. Regression: the branch name
   came from the releaser or a random suffix, an existing name got a
   timestamp appended, and only gh's \"already exists\" error led to PR
   reuse, so a second release opened a second PR."
  (:require
   [ai.miniforge.release-executor.fake-remote :as remote]
   [ai.miniforge.release-executor.metadata :as metadata]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} release-meta
  "The releaser's metadata, including a branch name of its own choosing."
  {:release/branch-name "feature/releaser-chosen"
   :release/commit-message "feat: add the feature"
   :release/pr-title "feat: add the feature"
   :release/pr-body "## Summary\nAdds the feature"})

(deftest ^{:stratum 0} release-branch-name-test
  (let [run (random-uuid)
        name (metadata/release-branch-name run nil "Add the feature. More text")]
    (testing "the same run and task give the same branch"
      (is (= name (metadata/release-branch-name run nil "Add the feature. More text"))))
    (testing "another run or task gives another branch"
      (is (not= name (metadata/release-branch-name (random-uuid) nil "Add the feature")))
      (is (not= name (metadata/release-branch-name run "task-2" "Add the feature"))))
    (testing "a safe git branch name"
      (is (re-matches #"mf/[a-z0-9-]+-[0-9a-f]{8}" name)))))

(deftest ^{:stratum 0} branch-name-never-carries-a-token-test
  (let [token "ghp_abcdefghijklmnopqrstuvwxyz0123456789"]
    (is (not (str/includes? (metadata/release-branch-name (random-uuid) nil (str token " fix the build"))
                            "abcdefghijklmnopqrstuvwxyz0123456789")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} release!
  "Release run `run-id` against the fake remote `state`."
  [state run-id]
  (pipeline/execute-release-phase
   {:workflow/artifacts [] :workflow/spec {:spec/description "Add the feature"}}
   {:executor (remote/executor state) :environment-id "fake-env"
    :worktree-path "/tmp/wt" :create-pr? true :provenance {:workflow run-id}
    :effect-store-dir (:effect-store-dir @state)}
   {:release-meta release-meta}))

(deftest ^{:stratum 1} resumed-attempt-under-a-new-run-id-reuses-the-branch-test
  (testing "the branch is keyed on the run's lineage (:origin), not the attempt id"
    (let [state  (atom (remote/initial-state))
          origin (random-uuid)
          attempt (fn [run-id]
                    (pipeline/execute-release-phase
                     {:workflow/artifacts [] :workflow/spec {:spec/description "Add the feature"}}
                     {:executor (remote/executor state) :environment-id "fake-env"
                      :worktree-path "/tmp/wt" :create-pr? true
                      :provenance {:workflow run-id :origin origin}
                      :effect-store-dir (:effect-store-dir @state)}
                     {:release-meta release-meta}))
          a (attempt (random-uuid))
          b (attempt (random-uuid))]
      (is (= (get-in a [:metrics :branch]) (get-in b [:metrics :branch])))
      (is (= 1 (count (:prs @state)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} second-release-of-a-run-reuses-branch-and-pr-test
  (let [state  (atom (remote/initial-state))
        run-id (random-uuid)
        once   (release! state run-id)
        twice  (release! state run-id)]
    (is (:success? once))
    (is (:success? twice))
    (is (= 1 (count (:prs @state))) "one PR for the run")
    (is (= 1 (count (:pushed @state))) "one branch pushed")
    (is (= (get-in once [:metrics :pr-url]) (get-in twice [:metrics :pr-url])))
    (is (= (get-in once [:metrics :branch]) (get-in twice [:metrics :branch])))
    (is (not= "feature/releaser-chosen" (get-in once [:metrics :branch]))
        "the branch is the run's, not the releaser's")))

(deftest ^{:stratum 2} different-runs-get-different-branches-test
  (let [state (atom (remote/initial-state))
        a     (release! state (random-uuid))
        _     (swap! state assoc :head "main" :dirty? true)
        b     (release! state (random-uuid))]
    (is (not= (get-in a [:metrics :branch]) (get-in b [:metrics :branch])))
    (is (= 2 (count (:prs @state))))))

(deftest ^{:stratum 2} closed-pr-is-not-replaced-test
  (testing "a branch whose PR was closed fails the release instead of opening another"
    (let [state  (atom (remote/initial-state))
          run-id (random-uuid)
          _      (release! state run-id)
          _      (swap! state update-in [:prs 0] assoc :state "CLOSED")
          again  (release! state run-id)]
      (is (not (:success? again)))
      (is (= :pr-closed (-> again :errors first :type)))
      (is (= 1 (count (:prs @state)))))))

(deftest ^{:stratum 2} another-forks-pr-is-not-the-releases-test
  (testing "given a fork's PR from a branch of the release's name, whatever its state →
            the release opens its own PR and does not report the fork's"
    (doseq [pr-state ["OPEN" "CLOSED" "MERGED"]]
      (let [state  (atom (remote/initial-state))
            run-id (random-uuid)
            branch (metadata/release-branch-name run-id nil "Add the feature")
            fork   {:number 1 :url "https://github.com/o/r/pull/1" :state pr-state :head branch
                    :head-sha "sha-fork" :fork-owner "forker" :base "main"}
            _      (swap! state update :prs conj fork)
            once   (release! state run-id)
            again  (release! state run-id)]
        (testing pr-state
          (is (:success? once))
          (is (= branch (get-in once [:metrics :branch])) "precondition: the fork's branch has the release's name")
          (is (= "https://github.com/o/r/pull/2" (get-in once [:metrics :pr-url])))
          (is (= "https://github.com/o/r/pull/2" (get-in again [:metrics :pr-url])) "a retry finds its own")
          (is (= 2 (count (:prs @state))) "the fork's and the release's")
          (is (not-any? #(str/includes? % "gh pr edit 1") (:log @state)) "the fork's PR is not edited"))))))

(deftest ^{:stratum 2} a-forks-merged-pr-does-not-stand-for-an-empty-release-test
  (testing "given nothing to release and a fork's merged PR at HEAD's commit → no files to stage"
    (let [state  (atom (assoc (remote/initial-state) :dirty? false :merged-into-base? true))
          run-id (random-uuid)
          branch (metadata/release-branch-name run-id nil "Add the feature")
          _      (swap! state update :prs conj {:number 1 :url "https://github.com/o/r/pull/1" :state "MERGED"
                                                :head branch :head-sha "sha-0" :fork-owner "forker"
                                                :base "main"})
          r      (release! state run-id)]
      (is (not (:success? r)))
      (is (= :no-files-to-stage (-> r :errors first :type))))))

(deftest ^{:stratum 2} merged-pr-is-reused-only-for-its-own-commit-test
  (let [state  (atom (remote/initial-state))
        run-id (random-uuid)
        once   (release! state run-id)
        _      (swap! state update-in [:prs 0] assoc :state "MERGED")]
    (testing "the same commit: the merged PR is the release"
      (let [again (release! state run-id)]
        (is (:success? again))
        (is (= (get-in once [:metrics :pr-url]) (get-in again [:metrics :pr-url])))))
    (testing "a new commit on the branch: no PR holds it, so the release fails"
      (swap! state assoc :dirty? true)
      (let [again (release! state run-id)]
        (is (not (:success? again)))
        (is (= :pr-merged (-> again :errors first :type)))
        (is (= 1 (count (:prs @state))))))))

(deftest ^{:stratum 2} retry-after-the-pr-merged-test
  (testing "the PR merged and the base now holds the release: a retry finds the
            merged PR at HEAD, reports it, and changes nothing"
    (let [state  (atom (remote/initial-state))
          run-id (random-uuid)
          once   (release! state run-id)
          _      (swap! state #(-> % (update-in [:prs 0] assoc :state "MERGED")
                                   (assoc :merged-into-base? true :log [])))
          again  (release! state run-id)]
      (is (:success? again))
      (is (= (get-in once [:metrics :pr-url]) (get-in again [:metrics :pr-url])))
      (is (= 1 (count (:prs @state))))
      (is (not-any? #(str/includes? % "--amend") (:log @state))
          "no PR-doc amend onto a merged branch"))))

(deftest ^{:stratum 2} retry-after-a-merge-with-github-down-test
  (testing "a failed lookup is reported as such, not as an empty worktree"
    (let [state  (atom (remote/initial-state))
          run-id (random-uuid)
          _      (release! state run-id)
          _      (swap! state #(-> % (update-in [:prs 0] assoc :state "MERGED")
                                   (assoc :merged-into-base? true :gh-down? true)))
          again  (release! state run-id)]
      (is (not (:success? again)))
      (is (= :pr-lookup-failed (-> again :errors first :type))))))
