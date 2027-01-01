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
(ns ai.miniforge.release-executor.push-target-integration-test
  "Real git config, read by the release before each push: a remote group
   named origin, origin with no URL, and a push URL holding a `%` each
   refuse the push, on the host and in the sandbox, and nothing reaches
   either remote. The sandbox's force push names origin and the full
   refspec. Project tests: each builds real repositories and pushes,
   which takes longer than a brick test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! pushed-repo!]]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} shell-executor
  "A TaskExecutor that runs each sandbox command on this machine in DIR,
   with the environment the release's own git starts from: an argv vector
   as it is, a string through sh -c."
  [dir]
  (reify
    dag/TaskExecutor
    (executor-type [_] :local-shell)
    (execute! [_ _env-id command opts]
      (let [argv (if (string? command) ["sh" "-c" command] command)
            r    (apply process/sh {:dir (str dir) :env (merge (release/local-git-env) (:env opts))} argv)]
        (dag/ok {:exit-code (:exit r) :stdout (:out r) :stderr (:err r)})))))

(defn ^{:stratum 0} other-remote!
  "A second bare repository beside the worktree, added as the remote
   `other`. Returns its path."
  [base worktree]
  (let [other (str (fs/path base "other.git"))]
    (git! base "init" "-q" "--bare" other)
    (git! worktree "remote" "add" "other" other)
    other))

(defn ^{:stratum 0} setting
  "A setup step that sets git config key K to V in the worktree."
  [k v]
  (fn [worktree _other] (git! worktree "config" k v)))

(defn ^{:stratum 0} tip
  "Where REPO's `branch` points, or \"\" when it has none."
  [repo]
  (git! repo "rev-parse" "--verify" "-q" (str "refs/heads/" branch)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} pushes
  "Each release push checked, as [label (fn [worktree] result)]."
  [["host push-branch!" #(git/push-branch! % branch)]
   ["host push-branch! with a token" #(git/push-branch! % branch "ghp_test")]
   ["host force-push!" #(git/force-push! % branch nil)]
   ["sandbox push-branch!" #(sandbox/push-branch! (shell-executor %) "env" branch {})]
   ["sandbox force-push!" #(sandbox/force-push! (shell-executor %) "env" branch {})]])

(defn ^{:stratum 1} push-after!
  "Push a new commit from a fresh repository with PUSH!, after SETUP!
   (fn [worktree other]). Returns {:result :origin-moved? :other-got?}."
  [push! setup!]
  (let [{:keys [base worktree remote]} (pushed-repo! "release-push-target-")]
    (try
      (let [other  (other-remote! base worktree)
            before (tip remote)]
        (setup! worktree other)
        (commit-text! worktree "second\n")
        {:result        (push! worktree)
         :origin-moved? (not= before (tip remote))
         :other-got?    (not= "" (tip other))})
      (finally (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-push-is-refused-while-git-config-sets-a-remote-group-named-origin
  (doseq [[label push!] pushes
          [given setup!] [["a group naming another remote" (setting "remotes.origin" "other")]
                          ["a group that names only origin" (setting "remotes.origin" "origin")]
                          ["a group named Origin, in another case" (setting "remotes.Origin" "other")]
                          ["a group in a file the config includes"
                           (fn [worktree _]
                             (let [f (str (fs/path worktree ".git" "groups.cfg"))]
                               (spit f "[remotes]\n\torigin = other\n")
                               (git! worktree "config" "include.path" f)))]]]
    (testing (str label ": given " given " → refused as :origin-group, and neither remote moves. This checks the
                  refusal, which reads the config whatever git's version, not where git would send the push")
      (let [{:keys [result origin-moved? other-got?]} (push-after! push! setup!)]
        (is (= :origin-group (:refusal result)) (str (:error result)))
        (is (not origin-moved?))
        (is (not other-got?))))))

(deftest ^{:stratum 2} test-a-remote-group-with-another-name-leaves-the-push-alone
  (doseq [[label push!] pushes]
    (testing (str label ": given a group named other → the push reaches origin, and other gets nothing")
      (let [{:keys [result origin-moved? other-got?]}
            (push-after! push! (setting "remotes.other" "other"))]
        (is (:success? result) (str (:error result)))
        (is origin-moved?)
        (is (not other-got?))))))

(deftest ^{:stratum 2} test-a-push-is-refused-while-origin-has-no-configured-url
  (doseq [[label push!] pushes
          [given setup!] [["origin's URL removed" (fn [worktree _] (git! worktree "config" "--unset-all" "remote.origin.url"))]
                          ["an empty URL after origin's URL"
                           (fn [worktree other]
                             (fs/create-dirs (fs/path worktree ".git" "remotes"))
                             (spit (str (fs/path worktree ".git" "remotes" "origin")) (str "URL: " other "\n"))
                             (git! worktree "config" "--add" "remote.origin.url" ""))]]]
    (testing (str label ": given " given " → refused as :origin-unconfigured, and neither remote moves")
      (let [{:keys [result origin-moved? other-got?]} (push-after! push! setup!)]
        (is (= :origin-unconfigured (:refusal result)) (str (:error result)))
        (is (not origin-moved?))
        (is (not other-got?))))))

(deftest ^{:stratum 2} test-a-push-is-refused-while-a-push-url-holds-a-percent
  (doseq [[label push!] pushes
          [given setup!] [["a push URL with a %" #(git! %1 "config" "remote.origin.pushurl" (str %2 "%41"))]
                          ["a pushInsteadOf rule that rewrites origin's URL into one with a %"
                           (fn [worktree other]
                             (git! worktree "config" (str "url." other "%41.pushInsteadOf")
                                   (git! worktree "config" "remote.origin.url")))]]]
    (testing (str label ": given " given " → refused as :origin-percent-encoded, and neither remote moves")
      (let [{:keys [result origin-moved? other-got?]} (push-after! push! setup!)]
        (is (= :origin-percent-encoded (:refusal result)) (str (:error result)))
        (is (not origin-moved?))
        (is (not other-got?))))))

(deftest ^{:stratum 2} test-the-read-of-origin-s-tip-is-refused-while-a-remote-group-is-named-origin
  (doseq [[label sha!] [["host remote-branch-sha!" #(git/remote-branch-sha! % branch nil)]
                        ["sandbox remote-branch-sha!" #(sandbox/remote-branch-sha! (shell-executor %) "env" branch {})]]]
    (testing (str label ": given remotes.origin set → refused as :origin-group")
      (let [{:keys [result]} (push-after! sha! (setting "remotes.origin" "other"))]
        (is (= :origin-group (:refusal result)) (str (:error result)))))))

(deftest ^{:stratum 2} test-the-sandbox-pushes-go-to-origin-s-branch-whatever-push-config-names
  (doseq [[label push!] [["sandbox push-branch!" #(sandbox/push-branch! (shell-executor %) "env" branch {})]
                         ["sandbox force-push!" #(sandbox/force-push! (shell-executor %) "env" branch {})]]]
    (testing (str label ": given remote.pushDefault, branch.<b>.pushRemote and remote.origin.push naming elsewhere
                  → origin's branch moves, and other gets nothing")
      (let [{:keys [result origin-moved? other-got?]}
            (push-after! push!
                         (fn [worktree _]
                           (git! worktree "config" "remote.pushDefault" "other")
                           (git! worktree "config" (str "branch." branch ".pushRemote") "other")
                           (git! worktree "config" "remote.origin.push" (str "refs/heads/" branch ":refs/heads/review/" branch))))]
        (is (:success? result) (str (:error result)))
        (is origin-moved?)
        (is (not other-got?))))))
