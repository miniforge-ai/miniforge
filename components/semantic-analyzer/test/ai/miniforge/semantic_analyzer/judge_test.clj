;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.judge-test
  "Tests for the per-file judge calls, against a mock LLM."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.semantic-analyzer.git-fixture :as git-fixture]
   [ai.miniforge.semantic-analyzer.judge :as sut]
   [ai.miniforge.semantic-analyzer.selection :as selection])
  (:import
   [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} analyze-file-violations-test
  (testing "produces violations from mock LLM response"
    (let [rule       {:rule/id :std/stratified-design
                      :rule/title "Stratified Design"
                      :rule/category "001"
                      :rule/severity :high
                      :rule/knowledge-content "Use layers."}
          mock-complete (fn [_client _request]
                          {:success true
                           :content "[{:line 15 :current \"(require core)\" :message \"Cross-layer dependency\"}]"})
          result     (sut/analyze-file :mock mock-complete rule "src/foo.clj" "(ns foo (:require [core]))")]
      (is (= 1 (count result)))
      (is (= :std/stratified-design (:rule/id (first result))))
      (is (= "src/foo.clj" (:file (first result))))
      (is (= 15 (:line (first result))))
      (is (= "Cross-layer dependency" (:rationale (first result)))))))

(deftest ^{:stratum 0} analyze-file-clean-test
  (testing "returns empty violations when LLM says code is clean"
    (let [rule       {:rule/id :std/clean :rule/title "Clean" :rule/category "001"
                      :rule/severity :info :rule/knowledge-content "Be clean."}
          mock-complete (fn [_client _request]
                          {:success true :content "[]"})
          result     (sut/analyze-file nil mock-complete rule "src/ok.clj" "(defn ok [] :ok)")]
      (is (= [] result)))))

(deftest ^{:stratum 0} judge-calls-request-the-configured-effort-test
  (testing "single-rule and batched judge calls both ask for limits/judge-effort"
    (let [efforts  (atom [])
          complete (fn [_client request]
                     (swap! efforts conj (:effort request))
                     {:success true :content "[]"})
          rule     {:rule/id :std/e :rule/title "E" :rule/category "001"
                    :rule/severity :info :rule/knowledge-content "K"}]
      (sut/analyze-file nil complete rule "src/a.clj" "(def a 1)")
      (sut/analyze-file-batched nil complete [rule] "src/a.clj" "(def a 1)")
      (is (= [:low :low] @efforts)))))

(def ^{:stratum 0} ^:private rule-t
  {:rule/id :std/test :rule/title "T" :rule/category "001"
   :rule/severity :info :rule/knowledge-content "K"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} keep-verdicts-keeps-the-first-answer-test
  (let [rule-b  (assoc rule-t :rule/id :std/b)
        found   [{:rule/id :std/test :message "found"}]
        kept-in (fn [& answers]
                  (let [verdicts (atom {})]
                    (doseq [violations answers]
                      (sut/keep-verdicts! verdicts [rule-t rule-b] "f.clj" "code" violations))
                    (sut/kept-verdicts verdicts [rule-t rule-b] "f.clj" "code")))]
    (testing "given an answer → each rule keeps its findings, and a rule the file passed keeps none"
      (is (= {rule-t found rule-b []} (kept-in found))))
    (testing "given a second answer about the same file → the first stands"
      (is (= {rule-t found rule-b []} (kept-in found [])))
      (is (= {rule-t [] rule-b []} (kept-in [] found))))
    (testing "given a second answer about the same file → it returns the first answer's violations"
      (let [verdicts (atom {})]
        (sut/keep-verdicts! verdicts [rule-t rule-b] "f.clj" "code" found)
        (is (= found (sut/keep-verdicts! verdicts [rule-t rule-b] "f.clj" "code" [])))))
    (testing "given an answer holding a judge failure → nothing is kept, and it returns that answer"
      (let [failed [{:rule/id :std/test :semantic/judge-failure :call-failed}]]
        (is (= {} (kept-in failed)))
        (is (= failed (sut/keep-verdicts! (atom {}) [rule-t] "f.clj" "code" failed)))))
    (testing "given a judge failure on a rule another answer kept a verdict for → that verdict, and the other failures"
      (let [verdicts (atom {})
            failed   [{:rule/id :std/test :semantic/judge-failure :call-failed}
                      {:rule/id :std/b :semantic/judge-failure :call-failed}]]
        (sut/keep-verdicts! verdicts [rule-t] "f.clj" "code" found)
        (is (= (into found (rest failed))
               (sut/keep-verdicts! verdicts [rule-t rule-b] "f.clj" "code" failed)))))
    (testing "given a violation tagged with no rule → it stays, whatever is kept"
      (let [verdicts (atom {})
            untagged {:semantic/judge-failure :call-failed}]
        (sut/keep-verdicts! verdicts [rule-t] "f.clj" "code" [])
        (is (= [untagged] (sut/kept-or verdicts [rule-t] "f.clj" "code" [untagged])))))
    (testing "given nowhere to keep verdicts → it returns the answer"
      (is (= found (sut/keep-verdicts! nil [rule-t] "f.clj" "code" found))))))

(deftest ^{:stratum 1} analyze-file-unparseable-answer-fails-closed-test
  (testing "an answer that does not parse is a judge failure on the file, not
            a clean result"
    (let [mock-complete (fn [_client _request]
                          {:success true :content "Sorry, I can't analyze this."})
          [v & more]    (sut/analyze-file nil mock-complete rule-t "f.clj" "code")]
      (is (nil? more))
      (is (= :std/test (:rule/id v)))
      (is (= "f.clj" (:file v)))
      (is (= :unparseable (:semantic/judge-failure v))))))

(deftest ^{:stratum 1} analyze-file-failed-call-fails-closed-test
  (testing "a failed judge call (:success false) is a judge failure carrying
            the error message"
    (let [mock-complete (fn [_client _request]
                          {:success false :error {:type "timeout" :message "judge timed out"}})
          [v & more]    (sut/analyze-file nil mock-complete rule-t "f.clj" "code")]
      (is (nil? more))
      (is (= :call-failed (:semantic/judge-failure v)))
      (is (re-find #"judge timed out" (:rationale v))))))

(deftest ^{:stratum 1} analyze-file-batched-failure-blocks-every-rule-test
  (testing "a failed batched call is a judge failure for every rule in the batch"
    (let [rule-b        (assoc rule-t :rule/id :std/b)
          mock-complete (fn [_client _request] {:success false :error {:message "down"}})
          result        (sut/analyze-file-batched nil mock-complete [rule-t rule-b] "f.clj" "code")]
      (is (= #{:std/test :std/b} (set (map :rule/id result))))
      (is (every? #(= :call-failed (:semantic/judge-failure %)) result)))))

(deftest ^{:stratum 1} analyze-file-in-repo-reads-no-link-put-in-after-selection-test
  (git-fixture/with-git-repo
    (fn [dir]
      (git-fixture/write! dir "build.clj" "(ns build)")
      (git-fixture/write! dir ".env" "SECRET=1")
      (git-fixture/git! dir "add" "build.clj")
      (let [repo     (str dir)
            selected (shell/with-sh-env (git-fixture/isolated-env dir)
                       (vec (selection/select-files-for-rule repo rule-t)))
            sent     (atom [])
            judge    (fn [_ request] (swap! sent conj request) {:success true :content "[]"})]
        (testing "the tracked file is selected and judged; the ignored one is not selected"
          (is (= ["build.clj"] (mapv #(selection/relativize repo %) selected)))
          (is (= [] (sut/analyze-file-in-repo nil judge repo rule-t (first selected))))
          (is (= 1 (count @sent))))
        (testing "replaced by a link to .env after selection, it is not read or sent: it gets a
                  :symlink judge failure, which blocks the rule"
          (Files/delete (.toPath (io/file dir "build.clj")))
          (git-fixture/link! dir "build.clj" (io/file dir ".env"))
          (let [[v & more] (sut/analyze-file-in-repo nil judge repo rule-t (first selected))]
            (is (nil? more))
            (is (= [:std/test "build.clj" :symlink] ((juxt :rule/id :file :semantic/judge-failure) v)))
            (is (= 1 (count @sent)) "the judge was not called again")
            (is (not-any? #(re-find #"SECRET" (pr-str %)) @sent))))
        (testing "a file that cannot be read for another reason is an :unreadable judge failure"
          (let [[v & more] (sut/analyze-file-in-repo nil judge repo rule-t (io/file dir "gone.clj"))]
            (is (nil? more))
            (is (= [:std/test "gone.clj" :unreadable]
                   ((juxt :rule/id :file :semantic/judge-failure) v)))))))))

(deftest ^{:stratum 1} analyze-file-in-repo-reads-nothing-under-a-directory-linked-after-selection-test
  (testing "a selected file whose directory is replaced by a link to a directory outside the repo is not
            read or sent: the real-path recheck catches the link above the file, which NOFOLLOW_LINKS does not"
    (git-fixture/with-temp-dir
      (fn [outside]
        (git-fixture/write! outside "build.clj" "SECRET=1")
        (git-fixture/with-git-repo
          (fn [dir]
            (git-fixture/write! dir "sub/build.clj" "(ns build)")
            (git-fixture/git! dir "add" "sub/build.clj")
            (let [repo     (str dir)
                  selected (shell/with-sh-env (git-fixture/isolated-env dir)
                             (vec (selection/select-files-for-rule repo rule-t)))
                  sent     (atom [])
                  judge    (fn [_ request] (swap! sent conj request) {:success true :content "[]"})]
              (is (= ["sub/build.clj"] (mapv #(selection/relativize repo %) selected)))
              (Files/delete (.toPath (io/file dir "sub/build.clj")))
              (Files/delete (.toPath (io/file dir "sub")))
              (git-fixture/link! dir "sub" outside)
              (let [[v & more] (sut/analyze-file-in-repo nil judge repo rule-t (first selected))]
                (is (nil? more))
                (is (= [:std/test "sub/build.clj" :symlink]
                       ((juxt :rule/id :file :semantic/judge-failure) v)))
                (is (= [] @sent) "the judge was not called")))))))))
