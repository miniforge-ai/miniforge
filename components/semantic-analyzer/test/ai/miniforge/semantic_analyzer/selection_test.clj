;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.selection-test
  "Tests for behavioral-rule and file selection."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.semantic-analyzer.git-fixture :as git-fixture]
   [ai.miniforge.semantic-analyzer.selection :as sut]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; File selection
;; ============================================================================
(defn- ^{:stratum 0} scoped
  "A rule whose :rule/applies-to is `applies-to`."
  [applies-to]
  {:rule/id :r :rule/applies-to applies-to})

(deftest ^{:stratum 0} select-files-for-rule-test
  (testing "selects files matching rule globs from current repo"
    (let [rule   {:rule/applies-to {:file-globs ["**/*.clj"]}}
          files  (sut/select-files-for-rule "." rule)]
      (is (seq files))
      (is (every? #(.endsWith (.getName %) ".clj") files)))))

(deftest ^{:stratum 0} relativize-test
  (testing "a nested file → its '/'-delimited path under the root, whatever the platform separator"
    (is (= "src/ai/core.clj"
           (sut/relativize "repo" (io/file "repo" "src" "ai" "core.clj"))))))

;; ============================================================================
;; Behavioral rule filtering
;; ============================================================================
(deftest ^{:stratum 0} behavioral-rules-test
  (testing "filters to rules with knowledge-content"
    (let [rules [{:rule/id :a :rule/knowledge-content "Has content"}
                 {:rule/id :b}
                 {:rule/id :c :rule/knowledge-content "Also has content"}]]
      (is (= 2 (count (sut/behavioral-rules rules))))
      (is (= #{:a :c} (set (map :rule/id (sut/behavioral-rules rules)))))))

  (testing "returns empty for no behavioral rules"
    (is (= [] (sut/behavioral-rules [{:rule/id :x}]))))

  (testing "returns empty for empty input"
    (is (= [] (sut/behavioral-rules [])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} in-rule-scope-test
  (testing "matches Clojure globs"
    (is (true? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]}) "src/core.clj"))))

  (testing "rejects non-matching extensions"
    (is (false? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]}) "src/core.py"))))

  (testing "matches nested directory patterns"
    (is (true? (sut/in-rule-scope? (scoped {:file-globs ["**/*.clj"]})
                                   "components/foo/src/bar.clj"))))

  (testing "an exclude glob removes a file the include globs match"
    (let [rule (scoped {:file-globs ["**/*.clj"] :exclude-globs ["**/fixtures/**"]})]
      (is (false? (sut/in-rule-scope? rule "test/fixtures/bar.clj")))
      (is (true? (sut/in-rule-scope? rule "test/unit/bar.clj")))
      (testing "including a directory at the repo root"
        (is (false? (sut/in-rule-scope? rule "fixtures/bar.clj"))))))

  (testing "a rule with no file globs covers root-level files"
    (is (true? (sut/in-rule-scope? (scoped nil) "deps.edn")))
    (is (true? (sut/in-rule-scope? (scoped {}) "build.clj"))))

  (testing "a rule with no file globs still honours its exclude globs"
    (let [rule (scoped {:exclude-globs ["docs/**"]})]
      (is (false? (sut/in-rule-scope? rule "docs/readme.md")))
      (is (true? (sut/in-rule-scope? rule "src/core.clj"))))))

(defn- ^{:stratum 1} selected-paths
  "The relative paths `select-files-for-rule` picks in `dir` for a rule whose
   :rule/applies-to is `applies-to`, in selection order."
  [dir applies-to]
  (mapv #(sut/relativize (str dir) %)
        (sut/select-files-for-rule (str dir) (scoped applies-to))))

(deftest ^{:stratum 1} select-files-for-rule-listing-failure-test
  (testing "git failing inside a work tree is an :unavailable anomaly carrying its exit code and stderr, not an
            empty selection"
    (git-fixture/with-git-repo
      (fn [dir]
        (git-fixture/write! dir "src/core.clj" "(ns core)")
        (git-fixture/git! dir "add" "src/core.clj")
        (spit (io/file dir ".git/index") "DIRC")
        (let [result (sut/select-files-for-rule (str dir) (scoped nil))
              {:keys [exit stderr]} (get result :anomaly/data)]
          (is (anomaly/anomaly? result))
          (is (= :unavailable (get result :anomaly/type)))
          (is (pos-int? exit))
          (is (not (str/blank? stderr)) "git's own message travels with the anomaly")
          (is (str/includes? (get result :anomaly/message) (str/trim stderr)))))))

  (testing "a `safe.directory` refusal is the same anomaly. GIT_TEST_ASSUME_DIFFERENT_OWNER, git's own test
            switch, makes git treat the repository as another user's"
    (git-fixture/with-git-repo
      (fn [dir]
        (shell/with-sh-env (assoc (git-fixture/isolated-env dir) "GIT_TEST_ASSUME_DIFFERENT_OWNER" "1")
          (let [result (sut/select-files-for-rule (str dir) (scoped nil))]
            (is (= :unavailable (get result :anomaly/type)))
            (is (= 128 (get-in result [:anomaly/data :exit]))))))))

  (testing "a missing scan root inside a work tree selects nothing rather than failing"
    (git-fixture/with-git-repo
      (fn [dir]
        (is (= [] (sut/select-files-for-rule (str (io/file dir "missing")) (scoped nil))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} select-files-for-rule-inherited-git-env-test
  (testing "GIT_DIR, GIT_WORK_TREE or GIT_INDEX_FILE inherited from the caller, as a git hook exports them, does
            not point the listing at another repository: the scan lists its own root's tracked files. Each one
            alone changes what git lists from the `pkg/` subdirectory"
    (git-fixture/with-git-repo
      (fn [other]
        (git-fixture/write! other "src/other.clj" "(ns other)")
        (git-fixture/git! other "add" "src/other.clj")
        (git-fixture/with-git-repo
          (fn [repo]
            (git-fixture/write! repo "pkg/src/own.clj" "(ns own)")
            (git-fixture/write! repo "pkg/src/other.clj" "(ns untracked)")
            (git-fixture/git! repo "add" "pkg/src/own.clj")
            (doseq [vars [{"GIT_DIR" (str (io/file other ".git"))}
                          {"GIT_WORK_TREE" (str other)}
                          {"GIT_INDEX_FILE" (str (io/file other ".git" "index"))}]]
              (shell/with-sh-env (merge (git-fixture/isolated-env repo) vars)
                (is (= ["src/own.clj"] (selected-paths (io/file repo "pkg") nil))
                    (pr-str vars))))))))))

(deftest ^{:stratum 2} select-files-for-rule-tracked-only-test
  (testing "a repo scan selects only files Git tracks: never an untracked file,
            an ignored `.env`, or a tracked link to an ignored file"
    (git-fixture/with-git-repo
      (fn [dir]
        (git-fixture/write! dir ".git/info/exclude" ".env\nprivate/\n")
        (git-fixture/write! dir "src/core.clj" "(ns core)")
        (git-fixture/write! dir "scratch.clj" "(ns scratch)")
        (git-fixture/write! dir ".env" "API_KEY=root-secret")
        (git-fixture/write! dir "sub/.env" "API_KEY=nested-secret")
        (git-fixture/link! dir "linked.edn" ".env")
        (git-fixture/write! dir "conf/app.edn" "{}")
        (git-fixture/git! dir "add" "src/core.clj" "linked.edn" "conf/app.edn")
        ;; conf/ becomes a link to an ignored directory after it is tracked
        (io/delete-file (io/file dir "conf/app.edn"))
        (io/delete-file (io/file dir "conf"))
        (git-fixture/write! dir "private/app.edn" "{:api-key \"private-secret\"}")
        (git-fixture/link! dir "conf" "private")
        (is (= ["src/core.clj"] (selected-paths dir nil)) "a rule with no file globs")
        (is (= ["src/core.clj"]
               (selected-paths dir {:file-globs ["**/*.clj" "**/.env" "**/*.edn"]}))
            "a rule whose globs match every planted file"))))

  (testing "a path unmerged in the index is selected once, not once per stage"
    (git-fixture/with-git-repo
      (fn [dir]
        (git-fixture/write! dir "src/core.clj" "(ns core)")
        (let [sha (str/trim (:out (git-fixture/git! dir "hash-object" "-w" "src/core.clj")))]
          (git-fixture/git! dir "update-index" "--index-info"
                            :in (str/join (for [stage [1 2 3]]
                                            (str "100644 " sha " " stage "\tsrc/core.clj\n")))))
        (is (= ["src/core.clj"] (selected-paths dir nil))))))

  (testing "a directory outside any git work tree, or a missing one, selects nothing"
    (git-fixture/with-temp-dir
      (fn [dir]
        (git-fixture/write! dir "src/core.clj" "(ns core)")
        (is (= [] (selected-paths dir nil)))
        (is (= [] (selected-paths (io/file dir "missing") nil)))))))
