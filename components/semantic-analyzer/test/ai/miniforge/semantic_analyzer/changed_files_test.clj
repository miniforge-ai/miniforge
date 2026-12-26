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

(deftest ^{:stratum 0} analyze-rules-on-files-keeps-its-verdicts-test
  (let [rule-a  {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                 :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
        rule-b  (assoc rule-a :rule/id :std/b)
        answer  (fn [content] {:success true :content content})
        clean   (answer "[]")
        a-bad   (answer "[{:rule-id :std/a :line 1 :message \"a bad\"}]")
        any-bad (answer "[{:line 1 :message \"some rule broken\"}]")
        ;; A deadline far past any call here, for rounds not about the deadline.
        no-deadline-ms 60000
        judge   (fn [verdicts answer & {:keys [content rules deadline-ms]
                                        :or   {content "(def a 1)" rules [rule-a] deadline-ms no-deadline-ms}}]
                  (let [result (sut/analyze-rules-on-files
                                :mock (constantly answer) rules [{:path "src/a.clj" :content content}]
                                {:verdicts verdicts :deadline-ms deadline-ms})]
                    [(:calls result) (:files-analyzed result)
                     (update-vals (:by-rule result)
                                  (partial mapv #(or (:semantic/judge-failure %) (:rationale %))))]))
        after   (fn [answer & opts] (doto (atom {}) (as-> verdicts (apply judge verdicts answer opts))))]
    (testing "given a file judged before → its first answer and no call, whatever the judge would say now"
      (is (= [0 1 {}] (judge (after clean) a-bad)))
      (is (= [0 1 {:std/a ["a bad"]}] (judge (after a-bad) clean))))
    (testing "given an edited file → a new judgement"
      (is (= [1 1 {:std/a ["a bad"]}] (judge (after clean) a-bad :content "(def a 2)"))))
    (testing "given a rule the file was not judged by → a call about that rule only"
      (is (= [1 1 {:std/b ["some rule broken"]}] (judge (after clean) any-bad :rules [rule-a rule-b])))
      (is (= [1 1 {:std/a ["a bad"]}] (judge (after a-bad) clean :rules [rule-a rule-b]))))
    (testing "given a finding tagged with no rule → it stays with every rule that was asked about"
      (is (= [0 1 {:std/b ["some rule broken"]}]
             (judge (after any-bad :rules [rule-a rule-b]) clean :rules [rule-b]))))
    (testing "given a judge that failed or gave no readable answer → it is asked again"
      (is (= [1 1 {}] (judge (after {:success false :error {:message "down"}}) clean)))
      (is (= [1 1 {}] (judge (after (answer "no idea")) clean))))
    (testing "given no time left → a kept verdict still counts, and only an unjudged rule is a failure"
      (is (= [0 1 {}] (judge (after clean) a-bad :deadline-ms 0)))
      (is (= [0 0 {:std/b [:deadline-exceeded]}]
             (judge (after clean) a-bad :rules [rule-a rule-b] :deadline-ms 0))))
    (testing "given no atom to keep verdicts in → every judgement is a call"
      (is (= [1 1 {:std/a ["a bad"]}] (judge nil a-bad))))
    (testing "given another call that keeps a verdict while this one waits on its judge → the kept verdict"
      (let [verdicts (atom {})
            racing   (fn [_client _request]
                       (judge verdicts a-bad)
                       clean)
            result   (sut/analyze-rules-on-files :mock racing [rule-a] [{:path "src/a.clj" :content "(def a 1)"}]
                                                 {:verdicts verdicts :deadline-ms no-deadline-ms})]
        (is (= {:std/a ["a bad"]} (update-vals (:by-rule result) (partial mapv :rationale))))))
    (testing "given another call that keeps a pass while this one's judge fails → the pass, and the other rule fails"
      (let [verdicts (atom {})
            racing   (fn [_client _request]
                       (judge verdicts clean)
                       {:success false :error {:message "down"}})
            result   (sut/analyze-rules-on-files :mock racing [rule-a rule-b]
                                                 [{:path "src/a.clj" :content "(def a 1)"}]
                                                 {:verdicts verdicts :deadline-ms no-deadline-ms})]
        (is (= [:std/b] (keys (:by-rule result))))
        (is (every? :semantic/judge-failure (get-in result [:by-rule :std/b])))))
    (testing "given a judge whose backend throws → a call failure for each rule asked about, and nothing kept"
      (let [verdicts (atom {})
            down     (fn [_client _request] (throw (ex-info "backend could not start" {})))
            result   (sut/analyze-rules-on-files :mock down [rule-a] [{:path "src/a.clj" :content "(def a 1)"}]
                                                 {:verdicts verdicts :deadline-ms no-deadline-ms})]
        (is (= :completed (:status result)))
        (is (= {:std/a [:call-failed]} (update-vals (:by-rule result) (partial mapv :semantic/judge-failure))))
        (is (re-find #"backend could not start" (:rationale (first (get-in result [:by-rule :std/a])))))
        (is (= {} @verdicts))))
    (testing "given another call that keeps a pass while this one's backend throws → the pass, and the other rule fails"
      (let [verdicts (atom {})
            racing   (fn [_client _request]
                       (judge verdicts clean)
                       (throw (ex-info "backend could not start" {})))
            result   (sut/analyze-rules-on-files :mock racing [rule-a rule-b]
                                                 [{:path "src/a.clj" :content "(def a 1)"}]
                                                 {:verdicts verdicts :deadline-ms no-deadline-ms})]
        (is (= {:std/b [:call-failed]} (update-vals (:by-rule result) (partial mapv :semantic/judge-failure))))))
    (testing "given a judge whose backend is interrupted → the batch stops, and no later file is judged"
      (let [calls       (atom 0)
            interrupted (fn [_client _request]
                          (swap! calls inc)
                          (throw (InterruptedException. "process wait interrupted")))]
        (is (thrown? InterruptedException
                     (sut/analyze-rules-on-files :mock interrupted [rule-a]
                                                 [{:path "src/a.clj" :content "(def a 1)"}
                                                  {:path "src/b.clj" :content "(def b 1)"}]
                                                 {:verdicts (atom {}) :deadline-ms no-deadline-ms})))
        (is (= 1 @calls))))
    (testing "given a judge that throws an Error → it propagates"
      (is (thrown? AssertionError
                   (sut/analyze-rules-on-files :mock (fn [_client _request] (throw (AssertionError. "bug")))
                                               [rule-a] [{:path "src/a.clj" :content "(def a 1)"}]
                                               {:verdicts (atom {}) :deadline-ms no-deadline-ms}))))
    (testing "given another call that keeps a pass while this one outlasts the deadline → the pass, and the other rule fails"
      (let [verdicts (atom {})
            release  (promise)
            ;; Far longer than keeping a verdict takes, on a loaded machine too.
            keep-margin-ms 1000
            racing   (fn [_client _request]
                       (judge verdicts clean)
                       ;; Held until the deadline cancels the call.
                       @release)
            result   (sut/analyze-rules-on-files :mock racing [rule-a rule-b]
                                                 [{:path "src/a.clj" :content "(def a 1)"}]
                                                 {:verdicts verdicts :deadline-ms keep-margin-ms})]
        (deliver release clean)
        (is (= :deadline-exceeded (:status result)))
        (is (= {:std/b [:deadline-exceeded]}
               (update-vals (:by-rule result) (partial mapv :semantic/judge-failure))))))))

(deftest ^{:stratum 0} a-call-cut-off-at-the-deadline-keeps-no-verdict-test
  (testing "given a judge call that ignores its cancellation and answers after the deadline →
            the round fails on the deadline, nothing is kept, and the next round asks again"
    (let [rule     {:rule/id :std/a :rule/title "A" :rule/category "001" :rule/severity :high
                    :rule/knowledge-content "k" :rule/applies-to {:file-globs ["src/*.clj"]}}
          files    [{:path "src/a.clj" :content "(def a 1)"}]
          release  (promise)
          answered (promise)
          written  (promise)
          late     (fn [_client _request]
                     ;; An HTTP call need not stop when interrupted: wait out
                     ;; every interrupt, then answer.
                     (loop []
                       (when-not (try (deref release 20 nil)
                                      (catch InterruptedException _ nil))
                         (recur)))
                     (deliver answered true)
                     {:success true :content "[]"})
          verdicts (doto (atom {}) (add-watch ::written (fn [_ _ _ kept] (deliver written kept))))
          ;; Long enough for the call to start on a loaded machine before
          ;; the deadline cancels it.
          start-margin-ms 500
          ;; Far longer than a released call takes to answer.
          answer-wait-ms 5000
          ;; A call that kept its own answer writes just after answering.
          late-write-wait-ms 500
          cut-off  (sut/analyze-rules-on-files :mock late [rule] files
                                               {:verdicts verdicts :deadline-ms start-margin-ms})]
      (deliver release true)
      (is (true? (deref answered answer-wait-ms false)) "the call did answer, late")
      (is (= :deadline-exceeded (:status cut-off)))
      (is (= ::none (deref written late-write-wait-ms ::none)))
      (is (= {} @verdicts))
      (is (= 1 (:calls (sut/analyze-rules-on-files :mock (constantly {:success true :content "[]"})
                                                   [rule] files {:verdicts verdicts})))))))
