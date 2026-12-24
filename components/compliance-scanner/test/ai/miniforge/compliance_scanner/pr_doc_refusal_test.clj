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
(ns ai.miniforge.compliance-scanner.pr-doc-refusal-test
  "A rule's PR doc is written in the repo under a one-segment name, and a
   rule whose PR doc is not written opens no PR and keeps no fix. A dirty
   tree gets no fix. Git and gh are recorded rather than run; the links
   point into the fixture (`repo-write-fixtures`)."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [ai.miniforge.compliance-scanner.execute-git :as git]
            [ai.miniforge.compliance-scanner.execute-patch :as patch]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [ai.miniforge.compliance-scanner.repo-write-fixtures :as fx]
            [ai.miniforge.compliance-scanner.symlink :as symlink]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private doc-path
  "The PR doc path of the fixture rule on the date `run-execute` fixes."
  "docs/pull-requests/2026-01-01-fix-210-nil-safe-map-access.md")

(defn- ^{:stratum 0} task
  "A plan task fixing the violation in `file` (default regular.clj), for
   rule `rule-id` (default :std/clojure) with `category` and `title`."
  ([category title] (task category title "regular.clj" :std/clojure))
  ([category title file rule-id]
   {:task/id (random-uuid) :task/deps #{} :task/file file :task/rule-id rule-id
    :task/violations [{:rule/id rule-id :rule/category category :rule/title title
                       :file file :line 2 :current "(or (:timeout m) 5000)"
                       :suggested "(get m :timeout 5000)" :auto-fixable? true}]}))

(defn- ^{:stratum 0} refused-as
  "`[<file> <reason>]` of each refusal in `execute!` result `result`."
  [result]
  (mapv (comp (juxt :file :reason) :anomaly/data) (:files-refused result)))

(defn- ^{:stratum 0} cut-short!
  "Empty `file` under `root`, as a write that fails part way on a full disk
   (ENOSPC) can leave it, and return the `:io-error` `symlink/io-fault`
   gives for that failure."
  [root file]
  (spit (io/file root file) "")
  (#'symlink/io-fault file (java.io.IOException. "No space left on device")))

(deftest ^{:stratum 0} pr-doc-filename-is-one-segment-test
  (with-redefs [pr-doc/today-str (constantly "2026-01-01")]
    (doseq [[category title] [["../../outside" "Nil-safe map access"]
                              ["210" "../../x/y"]
                              ["a/b\\c" ".hidden/../title"]
                              [".." ".."]]]
      (testing (pr-str [category title])
        (let [path (pr-doc/pr-doc-filename category title)
              file (subs path (count "docs/pull-requests/"))]
          (is (str/starts-with? path "docs/pull-requests/2026-01-01-fix-"))
          (is (str/ends-with? file ".md"))
          (is (not-any? #(str/includes? file %) ["/" "\\" ".."]))
          (is (not (str/starts-with? file "."))))))))

(defn- ^{:stratum 0} run-execute
  "Run `execute!` over `tasks` with the date fixed, the tree clean, each
   file write recorded as `[:write <file>]`, and git and gh recorded rather
   than run. `stubs`, vars to fns, replace more. Returns
   `{:result <execute! result> :calls [[<arg> ...] ...]}`."
  ([repo tasks] (run-execute repo tasks {}))
  ([repo tasks stubs]
   (let [calls (atom []) write symlink/write-in-repo!]
     (with-redefs-fn (merge {#'pr-doc/today-str          (constantly "2026-01-01")
                             #'git/clean-tree?           (constantly true)
                             #'git/reset-to-origin-main! (fn [& _] nil)
                             #'git/create-rule-branch!   (fn [& _] nil)
                             #'git/start-ref             (fn [_] [:branch "main"])
                             #'git/return-to!            (fn [& _] true)
                             #'git/git!                  (fn [_ & args] (swap! calls conj (vec args)) "")
                             #'shell/sh                  (fn [& args] (swap! calls conj (vec args))
                                                           {:exit 0 :out "https://example.invalid/pull/1\n"})
                             #'symlink/write-in-repo!    (fn [root file text]
                                                           (swap! calls conj [:write file])
                                                           (write root file text))}
                            stubs)
       #(hash-map :result (scanner/execute! {:dag-tasks tasks} repo) :calls @calls)))))

(deftest ^{:stratum 0} clean-tree-reads-tracked-changes-only-test
  (doseq [[status clean?] [[{:exit 0 :out ""} true]
                           [{:exit 0 :out " M regular.clj\n"} false]
                           [{:exit 128 :out ""} false]]]
    (let [seen (atom nil)]
      (with-redefs [git/git! (fn [_ & args] (reset! seen args) status)]
        (is (= clean? (git/clean-tree? "/r")) (pr-str status))
        (is (= ["status" "--porcelain" "--untracked-files=no"] @seen))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-cut-short!
  "A `symlink/write-in-repo!` stub for `run-execute`: while the atom `left`
   is above 0, a write of `file` counts it down and is cut short
   (`cut-short!`). Every other write goes to `write`."
  [write file left root f text]
  (if (and (= file f) (<= 0 (swap! left dec)))
    (cut-short! root f)
    (write root f text)))

(deftest ^{:stratum 1} a-linked-pr-doc-path-opens-no-pr-test
  (doseq [[label rel kind] [["docs/pull-requests is a link" "docs/pull-requests" :dir]
                            ["docs, a directory further up, is a link" "docs" :dir]
                            ["the PR doc itself is a link" doc-path :file]]]
    (testing label
      (fx/with-fixture
        (fn [{:keys [repo outside]}]
          (fx/link! repo rel (fx/link-target outside kind))
          (let [before                 (fx/tree outside)
                {:keys [result calls]} (run-execute repo [(task "210" "Nil-safe map access")])]
            (is (= before (fx/tree outside)) "nothing is made or written outside the repo")
            (is (= [] (:prs result)))
            (is (= [0 0] [(:violations-fixed result) (:files-changed result)]))
            (is (= [[doc-path :symlink]] (refused-as result)))
            (is (= [] calls) "the path is refused before any file is patched; no git or gh runs")))))))

(deftest ^{:stratum 1} a-doc-refused-after-patching-restores-the-files-test
  (testing "a link the path check misses is refused by the write; each patched file, named as a
            git pathspec would read it, gets its text back by a write, not git, and the files
            those pathspecs would match are untouched"
    (fx/with-fixture
      (fn [{:keys [repo outside]}]
        (fx/link! repo "docs/pull-requests" outside)
        (doseq [[file text] {"[ab].clj" fx/source ":(literal)regular.clj" fx/source "a.clj" "a\n" "b.clj" "b\n"}]
          (spit (io/file repo file) text))
        (let [files                  ["[ab].clj" ":(literal)regular.clj"]
              {:keys [result calls]} (run-execute repo (mapv #(task "210" "Nil-safe map access" % :std/clojure) files)
                                                  {#'symlink/symlinked? (constantly false)})]
          (is (= [[doc-path :symlink]] (refused-as result)))
          (is (= (mapv #(vector :write %) (into files files)) calls) "patched, then restored")
          (is (= [fx/source fx/source "a\n" "b\n" fx/source]
                 (mapv #(slurp (io/file repo %)) (into files ["a.clj" "b.clj" "regular.clj"])))))))))

(deftest ^{:stratum 1} a-fix-not-undone-ends-the-run-test
  (fx/with-fixture
    (fn [{:keys [repo outside]}]
      (fx/link! repo "docs/pull-requests" outside)
      (spit (io/file repo "later.clj") fx/source)
      (let [write  symlink/write-in-repo!
            stubs  {#'symlink/symlinked?     (constantly false)
                    #'symlink/write-in-repo! (fn [root file text]
                                               (if (= fx/source text) (symlink/refusal file) (write root file text)))}
            tasks  [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]
            result (:result (run-execute repo tasks stubs))]
        (is (= [["regular.clj" :symlink] ["docs/pull-requests/2026-01-01-fix-210-first-rule.md" :symlink]
                ["." :rollback-failed]]
               (refused-as result)))
        (is (= fx/source (slurp (io/file repo "later.clj"))) "the later rule is not run")))))

(deftest ^{:stratum 1} a-dirty-tree-gets-no-fix-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [{:keys [result calls]} (run-execute repo [(task "210" "Nil-safe map access")]
                                                {#'git/clean-tree? (constantly false)})]
        (is (= [["." :dirty-tree]] (refused-as result)))
        (is (= [] calls))
        (is (= fx/source (slurp (io/file repo "regular.clj"))))))))

(deftest ^{:stratum 1} a-rule-whose-category-and-title-climb-writes-its-doc-in-the-repo-test
  (fx/with-fixture
    (fn [{:keys [repo outside]}]
      (let [before   (fx/tree outside)
            expected "docs/pull-requests/2026-01-01-fix-outside-z-x-y.md"
            {:keys [result]} (run-execute repo [(task "/../../../../outside/z" "../x/y")])]
        (is (= before (fx/tree outside)) "nothing is written outside the repo")
        (is (= [expected] (mapv :pr-doc (:prs result))))
        (is (.isFile (io/file repo expected)))))))

(deftest ^{:stratum 1} a-patch-that-wrote-nothing-is-not-written-back-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (testing "a patch refused as a link"
        (let [{:keys [result calls]} (run-execute repo [(task "210" "Nil-safe map access")]
                                                  {#'patch/patch-file! (fn [_ file _] (symlink/refusal file))})]
          (is (= [["regular.clj" :symlink]] (refused-as result)))
          (is (not-any? #{[:write "regular.clj"]} calls))))
      (testing "a file that could not be read"
        (let [{:keys [result calls]} (run-execute repo [(task "210" "Nil-safe map access" "gone.clj" :std/clojure)])]
          (is (= [["gone.clj" :io-error]] (refused-as result)))
          (is (not-any? #{[:write "gone.clj"]} calls)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-patch-write-that-fails-part-way-is-undone-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (spit (io/file repo "later.clj") fx/source)
      (let [tasks     [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]
            write     symlink/write-in-repo!
            cut-once  {#'symlink/write-in-repo! (partial write-cut-short! write "regular.clj" (atom 1))}
            cut-twice {#'symlink/write-in-repo! (partial write-cut-short! write "regular.clj" (atom 2))}]
        (testing "the file gets its text back, and the run goes on"
          (is (= [["regular.clj" :io-error]]
                 (refused-as (:result (run-execute repo tasks cut-once)))))
          (is (= fx/source (slurp (io/file repo "regular.clj"))))
          (is (not= fx/source (slurp (io/file repo "later.clj"))) "the later rule is fixed"))
        (spit (io/file repo "later.clj") fx/source)
        (testing "a file not written back ends the run"
          (is (= [["regular.clj" :io-error] ["regular.clj" :io-error] ["." :rollback-failed]]
                 (refused-as (:result (run-execute repo tasks cut-twice)))))
          (is (= fx/source (slurp (io/file repo "later.clj"))) "the later rule is not run"))))))
