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
(ns ai.miniforge.gate.git-failed-read-test
  "An error a failed or unfinished read made is marked
   :check/from-failed-read where the read fails, and a check that has a
   call end without exiting keeps only its unmarked errors beside the
   unfinished one. Reads are stubbed; nothing runs."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [ended exited host-ctx]]
            [ai.miniforge.gate.lint]
            [ai.miniforge.gate.lint.base :as base]
            [ai.miniforge.gate.lint.check :as check]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.path-check :as path-check]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check :as stale]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} finding-check
  "A check that reads `git slow` first, then denies with ERRORS."
  [errors]
  (fn [_artifact ctx]
    (git-change/run ctx ["git" "slow"])
    {:passed? false :errors errors}))

(defn- ^{:stratum 0} types
  "The types of RESULT's errors, in order."
  [result]
  (mapv :type (:errors result)))

(defn- ^{:stratum 0} all-in-place
  "A stand-in for `path-check/in-place`: every changed path is a regular,
   singly linked file where it is named, so the linter is given them all
   and no stubbed command checks them."
  [_ctx paths]
  {:in-place (vec paths) :misnamed [] :hard-linked []})

(def ^{:stratum 0} uncovered {:type :lint-uncovered :files ["b.txt"]})

(def ^{:stratum 0} from-failed-read {:type :lint-run :check/from-failed-read true})

(def ^{:stratum 0} kondo {:id :kondo :command ["clj-kondo"] :extensions ["clj"]})

(def ^{:stratum 0} repository-linter {:id :repo-check :command ["repo-check"] :extensions ["clj"] :scope :repository})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-lint-marks-the-errors-a-failed-read-made
  (let [lint (fn [decl changed]
               (with-redefs [git-change/resolve-base (constantly "base")
                             declaration/declaration (constantly decl)
                             declaration/deleted-paths (constantly [])
                             declaration/changed-paths (constantly changed)]
                 (map :check/from-failed-read (:errors (check/check-lint {} host-ctx)))))]
    (testing "given the changed files cannot be listed → the unlisted-changes error is marked"
      (is (= [true] (lint {:status :declared :linters [] :required? true} nil))))
    (testing "given a declaration git cannot read → marked; given an invalid one → not"
      (is (= [true] (lint {:status :unreadable} ["a.clj"])))
      (is (= [nil] (lint {:status :invalid :errors ["bad"]} ["a.clj"])))))
  (let [outcome (fn [export listed]
                  (with-redefs [git-change/run (constantly listed)
                                command/run-linter (constantly (exited 0 ""))]
                    (map :check/from-failed-read
                         (base/outcome host-ctx "base" (delay export) kondo ["src/a.clj"]
                                       (exited 1 "src/a.clj:1:1: bad")))))]
    (testing "given a linter's findings and no base export → its error is marked"
      (is (= [true] (outcome nil "100644 blob 0123\tsrc/a.clj"))))
    (testing "given a base listing git cannot read → marked"
      (is (= [true] (outcome {:tree "/t"} nil))))
    (testing "given the base exported and listed → not marked"
      (is (= [nil] (outcome {:tree "/t"} "100644 blob 0123\tsrc/a.clj"))))))

(deftest ^{:stratum 1} test-a-finding-on-a-file-the-base-lacks-is-not-marked
  (let [entries (fn [out]
                  (with-redefs [git-change/run (fn [_ argv] (when-not (some #{"src/old.clj"} argv) ""))]
                    (base/outcome host-ctx "base" (delay nil) kondo ["src/old.clj" "src/new.clj"] (exited 1 out))))]
    (testing "given findings on a file the base lacks and on one whose base listing git cannot read → an unmarked error with the first, then a marked error with the second"
      (let [[sure other :as all] (entries "src/old.clj:1:1: old finding\nsrc/new.clj:2:1: new finding")]
        (is (= 2 (count all)))
        (is (= [["src/new.clj"] nil] ((juxt :files :check/from-failed-read) sure)))
        (is (str/includes? (:message sure) "new finding"))
        (is (not (str/includes? (:message sure) "old finding")))
        (is (true? (:check/from-failed-read other)))
        (is (str/includes? (:message other) "old finding"))
        (is (not (str/includes? (:message other) "new finding")))))
    (testing "given findings only on a file the base lacks while another file's base listing fails → one unmarked error"
      (is (= [nil] (map :check/from-failed-read (entries "src/new.clj:2:1: new finding")))))
    (testing "given findings only on the file whose base listing fails → one marked error"
      (is (= [true] (map :check/from-failed-read (entries "src/old.clj:1:1: old finding"))))))
  (testing "given findings on a file the base lacks and on one it holds, every read done → one unmarked error with both"
    (with-redefs [git-change/run (fn [_ argv] (if (some #{"src/old.clj"} argv) "100644 blob 0123\tsrc/old.clj" ""))
                  command/run-linter (constantly (exited 0 ""))]
      (let [all (base/outcome host-ctx "base" (delay {:tree "/t"}) kondo ["src/old.clj" "src/new.clj"]
                              (exited 1 "src/old.clj:1:1: old finding\nsrc/new.clj:2:1: new finding"))]
        (is (= [[["src/old.clj" "src/new.clj"] nil]] (map (juxt :files :check/from-failed-read) all)))))))

(deftest ^{:stratum 1} test-a-finding-on-a-file-the-base-holds-stays-marked-while-another-listing-fails
  (testing "given a finding on a file the base holds while another file's base listing fails → one marked error and no repair request"
    (let [head-out "src/held.clj:1:1: held finding"
          listing  #(when (some #{"src/held.clj"} %) "100644 blob 0123\tsrc/held.clj")]
      (with-redefs [git-change/run (fn [_ argv] (listing argv))
                    command/run-linter (constantly (exited 0 ""))]
        (is (= [[["src/held.clj" "src/failed.clj"] true]]
               (map (juxt :files :check/from-failed-read)
                    (base/outcome host-ctx "base" (delay {:tree "/t"}) kondo ["src/held.clj" "src/failed.clj"]
                                  (exited 1 head-out))))))
      (with-redefs [git-change/resolve-base (constantly "base")
                    declaration/declaration (constantly {:status :declared :linters [kondo]})
                    declaration/changed-paths (constantly ["src/held.clj" "src/failed.clj"])
                    path-check/in-place all-in-place
                    command/run-linter (fn [ctx _ _] (if (= "/x/tree" (:execution/worktree-path ctx))
                                                       (exited 0 "")
                                                       (exited 1 head-out)))
                    subprocess/run-bounded (fn [argv _]
                                             (cond (some #{"src/failed.clj"} argv) (ended :timed-out)
                                                   (some #(str/includes? % "checkout-index") argv) (exited 0 "/x")
                                                   :else (exited 0 (or (listing argv) ""))))]
        (is (= [:lint-git-unfinished] (types ((:check (registry/get-gate :lint)) {} host-ctx))))))))

(deftest ^{:stratum 1} test-a-repository-linter-error-is-marked-when-the-base-was-not-compared
  (let [export?  (fn [argv] (some #(str/includes? % "checkout-index") argv))
        listing  (fn [argv] (some #{"src/a.clj" "src/b.clj"} argv))
        done     (fn [argv] (cond (export? argv) (exited 0 "/x")
                                  (listing argv) (exited 0 (str "100644 blob 0123\t" (listing argv)))
                                  :else (exited 0 "")))
        lint     (fn [git]
                   (with-redefs [git-change/resolve-base (constantly "base")
                                 declaration/declaration (constantly {:status :declared :linters [repository-linter]})
                                 declaration/changed-paths (constantly ["src/a.clj" "src/b.clj"])
                                 path-check/in-place all-in-place
                                 declaration/deleted-paths (constantly [])
                                 command/run-linter (fn [ctx _ _] (if (= "/x/tree" (:execution/worktree-path ctx))
                                                                    (exited 0 "")
                                                                    (exited 1 "repository check failed")))
                                 subprocess/run-bounded (fn [argv _] (git argv))]
                     (:errors ((:check (registry/get-gate :lint)) {} host-ctx))))]
    (testing "given a repository linter's error while one base listing times out → the unfinished error alone at the :lint gate"
      (is (= [:lint-git-unfinished] (mapv :type (lint #(if (= "src/b.clj" (listing %)) (ended :timed-out) (done %)))))))
    (testing "given its base export timed out → the unfinished error alone"
      (is (= [:lint-git-unfinished] (mapv :type (lint #(if (export? %) (ended :timed-out) (done %)))))))
    (testing "given every listing and the export done → its error, unmarked"
      (is (= [[:lint-failed nil]] (mapv (juxt :type :check/from-failed-read) (lint done)))))))

(deftest ^{:stratum 1} test-a-base-read-that-exits-outside-its-answers-is-not-a-linter-that-cannot-run
  (let [export?  (fn [argv] (some #(str/includes? % "checkout-index") argv))
        listing  (fn [argv] (some #{"src/a.clj" "src/b.clj"} argv))
        done     (fn [argv] (cond (export? argv) (exited 0 "/x")
                                  (listing argv) (exited 0 (str "100644 blob 0123\t" (listing argv)))
                                  :else (exited 0 "")))
        lint     (fn [git]
                   (with-redefs [git-change/resolve-base (constantly "base")
                                 declaration/declaration (constantly {:status :declared :linters [kondo]})
                                 declaration/changed-paths (constantly ["src/a.clj" "src/b.clj"])
                                 path-check/in-place all-in-place
                                 declaration/deleted-paths (constantly [])
                                 command/run-linter (constantly (exited 1 "could not load the linter's config"))
                                 subprocess/run-bounded (fn [argv _] (git argv))]
                     (mapv (juxt :type (comp boolean :check/unfinished))
                           (:errors ((:check (registry/get-gate :lint)) {} host-ctx)))))]
    (testing "given a run that names none of its files, failing the same way at the base, every read done → the linter cannot run here"
      (is (= [[:lint-failed true]] (lint done))))
    (testing "given the same runs while one base listing exits 128 → the unfinished error alone"
      (is (= [[:lint-git-unfinished true]] (lint #(if (= "src/b.clj" (listing %)) (exited 128 "") (done %))))))
    (testing "given the same runs while the base export exits 1 → the unfinished error alone"
      (is (= [[:lint-git-unfinished true]] (lint #(if (export? %) (exited 1 "") (done %))))))))

(deftest ^{:stratum 1} test-an-unfinished-check-keeps-only-what-completed-reads-found
  (let [slow (fn [argv _] (if (some #{"slow"} argv) (ended :timed-out) (exited 0 "")))
        run  (fn [check] (with-redefs [subprocess/run-bounded slow]
                           (git-change/checked check :lint-git-unfinished :lint/git-unfinished {} host-ctx)))]
    (testing "given an unfinished read, an unmarked and a marked error → the unfinished error and the unmarked one"
      (is (= [:lint-git-unfinished :lint-uncovered] (types (run (finding-check [uncovered from-failed-read]))))))
    (testing "given an unfinished read and only marked errors → the unfinished error alone"
      (is (= [:lint-git-unfinished] (types (run (finding-check [from-failed-read]))))))
    (testing "given a check marked per run whose read did not finish → the unfinished error alone"
      (is (= [:lint-git-unfinished]
             (types (run (partial git-change/marked-per-run (finding-check [{:type :stale-reference}])))))))
    (testing "given stale-references, as registered, finding a reference while a read does not finish → the unfinished error alone"
      (with-redefs [stale/check-stale-references (finding-check [{:type :stale-reference}])
                    subprocess/run-bounded slow]
        (is (= [:stale-references-git-unfinished] (types ((:check (registry/get-gate :stale-references)) {} host-ctx))))))
    (testing "given the :lint gate with findings on a file the base lacks and on one whose base listing does not finish → the unfinished error and the error for the first"
      (with-redefs [git-change/resolve-base (constantly "base")
                    declaration/declaration (constantly {:status :declared :linters [kondo]})
                    declaration/changed-paths (constantly ["src/old.clj" "src/new.clj"])
                    path-check/in-place all-in-place
                    command/run-linter (constantly (exited 1 "src/old.clj:1:1: old finding\nsrc/new.clj:2:1: new finding"))
                    subprocess/run-bounded (fn [argv _] (if (some #{"src/old.clj"} argv) (ended :timed-out) (exited 0 "")))]
        (let [result ((:check (registry/get-gate :lint)) {} host-ctx)]
          (is (= [:lint-git-unfinished :lint-failed] (types result)))
          (is (= ["src/new.clj"] (:files (second (:errors result))))))))
    (testing "given a check marked per run whose reads finished → its error, unmarked"
      (with-redefs [subprocess/run-bounded (constantly (exited 0 ""))]
        (is (= [{:type :stale-reference}]
               (:errors (git-change/checked (partial git-change/marked-per-run (finding-check [{:type :stale-reference}]))
                                            :lint-git-unfinished :lint/git-unfinished {} host-ctx))))))))

(deftest ^{:stratum 1} test-a-base-read-that-does-not-finish-ends-the-base-search
  (let [reads   (atom [])
        resolve (fn [first-read]
                  (reset! reads [])
                  (with-redefs [subprocess/run-bounded (fn [argv _]
                                                         (swap! reads into (filter #(str/ends-with? % "^{commit}")) argv)
                                                         (if (some #{"task-base^{commit}"} argv) first-read (exited 0 "older\n")))]
                    (git-change/resolve-base host-ctx ["task-base" "older-base"])))]
    (testing "given the first candidate's read times out → no base, and the second candidate is not read"
      (is (nil? (resolve (ended :timed-out))))
      (is (= ["task-base^{commit}"] @reads)))
    (testing "given the first candidate names no commit (git's exit 1, given as 3) → the second candidate's commit"
      (is (= "older" (resolve (exited 3 ""))))
      (is (= ["task-base^{commit}" "older-base^{commit}"] @reads))))
  (testing "given the :lint gate whose task base read times out while an older base resolves and lacks the file a finding is on → the unfinished error alone"
    (with-redefs [declaration/declaration (constantly {:status :declared :linters [kondo]})
                  declaration/deleted-paths (constantly [])
                  declaration/changed-paths (constantly ["src/new.clj"])
                  path-check/in-place all-in-place
                  command/run-linter (constantly (exited 1 "src/new.clj:2:1: new finding"))
                  subprocess/run-bounded (fn [argv _]
                                           (cond (some #{"task-base^{commit}"} argv)  (ended :timed-out)
                                                 (some #{"older-base^{commit}"} argv) (exited 0 "older\n")
                                                 :else                                (exited 0 "")))]
      (is (= [:lint-git-unfinished]
             (types ((:check (registry/get-gate :lint)) {:code/base-refs ["task-base" "older-base"]} host-ctx)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
