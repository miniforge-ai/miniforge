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
  "Checking out and pushing a PR against real local repositories. Each test
   takes over 100 ms, so they run with the integration tests."
  (:require
   [ai.miniforge.cli.main.commands.pr-checkout :as sut]
   [ai.miniforge.cli.main.commands.pr-checkout-fixture
    :refer [commit! git head-branch with-pr]]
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checkout
  "`checkout-pr!` of PR `number` in `clone`, and what it printed."
  [clone number]
  (printed-errors #(sut/checkout-pr! clone number (constantly head-branch))))

(deftest ^{:stratum 1} test-gh-tells-whether-a-pr-is-from-a-fork
  (doseq [[given answer] {{:exit 0 :out "true\n" :err ""}   true
                          {:exit 0 :out "false\n" :err ""}  false
                          {:exit 0 :out "null\n" :err ""}   nil
                          {:exit 1 :out "" :err "no such PR"} nil}]
    (testing (str "given gh answers " given " → " (pr-str answer))
      (let [{:keys [result printed]} (with-redefs [process/sh (constantly given)]
                                       (printed-errors #(sut/gh-pr-cross-repository "." 7)))]
        (is (= answer result))
        (is (= (= 1 (:exit given)) (str/includes? printed "no such PR")))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-pr-is-checked-out-without-running-its-hooks
  (with-pr
    (fn [{:keys [clone marker head]}]
      (testing "given no local branch of the PR's name → it is made at the PR's head, tracks origin's, and no hook runs"
        (is (= {:result head-branch :printed ""} (checkout clone 7)))
        (is (= {:branch head-branch :commit head :upstream (str "origin/" head-branch) :notes "head"}
               (state clone)))
        (is (not (fs/exists? marker)))))))

(deftest ^{:stratum 2} test-a-branch-behind-the-pr-moves-forward
  (doseq [current ["main" head-branch]]
    (with-pr
      (fn [{:keys [clone marker base head]}]
        (git clone "branch" "--no-track" head-branch base)
        (git clone "checkout" "-q" current)
        (testing (str "given a local branch behind the PR, with " current " checked out → branch and files are the PR's, and no hook runs")
          (is (= {:result head-branch :printed ""} (checkout clone 7)))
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
          (is (= {:result head-branch :printed ""} (checkout clone 7)))
          (is (= head (git clone "rev-parse" "HEAD"))))))))

(deftest ^{:stratum 2} test-a-checkout-that-cannot-be-made-says-why
  (with-pr
    (fn [{:keys [clone base]}]
      (testing "given no PR of that number on origin → nil, and git's error"
        (let [{:keys [result printed]} (checkout clone 99)]
          (is (nil? result))
          (is (str/includes? printed "refs/pull/99/head"))))
      (testing "given no answer about the PR's branch → nil, and a message"
        (let [{:keys [result printed]} (printed-errors #(sut/checkout-pr! clone 7 (constantly nil)))]
          (is (nil? result))
          (is (str/includes? printed "#7"))))
      (testing "given an edit the PR's files would overwrite → nil, git's error, and the edit is kept"
        (git clone "checkout" "-q" "-b" head-branch base)
        (spit (str (fs/path clone "notes.txt")) "my edit")
        (let [{:keys [result printed]} (checkout clone 7)]
          (is (nil? result))
          (is (str/includes? printed "notes.txt"))
          (is (= "my edit" (slurp (str (fs/path clone "notes.txt"))))))))))

(deftest ^{:stratum 2} test-a-branch-with-its-own-commit-is-left-alone
  (with-pr
    (fn [{:keys [clone base]}]
      (testing "given a local branch with a commit the PR lacks → nil, a message, and the branch still ends at that commit"
        (git clone "checkout" "-q" "--no-track" "-b" head-branch base)
        (let [own (commit! clone "own")]
          (git clone "checkout" "-q" "main")
          (let [{:keys [result printed]} (checkout clone 7)]
            (is (nil? result))
            (is (str/includes? printed head-branch))
            (is (= own (git clone "rev-parse" (str "refs/heads/" head-branch))))
            (is (= "main" (git clone "branch" "--show-current")))))))))

(deftest ^{:stratum 2} test-a-push-runs-no-hook
  (with-pr
    (fn [{:keys [origin clone marker]}]
      (checkout clone 7)
      (testing "given a commit on the PR's branch → origin has it, and no hook ran"
        (let [fix (commit! clone "fix")]
          (is (= {:result true :printed ""} (printed-errors #(sut/push! clone))))
          (is (= fix (git origin "rev-parse" (str "refs/heads/" head-branch))))
          (is (not (fs/exists? marker)))))
      (testing "given an origin that is gone → false, and git's error"
        (fs/delete-tree origin)
        (let [{:keys [result printed]} (printed-errors #(sut/push! clone))]
          (is (false? result))
          (is (str/includes? printed "origin.git"))))
      (testing "given a directory that is gone → false, and the reason"
        (let [{:keys [result printed]} (printed-errors #(sut/push! (str clone "-gone")))]
          (is (false? result))
          (is (str/includes? printed "clone-gone")))))))
