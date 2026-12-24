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
            [ai.miniforge.anomaly.interface :as anomaly]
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

(defn- ^{:stratum 0} add-fails-locking
  "A `git/git!` stub whose `add` takes search permission off `dir`, so a
   file in it can be neither stat'd nor deleted, and fails. Any other call
   succeeds."
  [^java.io.File dir _ & args]
  (let [add? (boolean (some #{"add"} (take 2 args)))]
    (when add? (.setExecutable dir false))
    {:exit (if add? 1 0) :out ""}))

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
  "Run `execute!` over `tasks` with the date fixed, the tree clean, HEAD
   taken to track every file, each file write recorded as
   `[:write <file>]`, and git and gh recorded rather than run. `stubs`, vars to fns, replace more. Returns
   `{:result <execute! result> :calls [[<arg> ...] ...]}`."
  ([repo tasks] (run-execute repo tasks {}))
  ([repo tasks stubs]
   (let [calls (atom []) write symlink/write-in-repo!]
     (with-redefs-fn (merge {#'pr-doc/today-str          (constantly "2026-01-01")
                             #'git/clean-tree?           (constantly true)
                             #'git/reset-to-origin-main! (constantly true)
                             #'git/create-rule-branch!   (constantly true)
                             #'git/in-head?              (constantly true)
                             #'git/start-ref             (fn [_] [:branch "main"])
                             #'git/return-to!            (fn [& _] true)
                             #'git/git!                  (fn [_ & args] (swap! calls conj (vec args)) {:exit 0 :out ""})
                             #'shell/sh                  (fn [& args] (swap! calls conj (vec args))
                                                           {:exit 0 :out "https://example.invalid/pull/1\n"})
                             #'symlink/write-in-repo!    (fn [root file text]
                                                           (swap! calls conj [:write file])
                                                           (write root file text))}
                            stubs)
       #(hash-map :result (scanner/execute! {:dag-tasks tasks} repo) :calls @calls)))))

(deftest ^{:stratum 0} clean-tree-reads-changed-and-untracked-files-test
  (doseq [[tracked untracked clean?] [["" "" true]
                                      [" M regular.clj\n" "" false]
                                      ["" "?? new.clj\n" false]]]
    (let [seen (atom [])]
      (with-redefs [git/git! (fn [_ & args]
                               (swap! seen conj (vec args))
                               {:exit 0 :out (if (some #{"--untracked-files=no"} args) tracked untracked)})]
        (is (= clean? (git/clean-tree? "/r")) (pr-str [tracked untracked]))
        (is (= [["status" "--porcelain" "--untracked-files=no"]
                ["status" "--porcelain" "--untracked-files=normal" "--"
                 ":(exclude).miniforge" ":(exclude)docs/compliance"]]
               @seen)))))
  (with-redefs [git/git! (fn [& _] {:exit 128 :out ""})]
    (is (false? (git/clean-tree? "/r")) "git fails")))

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

(deftest ^{:stratum 1} a-fix-git-does-not-commit-is-undone-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (spit (io/file repo "later.clj") fx/source)
      (let [write  symlink/write-in-repo!
            gits   (atom [])
            ;; `add` fails, as for an ignored file
            no-add {#'git/git! (fn [_ & args]
                                 (swap! gits conj (first args))
                                 {:exit (if (some #{"add"} (take 2 args)) 1 0) :out ""})}
            tasks  [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]
            docs   (mapv #(str "docs/pull-requests/2026-01-01-fix-210-" % ".md") ["first-rule" "later-rule"])]
        (testing "each rule's files are put back, its PR doc deleted, its refusal kept, and nothing pushed"
          (let [result (:result (run-execute repo tasks no-add))]
            (is (= (mapv #(vector % :commit-failed) docs) (refused-as result)))
            (is (= [] (:prs result)))
            (is (not-any? #{"push"} @gits))
            (is (= [fx/source fx/source] (mapv #(slurp (io/file repo %)) ["regular.clj" "later.clj"])))
            (is (not-any? #(.exists (io/file repo %)) docs))))
        (testing "a file not put back ends the run"
          (let [stubs  (assoc no-add #'symlink/write-in-repo!
                              (fn [root file text]
                                (if (= fx/source text) (symlink/refusal file) (write root file text))))
                result (:result (run-execute repo tasks stubs))]
            (is (= [["regular.clj" :symlink] [(first docs) :commit-failed] ["." :rollback-failed]]
                   (refused-as result)))
            (is (= fx/source (slurp (io/file repo "later.clj"))) "the later rule is not run")))))))

(deftest ^{:stratum 1} an-index-git-does-not-reset-ends-the-run-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (spit (io/file repo "later.clj") fx/source)
      (let [stubs {#'git/git! (fn [_ & args] {:exit (if (some #{"add" "reset"} (take 2 args)) 1 0) :out ""})}
            tasks [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]
            result (:result (run-execute repo tasks stubs))]
        (is (= [["docs/pull-requests/2026-01-01-fix-210-first-rule.md" :commit-failed] ["." :rollback-failed]]
               (refused-as result)))
        (is (= fx/source (slurp (io/file repo "later.clj"))) "the later rule is not run")))))

(deftest ^{:stratum 1} a-pr-doc-head-tracks-is-put-back-after-a-failed-commit-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [doc    "docs/pull-requests/2026-01-01-fix-210-nil-safe-map-access.md"
            no-add {#'git/git! (fn [_ & args] {:exit (if (some #{"add"} (take 2 args)) 1 0) :out ""})}]
        (io/make-parents (io/file repo doc))
        (spit (io/file repo doc) "tracked")
        (let [{:keys [result]} (run-execute repo [(task "210" "Nil-safe map access")] no-add)]
          (is (= [[doc :commit-failed]] (refused-as result)))
          (is (= "tracked" (slurp (io/file repo doc))) "written back, not deleted")
          (is (= fx/source (slurp (io/file repo "regular.clj")))))
        (testing "a doc not put back ends the run"
          (let [write symlink/write-in-repo!
                stubs (assoc no-add #'symlink/write-in-repo!
                             (fn [root file text] (if (= "tracked" text) (symlink/refusal file) (write root file text))))]
            (is (= [[doc :symlink] [doc :commit-failed] ["." :rollback-failed]]
                   (refused-as (:result (run-execute repo [(task "210" "Nil-safe map access")] stubs)))))))))))

(deftest ^{:stratum 1} a-pr-doc-path-linked-before-its-delete-ends-the-run-test
  (fx/with-fixture
    (fn [{:keys [base repo outside]}]
      (spit (io/file repo "later.clj") fx/source)
      (let [doc     "docs/pull-requests/2026-01-01-fix-210-first-rule.md"
            relink! #(do (.renameTo (io/file repo "docs/pull-requests") (io/file base "moved"))
                         (fx/link! repo "docs/pull-requests" outside))
            stubs   {#'git/git! (fn [_ & args]
                                  (when (some #{"commit"} args) (relink!))
                                  {:exit (if (some #{"commit"} args) 1 0) :out ""})}
            tasks   [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]]
        (spit (io/file outside (.getName (io/file doc))) "outside")
        (is (= [[doc :symlink] [doc :commit-failed] ["." :rollback-failed]]
               (refused-as (:result (run-execute repo tasks stubs)))))
        (is (= "outside" (slurp (io/file outside (.getName (io/file doc))))) "not deleted through the link")
        (is (= fx/source (slurp (io/file repo "later.clj"))) "the later rule is not run")))))

(deftest ^{:stratum 1} a-pr-doc-write-that-fails-part-way-is-undone-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [part {#'pr-doc/write-pr-doc! (fn [root path _]
                                           (io/make-parents (io/file root path))
                                           (spit (io/file root path) "part")
                                           (anomaly/anomaly :fault "failed" {:file path :reason :io-error}))}
            run  #(refused-as (:result (run-execute repo [(task "210" "Nil-safe map access")] part)))]
        (is (= [[doc-path :io-error]] (run)))
        (is (not (.exists (io/file repo doc-path))) "a doc the run created is deleted")
        (spit (io/file repo doc-path) "tracked")
        (is (= [[doc-path :io-error]] (run)))
        (is (= "tracked" (slurp (io/file repo doc-path))) "a doc HEAD tracks gets its text back")
        (is (= fx/source (slurp (io/file repo "regular.clj"))))))))

(deftest ^{:stratum 1} a-failed-checkout-patches-nothing-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (spit (io/file repo "later.clj") fx/source)
      (let [tasks [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]
            run   #(let [{:keys [result calls]} (run-execute repo tasks %)] [(refused-as result) calls])]
        (is (= [[["." :reset-failed]] []] (run {#'git/reset-to-origin-main! (constantly false)}))
            "a failed reset to origin/main ends the run")
        (is (= [[["." :branch-failed] ["." :branch-failed]] []]
               (run {#'git/create-rule-branch! (constantly false)}))
            "a failed branch checkout refuses its rule only")))))

(deftest ^{:stratum 1} a-pr-doc-path-that-cannot-be-read-is-refused-before-patching-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [doc "docs/pull-requests/2026-01-01-fix-210-nil-safe-map-access.md"]
        (.mkdirs (io/file repo doc))
        (let [{:keys [result calls]} (run-execute repo [(task "210" "Nil-safe map access")])]
          (is (= [[doc :not-regular]] (refused-as result)))
          (is (= [] calls) "no file patched, nothing staged")
          (is (= fx/source (slurp (io/file repo "regular.clj")))))))))

(deftest ^{:stratum 1} a-fifo-at-the-pr-doc-path-is-refused-before-any-open-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (io/make-parents (io/file repo doc-path))
      (if-not (fx/fifo! repo doc-path)
        (println "a-fifo-at-the-pr-doc-path-is-refused-before-any-open-test: skipped, no mkfifo")
        (let [run #(run-execute repo [(task "210" "Nil-safe map access")])
              {:keys [result calls]} (fx/within-deadline (str (io/file repo doc-path)) run)]
          (is (= [[doc-path :not-regular]] (refused-as result)) "refused, not waited on")
          (is (= [] calls) "no file patched, nothing staged")
          (is (= fx/source (slurp (io/file repo "regular.clj")))))))))

(deftest ^{:stratum 1} a-pr-doc-whose-delete-fails-ends-the-run-test
  (doseq [locked ["docs/pull-requests" "docs"]]
    (fx/with-fixture
      (fn [{:keys [base repo]}]
        (let [dir   (io/file repo locked)
              stubs {#'git/git! (partial add-fails-locking dir)}]
          (if-not (fx/search-enforced? base)
            (println "a-pr-doc-whose-delete-fails-ends-the-run-test: skipped, search permission is not enforced")
            (try
              (is (= [[doc-path :io-error] [doc-path :commit-failed] ["." :rollback-failed]]
                     (refused-as (:result (run-execute repo [(task "210" "Nil-safe map access")] stubs))))
                  (str "a doc under " locked ", which cannot be searched, is not taken as gone"))
              (finally (.setExecutable dir true)))))))))

(deftest ^{:stratum 1} a-file-named-docs-refuses-each-rule-and-the-run-goes-on-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (spit (io/file repo "docs") "a file")
      (spit (io/file repo "later.clj") fx/source)
      (let [tasks [(task "210" "First rule" "regular.clj" :std/a) (task "210" "Later rule" "later.clj" :std/b)]]
        (is (= [["docs/pull-requests/2026-01-01-fix-210-first-rule.md" :io-error]
                ["docs/pull-requests/2026-01-01-fix-210-later-rule.md" :io-error]]
               (refused-as (:result (run-execute repo tasks))))
            "each doc write is refused once, and nothing missing is reported as not undone")
        (is (= [fx/source fx/source] (mapv #(slurp (io/file repo %)) ["regular.clj" "later.clj"])))))))

(deftest ^{:stratum 1} a-file-that-is-not-utf-8-is-refused-with-its-bytes-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [latin1    #(.getBytes ^String % "ISO-8859-1")
            bytes     #(vec (java.nio.file.Files/readAllBytes (.toPath (io/file repo %))))
            add-fails {#'git/git! (fn [_ & args] {:exit (if (some #{"add"} args) 1 0) :out ""})}
            run       #(refused-as (:result (run-execute repo [(task "210" "Nil-safe map access")] add-fails)))]
        (io/make-parents (io/file repo doc-path))
        (io/copy (latin1 "# caf\u00e9\n") (io/file repo doc-path))
        (testing "a PR doc HEAD tracks → refused before patching, its bytes kept"
          (is (= [[doc-path :not-utf8]] (run)))
          (is (= (vec (latin1 "# caf\u00e9\n")) (bytes doc-path)))
          (is (= fx/source (slurp (io/file repo "regular.clj")))))
        (io/delete-file (io/file repo doc-path))
        (io/copy (latin1 (str fx/source ";; caf\u00e9\n")) (io/file repo "regular.clj"))
        (testing "a file to patch → refused, its bytes kept"
          (is (= [["regular.clj" :not-utf8]] (run)))
          (is (= (vec (latin1 (str fx/source ";; caf\u00e9\n"))) (bytes "regular.clj"))))
        (testing "the patch's own read, as of a file changed after the run read it → refused, its bytes kept"
          (let [violations (:task/violations (task "210" "Nil-safe map access"))]
            (is (= :not-utf8 (get-in (patch/patch-file! repo "regular.clj" violations)
                                     [:anomaly/data :reason])))
            (is (= (vec (latin1 (str fx/source ";; caf\u00e9\n"))) (bytes "regular.clj")))))))))

(deftest ^{:stratum 1} a-pr-gh-does-not-open-is-refused-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (let [{:keys [result calls]}
            (run-execute repo [(task "210" "Nil-safe map access")]
                         {#'shell/sh (fn [& _] {:exit 1 :out "" :err "a pull request already exists"})})]
        (is (= [["." :pr-failed]] (refused-as result)))
        (is (re-find #"branch fix/compliance-210-nil-safe-map-access was pushed"
                     (:anomaly/message (first (:files-refused result)))))
        (is (= [[] 0 0] [(:prs result) (:violations-fixed result) (:files-changed result)]))
        (is (some #(= "push" (first %)) calls) "the branch was pushed"))))
  (testing "a gh that does not start, which shell/sh throws for → a :pr-failed refusal, and the run
            still goes back to where it started"
    (fx/with-fixture
      (fn [{:keys [repo]}]
        (let [returned (atom 0)
              {:keys [result]}
              (run-execute repo [(task "210" "Nil-safe map access")]
                           {#'shell/sh       (fn [& _] (throw (java.io.IOException. "Cannot run program \"gh\"")))
                            #'git/return-to! (fn [& _] (swap! returned inc) true)})]
          (is (= [["." :pr-failed]] (refused-as result)))
          (is (re-find #"gh did not start \(Cannot run program \"gh\"\)"
                       (str (:anomaly/message (first (:files-refused result))))))
          (is (= [[] 0 0] [(:prs result) (:violations-fixed result) (:files-changed result)]))
          (is (= 1 @returned) "the run went back to its start once")))))
  ;; A fixture of its own: the run above leaves regular.clj fixed
  (testing "a branch git does not push is refused, and gh is not run"
    (fx/with-fixture
      (fn [{:keys [repo]}]
        (let [{:keys [result calls]}
              (run-execute repo [(task "210" "Nil-safe map access")]
                           {#'git/git! (fn [_ & args] {:exit (if (= "push" (first args)) 1 0) :out ""})})]
          (is (= [["." :push-failed]] (refused-as result)))
          (is (re-find #"did not push branch fix/compliance-210-nil-safe-map-access"
                       (str (:anomaly/message (first (:files-refused result))))))
          (is (= [[] 0 0] [(:prs result) (:violations-fixed result) (:files-changed result)]))
          (is (not-any? #(= "gh" (first %)) calls)))))))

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
