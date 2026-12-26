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
(ns ai.miniforge.pr-lifecycle.conflict-resolution-push-integration-test
  "The resolution of a PR's merge conflicts reaches origin only as one
   merge the fix gates passed, by its id.
   Project tests: they build repositories and run git against them."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! marker-script! pushed-repo! with-global-config]]
   [ai.miniforge.pr-lifecycle.conflict-resolution :as conflict-resolution]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.fix-objects-fixtures :refer [fake-credential]]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} base-branch
  "The branch the pull request merges into."
  "develop")

(def ^{:private true :stratum 0} base-file
  "The text of b.txt, a file only the base branch has."
  "b\n")

(def ^{:private true :stratum 0} resolved-text
  "a.txt with both sides' lines, as a resolver leaves it."
  "feature\nbase\n")

(def ^{:private true :stratum 0} fake-key
  "The key id that AWS's documentation uses as its example."
  "AKIAIOSFODNN7EXAMPLE")

(defn- ^{:stratum 0} commit-file!
  "Write `text` to `path` in `worktree`, commit everything there, as the
   resolver's commit does, and return the commit."
  [worktree path text]
  (spit (str (fs/path worktree path)) text)
  (git! worktree "add" "-A")
  (git! worktree "commit" "-q" "-m" path)
  (git! worktree "rev-parse" "HEAD"))

(defn- ^{:stratum 0} on-origin
  "The commit the PR branch names on origin."
  [{:keys [remote]}]
  (git! remote "rev-parse" (str "refs/heads/" branch)))

(defn- ^{:stratum 0} resolve!
  "Resolve the conflict of `repo` with `resolver`, a function of the
   worktree that commits a resolution and returns its id."
  [{:keys [worktree pr]} resolver]
  (conflict-resolution/resolve-pr-conflicts!
   {:worktree-path worktree
    :pr            pr
    :resolve-fn    (fn [_] (dag/ok {:commit-sha (resolver worktree) :iterations 1}))}))

(defn- ^{:stratum 0} rewritten-twice
  "Settings that rewrite origin's address to `remote`, and `remote`, when
   git is given it, to one that needs the transport helper probe."
  [remote _program]
  {"remote.origin.url" "once:" (str "url." remote ".insteadOf") "once:" "url.probe::.insteadOf" remote})

(defn- ^{:stratum 0} refusal
  "The error code of failed `result`, once its message names `sha`."
  [result sha]
  (when (str/includes? (get-in result [:error :message]) (str sha))
    (get-in result [:error :code])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} move-base!
  "A new commit on origin's base branch, on top of `base-sha`."
  [{:keys [worktree]} base-sha]
  (let [tree (git! worktree "rev-parse" (str base-sha "^{tree}"))
        sha  (git! worktree "commit-tree" tree "-p" base-sha "-m" "later")]
    (git! worktree "push" "-q" "origin" (str sha ":refs/heads/" base-branch))))

(defn- ^{:stratum 1} with-conflict
  "Call `f` with a `pushed-repo!` whose worktree is in the middle of a
   merge of the base branch into the PR branch, with a conflict in a.txt
   and b.txt, holding `base-text`, taken from the base, and :pr, the PR
   as `conflict-resolution/resolve-pr-conflicts!` takes it. The global
   config allows a push to a repository on this machine, as origin is.
   The repositories are deleted afterwards."
  [base-text f]
  (let [{:keys [base worktree] :as repo} (pushed-repo! "resolution-push-")]
    (try
      (git! worktree "checkout" "-q" "-b" base-branch)
      (commit-text! worktree "base\n")
      (let [base-sha (commit-file! worktree "b.txt" base-text)]
        (git! worktree "push" "-q" "origin" base-branch)
        (git! worktree "checkout" "-q" branch)
        (let [head-sha (commit-text! worktree "feature\n")]
          (git! worktree "push" "-q" "origin" branch)
          (process/shell {:dir worktree :continue true :out :string :err :string}
                         "git" "merge" "--no-edit" base-sha)
          (with-global-config repo {"protocol.file.allow" "always"}
            #(f (assoc repo :pr {:pr/id 1 :pr/branch branch :pr/base base-branch
                                 :pr/head-sha head-sha :pr/base-sha base-sha})))))
      (finally (fs/delete-tree base)))))

(defn- ^{:stratum 1} resolution!
  "Commit `resolved-text` as the resolution of the merge in `worktree`."
  [worktree]
  (commit-file! worktree "a.txt" resolved-text))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-resolution-the-gates-pass-is-pushed-test
  (doseq [[given arrange!] {"a base branch still at the commit merged" (constantly nil)
                            "a base branch that moved on meanwhile"    #(move-base! % (get-in % [:pr :pr/base-sha]))}]
    (testing (str "given " given " → origin's PR branch is the merge, with both sides' lines and the base's file")
      (with-conflict base-file
        (fn [{:keys [remote pr] :as repo}]
          (arrange! repo)
          (let [{:keys [ok? data]} (resolve! repo resolution!)
                sha                (on-origin repo)]
            (is ok?)
            (is (= {:resolved? true :pushed? true :pushed-sha sha :pr-branch branch :iterations 1} data))
            (is (= (str (:pr/head-sha pr) " " (:pr/base-sha pr)) (git! remote "show" "-s" "--format=%P" sha)))
            (is (= (str/trim resolved-text) (git! remote "show" (str sha ":a.txt"))))
            (is (= "b" (git! remote "show" (str sha ":b.txt"))))))))))

(deftest ^{:stratum 2} what-the-base-already-holds-is-not-the-resolution-s-test
  (testing "given a base branch whose file holds a credential-shaped line → a resolution that leaves it alone is pushed"
    (with-conflict (str base-file fake-credential "\n")
      (fn [repo]
        (let [{:keys [ok? data]} (resolve! repo resolution!)]
          (is ok?)
          (is (= (:pushed-sha data) (on-origin repo))))))))

(deftest ^{:stratum 2} a-resolution-a-gate-refuses-stays-local-test
  (doseq [[given secret path text] [["a credential" fake-credential "a.txt" (str resolved-text fake-credential "\n")]
                                    ["a literal with a key in it, which cannot be read" fake-key "c.edn" (str "#uuid \"" fake-key "\"")]]]
    (testing (str "given a resolution that adds " given " → it is refused, stays in the worktree, and origin keeps the PR's head; the error does not repeat the secret")
      (with-conflict base-file
        (fn [{:keys [worktree pr] :as repo}]
          (let [result (resolve! repo #(commit-file! % path text))]
            (is (= :fix-rejected (refusal result (git! worktree "rev-parse" "HEAD"))))
            (is (not (str/includes? (pr-str result) secret)))
            (is (= (:pr/head-sha pr) (on-origin repo)))))))))

(deftest ^{:stratum 2} a-commit-that-is-not-the-merge-is-refused-test
  (doseq [[given resolver] {"a commit on top of the resolution" #(do (resolution! %) (commit-file! % "c.txt" "c\n"))
                            "a merge of another commit"         #(do (git! % "merge" "--abort")
                                                                     (git! % "merge" "-q" "-s" "ours" "--no-edit"
                                                                           (git! % "commit-tree" "HEAD^{tree}" "-m" "other"))
                                                                     (git! % "rev-parse" "HEAD"))
                            "no commit named"                   (constantly nil)}]
    (testing (str "given " given " → it is refused, and origin keeps the PR's head")
      (with-conflict base-file
        (fn [{:keys [pr] :as repo}]
          (is (= :unexpected-parents (refusal (resolve! repo resolver) nil)))
          (is (= (:pr/head-sha pr) (on-origin repo))))))))

(deftest ^{:stratum 2} a-pr-branch-that-moved-is-not-overwritten-test
  (testing "given origin's PR branch at a later commit → the push is refused, and that commit stays"
    (with-conflict base-file
      (fn [{:keys [worktree remote pr] :as repo}]
        (let [head  (:pr/head-sha pr)
              later (git! worktree "commit-tree" (str head "^{tree}") "-p" head "-m" "later")]
          (git! worktree "push" "-q" remote (str later ":refs/heads/" branch))
          (is (= :push-failed (refusal (resolve! repo resolution!) (git! worktree "rev-parse" "HEAD"))))
          (is (= later (on-origin repo))))))))

(deftest ^{:stratum 2} a-hook-in-the-config-is-refused-before-the-gates-test
  (testing "given a hook that the checkout's config has defined since the resolution's commit → the push is refused, and the gates' own git commands did not run it"
    (with-conflict base-file
      (fn [{:keys [base worktree pr] :as repo}]
        (let [marker   (str (fs/path base "hook-ran"))
              resolver (fn [worktree]
                         (let [sha (resolution! worktree)]
                           (git! worktree "config" "hook.marker.command" (str "touch '" marker "'"))
                           (git! worktree "config" "hook.marker.event" "post-index-change")
                           sha))
              result   (resolve! repo resolver)]
          (is (= :push-failed (refusal result (git! worktree "rev-parse" "HEAD"))))
          (is (not (fs/exists? marker)))
          (is (= (:pr/head-sha pr) (on-origin repo))))))))

(deftest ^{:stratum 2} only-the-operator-picks-what-the-push-runs-test
  (doseq [[since step] [["the resolution's commit" :commit] ["the gates started" :gates] ["the push's store was made" :store]]
          [given global config expected]
          [["names the program that takes a push" {} (fn [_ program] {"remote.origin.receivepack" program}) [:git-program-refused false]]
           ["has a push need a transport helper" {} (fn [remote _] {"url.probe::.pushInsteadOf" remote}) [:git-program-refused false]]
           ["says never to push to a repository on this machine" {} (constantly {"protocol.file.allow" "never"}) [:git-program-refused false]]
           ["has origin's address, rewritten twice, need one" {} rewritten-twice [:git-program-refused false]]
           ["does so, with a helper the global config allows" {"protocol.probe.allow" "always"} rewritten-twice [nil true]]]]
    (testing (str "given a repository config that since " since " " given " → it runs only if the operator allows it")
      (with-conflict base-file
        (fn [{:keys [base worktree remote] :as repo}]
          (let [marker       (str (fs/path base "program-ran"))
                program      (str (fs/path base "git-remote-probe"))
                change-at!   #(when (= step %) (doseq [[k v] (config remote program)] (git! worktree "config" k v)))
                resolver     #(let [sha (resolution! %)] (change-at! :commit) sha)
                check-fix    fix-loop/check-fix
                write-store! fix-head/write-store!]
            (marker-script! program marker)
            (with-redefs [fix-loop/check-fix (fn [& args] (change-at! :gates) (apply check-fix args))
                          fix-head/write-store! (fn [& args] (let [store (apply write-store! args)] (change-at! :store) store))]
              (let [result (with-global-config repo global #(resolve! repo resolver))]
                (is (= expected [(get-in result [:error :code]) (fs/exists? marker)]))))))))))

(deftest ^{:stratum 2} the-push-makes-no-refs-from-a-bundle-test
  (testing "given a config that has a fetch read a bundle first → the resolution is pushed, and no ref comes from the bundle"
    (with-conflict base-file
      (fn [{:keys [base worktree] :as repo}]
        (let [bundle (str (fs/path base "bundle"))]
          (git! worktree "bundle" "create" "-q" bundle branch)
          (git! worktree "config" "fetch.bundleURI" bundle)
          (is (dag/ok? (resolve! repo resolution!)))
          (is (= "" (git! worktree "for-each-ref" "refs/bundles"))))))))

(deftest ^{:stratum 2} no-hook-runs-for-the-push-test
  (testing "given a pre-push and a reference-transaction hook in the checkout → neither runs"
    (with-conflict base-file
      (fn [{:keys [base worktree] :as repo}]
        (let [marker (str (fs/path base "hook-ran"))]
          (doseq [hook ["pre-push" "reference-transaction"]]
            (marker-script! (fs/path worktree ".git" "hooks" hook) marker))
          (is (dag/ok? (resolve! repo resolution!)))
          (is (not (fs/exists? marker))))))))
