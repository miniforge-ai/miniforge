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
(ns ai.miniforge.cli.main.commands.pr-checkout-integration-test
  "Checking out and pushing a PR against real local repositories. Most tests
   take over 100 ms, so they run with the integration tests."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout :as sut]
   [ai.miniforge.cli.main.commands.pr-checkout-fixture
    :refer [commit! git head-branch pr-7 with-pr]]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} printed-errors
  "`(run)`'s result and what it printed on stderr."
  [run]
  (let [err (java.io.StringWriter.)
        result (binding [*err* err] (run))]
    {:result result :printed (str err)}))

(defn- ^{:stratum 0} state
  "Where `clone` is: its branch, commit, upstream and notes.txt."
  [clone]
  {:branch   (git clone "branch" "--show-current")
   :commit   (git clone "rev-parse" "HEAD")
   :upstream (git clone "rev-parse" "--abbrev-ref" "@{upstream}")
   :notes    (slurp (str (fs/path clone "notes.txt")))})

(deftest ^{:stratum 0} test-a-remote-url-names-its-repository
  (doseq [url ["https://github.com/o/r.git" "https://github.com/o/r/" "git@github.com:o/r.git"
               "ssh://git@github.com/o/r" "git@work-account:o/r.git"]]
    (testing (str "given " url " → o/r")
      (is (= "o/r" (#'sut/url-repository url))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checkout
  "`checkout-pr!` of the PR in `clone`, and what it printed."
  [clone]
  (printed-errors #(sut/checkout-pr! clone pr-7 head-branch)))

(deftest ^{:stratum 1} test-gh-answers-questions-about-a-pr
  (doseq [[ask field out answer]
          [[sut/gh-pr-cross-repository "isCrossRepository" "true\n" true]
           [sut/gh-pr-cross-repository "isCrossRepository" "false\n" false]
           [sut/gh-pr-cross-repository "isCrossRepository" "null\n" nil]
           [sut/gh-pr-head-branch "headRefName" "feature/hooks\n" "feature/hooks"]
           [sut/gh-pr-head-branch "headRefName" "\n" nil]]
          :let [asked (atom nil)]]
    (testing (str "given gh prints " (pr-str out) " for " field " → " (pr-str answer))
      (with-redefs [process/sh (fn [& call] (reset! asked call) {:exit 0 :out out :err ""})]
        (is (= {:result answer :printed ""} (printed-errors #(ask "." pr-7))))
        (is (= [{:dir "." :env (release/local-git-env)}
                "gh" "pr" "view" "7" "--repo" "github.com/o/r" "--json" field "--jq" (str "." field)]
               @asked)))))
  (doseq [ask [sut/gh-pr-cross-repository sut/gh-pr-head-branch]]
    (testing "given gh fails → nil, and gh's error"
      (with-redefs [process/sh (constantly {:exit 1 :out "" :err "no such PR"})]
        (let [{:keys [result printed]} (printed-errors #(ask "." pr-7))]
          (is (nil? result))
          (is (str/includes? printed "no such PR")))))
    (testing "given gh is not installed → nil, and the reason"
      (with-redefs [process/sh (fn [& _call] (throw (java.io.IOException. "Cannot run program \"gh\"")))]
        (let [{:keys [result printed]} (printed-errors #(ask "." pr-7))]
          (is (nil? result))
          (is (str/includes? printed "Cannot run program")))))))

(deftest ^{:stratum 1} test-a-checkout-that-is-refused-changes-no-branch
  (with-pr
    (fn [{:keys [clone marker]}]
      (doseq [[given config pr branch says]
              [["no PR of that number on origin" nil (assoc pr-7 :number 99) head-branch "refs/pull/99/head"]
               ["a branch origin does not have" nil pr-7 "gone" "refs/heads/gone"]
               ["origin's branch is not at the PR's head" nil pr-7 "main" "not at origin's branch main"]
               ["a PR of another repository" nil (assoc pr-7 :owner "else") head-branch "not else/r"]
               ["a push URL of another repository" ["remote.origin.pushurl" "/tmp/else/r.git"] pr-7 head-branch "not o/r"]
               ["a hook in the repository's config" ["hook.mine.command" "true"] pr-7 head-branch "hook.mine.command"]]]
        (testing (str "given " given " → nil, and the reason")
          (when config (apply git clone "config" config))
          (let [{:keys [result printed]} (printed-errors #(sut/checkout-pr! clone pr branch))]
            (is (nil? result))
            (is (str/includes? printed says)))
          (is (= "main" (git clone "branch" "--format=%(refname:short)")))
          (is (not (fs/exists? marker)))
          (when config (git clone "config" "--unset" (first config))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-pr-is-checked-out-without-running-a-hook
  (with-pr
    (fn [{:keys [clone marker head]}]
      (testing "given no local branch of the PR's name → it is made at the PR's head, tracks origin's, and no hook runs"
        (is (= {:result head-branch :printed ""} (checkout clone)))
        (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
               (state clone)))
        (is (not (fs/exists? marker))))
      (testing "given the repository's name in another case → it is the same repository"
        (is (= head-branch (sut/checkout-pr! clone (assoc pr-7 :owner "O") head-branch)))))))

(deftest ^{:stratum 2} test-a-branch-behind-the-pr-moves-forward
  (doseq [current ["main" head-branch]]
    (with-pr
      (fn [{:keys [clone marker base head]}]
        (git clone "branch" "--no-track" head-branch base)
        (git clone "checkout" "-q" current)
        (testing (str "given a local branch behind the PR, with " current " checked out → branch and files are the PR's, and no hook runs")
          (is (= {:result head-branch :printed ""} (checkout clone)))
          (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
                 (state clone)))
          (is (= "" (git clone "status" "--porcelain")))
          (is (not (fs/exists? marker))))))))

(deftest ^{:stratum 2} test-a-force-pushed-pr-is-checked-out-at-its-new-head
  (with-pr
    (fn [{:keys [clone head]}]
      (testing "given origin's branch was last seen at a commit the PR no longer has → the checkout is at the PR's head"
        (let [old (git clone "-c" "user.name=t" "-c" "user.email=t@example.com"
                       "commit-tree" "-m" "old head" "HEAD^{tree}")]
          (git clone "update-ref" (str "refs/remotes/origin/" head-branch) old)
          (is (= {:result head-branch :printed ""} (checkout clone)))
          (is (= head (git clone "rev-parse" "HEAD"))))))))

(deftest ^{:stratum 2} test-a-clone-of-one-branch-gets-the-pr-s
  (with-pr
    (fn [{:keys [clone head]}]
      (testing "given a clone that tracks only main → the PR is checked out, and a pull finds its branch"
        (git clone "config" "remote.origin.fetch" "+refs/heads/main:refs/remotes/origin/main")
        (is (= {:result head-branch :printed ""} (checkout clone)))
        (is (= head (git clone "rev-parse" "HEAD")))
        (git clone "pull" "-q")))))

(deftest ^{:stratum 2} test-work-in-a-local-branch-is-left-alone
  (with-pr
    (fn [{:keys [clone base]}]
      (testing "given an edit the PR's files would overwrite → nil, git's error, and the edit is kept"
        (git clone "checkout" "-q" "--no-track" "-b" head-branch base)
        (spit (str (fs/path clone "notes.txt")) "my edit")
        (let [{:keys [result printed]} (checkout clone)]
          (is (nil? result))
          (is (str/includes? printed "notes.txt"))
          (is (= "my edit" (slurp (str (fs/path clone "notes.txt")))))))
      (testing "given a local branch with a commit the PR lacks → nil, a message, and the branch still ends at that commit"
        (let [own (commit! clone "own")]
          (git clone "checkout" "-q" "main")
          (let [{:keys [result printed]} (checkout clone)]
            (is (nil? result))
            (is (str/includes? printed head-branch))
            (is (= own (git clone "rev-parse" (str "refs/heads/" head-branch))))
            (is (= "main" (git clone "branch" "--show-current")))))))))

(deftest ^{:stratum 2} test-a-push-updates-the-pr-s-branch-and-runs-no-hook
  (with-pr
    (fn [{:keys [origin clone marker base]}]
      (let [push #(printed-errors (fn [] (sut/push! clone pr-7 head-branch)))]
        (git clone "checkout" "-q" "main")
        (commit! clone "work on main")
        (checkout clone)
        (testing "given defaults that name another remote and every branch → only the PR's branch on origin moves, and no hook ran"
          (git clone "remote" "add" "elsewhere" "/tmp/else/r.git")
          (git clone "config" "remote.pushDefault" "elsewhere")
          (git clone "config" "push.default" "matching")
          (let [fix (commit! clone "fix")]
            (is (= {:result true :printed ""} (push)))
            (is (= fix (git origin "rev-parse" (str "refs/heads/" head-branch))))
            (is (= base (git origin "rev-parse" "refs/heads/main")))
            (is (not (fs/exists? marker)))))
        (testing "given a hook the repository's config gained since → false, and its name"
          (git clone "config" "hook.mine.command" "true")
          (let [{:keys [result printed]} (push)]
            (is (false? result))
            (is (str/includes? printed "hook.mine.command")))
          (git clone "config" "--unset" "hook.mine.command"))
        (testing "given an origin that is gone → false, and git's error"
          (fs/delete-tree origin)
          (let [{:keys [result printed]} (push)]
            (is (false? result))
            (is (str/includes? printed "r.git"))))
        (testing "given a directory that is gone → false, and the reason"
          (let [{:keys [result printed]} (printed-errors #(sut/push! (str clone "-gone") pr-7 head-branch))]
            (is (false? result))
            (is (str/includes? printed "clone-gone"))))))))
