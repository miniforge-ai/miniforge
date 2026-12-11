;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.changed-files-test
  "Tests for the changed-files analysis scope, against a mock LLM."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.semantic-analyzer.changed-files :as sut]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} analyze-rule-on-files-test
  (testing "judges only the supplied changed files, filters by glob + size"
    (let [rule    {:rule/id :std/test
                   :rule/title "Test Rule"
                   :rule/category "001"
                   :rule/severity :low
                   :rule/knowledge-content "Check it."
                   :rule/applies-to {:file-globs ["src/*.clj"]}}
          judged  (atom [])
          big     (apply str (repeat 60000 "x"))
          mock    (fn [_client request]
                    (swap! judged conj (-> request :messages first :content))
                    {:success true
                     :content "[{:line 1 :message \"semantic issue\"}]"})
          files   [{:path "src/core.clj" :content "(def x 1)"}
                   {:path "docs/readme.md" :content "skip — not a glob match"}
                   {:path "src/huge.clj" :content big}]
          result  (sut/analyze-rule-on-files :mock mock rule files)]
      (is (= 1 (:files-analyzed result)) "only src/core.clj matches glob + size")
      (is (= 1 (count (:violations result))))
      (is (= 1 (count @judged)))
      (is (re-find #"\(def x 1\)" (first @judged))
          "the judged file's content reached the prompt"))))

(deftest ^{:stratum 0} analyze-rule-on-files-invalid-glob-test
  (testing "an exclusion that does not compile → :status :error naming the pattern, no file judged"
    (let [rule   {:rule/id :std/test :rule/knowledge-content "Check it."
                  :rule/applies-to {:exclude-globs ["vendor/{a,b"]}}
          calls  (atom 0)
          mock   (fn [_client _request] (swap! calls inc) {:success true :content "[]"})
          result (sut/analyze-rule-on-files :mock mock rule
                                            [{:path "vendor/a/x.clj" :content "(def x 1)"}])]
      (is (= :error (:status result)))
      (is (re-find #"vendor/\{a,b" (:error result)))
      (is (= 0 (:files-analyzed result)))
      (is (= 0 @calls)))))

(deftest ^{:stratum 0} analyze-rules-on-files-batched-test
  (testing "one LLM call per file across many rules; violations distributed by rule-id"
    (let [rule-a {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                  :rule/knowledge-content "no a" :rule/applies-to {:file-globs ["src/*.clj"]}}
          rule-b {:rule/id :std/b :rule/title "B" :rule/category "002" :rule/severity :high
                  :rule/knowledge-content "no b" :rule/applies-to {:file-globs ["src/*.clj"]}}
          calls  (atom 0)
          mock   (fn [_client _request]
                   (swap! calls inc)
                   {:success true
                    :content (str "[{:rule-id :std/a :line 1 :message \"a bad\"} "
                                  "{:rule-id :std/b :line 2 :message \"b bad\"}]")})
          files  [{:path "src/core.clj" :content "(def x 1)"}]
          result (sut/analyze-rules-on-files :mock mock [rule-a rule-b] files)]
      (is (= 1 @calls) "complete-fn actually invoked exactly once (not just the reported counter)")
      (is (= 1 (:calls result)) "one batched call for two rules on one file")
      (is (= 1 (:files-analyzed result)))
      (is (= 1 (count (get-in result [:by-rule :std/a]))))
      (is (= 1 (count (get-in result [:by-rule :std/b]))))
      (is (= :std/a (:rule/id (first (get-in result [:by-rule :std/a])))))))
  (testing "a rule whose glob does not match a file is not judged against it"
    (let [clj-rule {:rule/id :std/clj :rule/title "Clj" :rule/category "001" :rule/severity :low
                    :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          calls    (atom 0)
          mock     (fn [_client _request] (swap! calls inc) {:success true :content "[]"})
          files    [{:path "docs/readme.md" :content "text"}]
          result   (sut/analyze-rules-on-files :mock mock [clj-rule] files)]
      (is (= 0 @calls) "complete-fn never invoked when no rule applies to the file")
      (is (= 0 (:calls result)) "no applicable rule for the file -> no call"))))

(deftest ^{:stratum 0} analyze-rules-on-files-path-scope-test
  (testing "a rule with no file globs judges root-level files, and its exclude
            globs keep a matching file out of the batch"
    (let [rule   {:rule/id :std/all :rule/title "All" :rule/category "001" :rule/severity :low
                  :rule/knowledge-content "k" :rule/applies-to {:exclude-globs ["**/fixtures/**"]}}
          judged (atom [])
          mock   (fn [_client request]
                   (swap! judged conj (-> request :messages first :content))
                   {:success true :content "[]"})
          files  [{:path "deps.edn" :content "{:paths [\"src\"]}"}
                  {:path "fixtures/sample.clj" :content "(def fixture 1)"}
                  {:path "test/fixtures/other.clj" :content "(def other 1)"}]
          result (sut/analyze-rules-on-files :mock mock [rule] files)]
      (is (= 1 (:calls result)) "only deps.edn is in scope")
      (is (re-find #":paths" (first @judged)) "the root-level file reached the judge"))))

(deftest ^{:stratum 0} analyze-rules-on-files-untagged-fails-closed-test
  (testing "an untagged violation is attributed to EVERY rule in the batch
            (fail-closed), never dropped — the model forgetting :rule-id must not
            silently lose a real finding"
    (let [rule-a {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                  :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          rule-b {:rule/id :std/b :rule/title "B" :rule/category "002" :rule/severity :high
                  :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          mock   (fn [_client _request]
                   {:success true :content "[{:line 1 :message \"untagged finding\"}]"})
          result (sut/analyze-rules-on-files :mock mock [rule-a rule-b]
                                             [{:path "src/core.clj" :content "(def x 1)"}])]
      (is (= 1 (count (get-in result [:by-rule :std/a]))) "untagged attributed to rule-a")
      (is (= 1 (count (get-in result [:by-rule :std/b]))) "and to rule-b — fail-closed"))))

(deftest ^{:stratum 0} analyze-rules-on-files-deadline-fails-closed-test
  (testing "files still unjudged when the deadline passes are judge failures
            for their applicable rules; no call is spent on them"
    (let [rule   {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                  :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          calls  (atom 0)
          mock   (fn [_client _request] (swap! calls inc) {:success true :content "[]"})
          result (sut/analyze-rules-on-files :mock mock [rule]
                                             [{:path "src/a.clj" :content "(def a 1)"}
                                              {:path "docs/b.md" :content "text"}]
                                             {:deadline-ms 0})]
      (is (= 0 @calls))
      (is (= :deadline-exceeded (:status result)))
      (is (= [:deadline-exceeded]
             (mapv :semantic/judge-failure (get-in result [:by-rule :std/a])))
          "only the file a rule applies to becomes a failure"))))

(deftest ^{:stratum 0} analyze-rules-on-files-call-outlasting-deadline-fails-closed-test
  (testing "a judge call still running at the deadline is cancelled, and its
            file is a deadline failure; the gate does not wait for the call"
    (let [rule   {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                  :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          stalled (fn [_client _request] (Thread/sleep 5000) {:success true :content "[]"})
          result (sut/analyze-rules-on-files :mock stalled [rule]
                                             [{:path "src/a.clj" :content "(def a 1)"}]
                                             {:deadline-ms 200})]
      (is (= :deadline-exceeded (:status result)))
      (is (= [:deadline-exceeded]
             (mapv :semantic/judge-failure (get-in result [:by-rule :std/a]))))
      (is (< (:duration-ms result) 4000) "returned at the deadline, not after the call"))))
