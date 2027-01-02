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
(ns ai.miniforge.agent.reviewer.criteria-evidence-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.criteria-evidence :as evidence]
   [ai.miniforge.agent.reviewer.criteria-evidence-test-support :as change]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} problem
  ([entry] (problem entry {}))
  ([entry unchanged]
   (let [entries [(assoc entry :criterion 1)]]
     (:problem (first (evidence/findings 1 entries change/changed unchanged))))))

(defn- ^{:stratum 0} caller [line cited & {:as more}]
  (merge {:met? true :file change/source-path :quote line :name cited} more))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} criterion-without-evidence-test
  (let [entries [(assoc (caller change/live-call change/new-fn) :criterion 1)]]
    (is (= [{:criterion 2 :problem :criterion/no-evidence}]
           (evidence/findings 2 entries change/changed {})))))

(deftest ^{:stratum 1} behavior-evidence-test
  (testing "live code that calls the name meets the criterion, though a comment also matches the quote"
    (is (nil? (problem (caller change/live-call change/new-fn)))))
  (testing "an alias before the name, and an elided or unclosed quote, still match"
    (is (nil? (problem (caller "(check/all ...)" "check/all"))))
    (is (nil? (problem (caller "(check/all ctx" "all"))))
    (is (nil? (problem (caller "(run-checks … :strict" change/new-fn)))))
  (testing "each way a citation fails names its problem"
    (is (= :criterion/unmet (problem (caller change/live-call change/new-fn :met? false))))
    (is (= :evidence/test-caller (problem (caller "(core/run! {})" "run!" :file change/test-path))))
    (is (= :evidence/test-caller (problem (caller "run_checks(client)" "run_checks" :file change/tests-dir-path))))
    (is (= :evidence/quote-not-in-file (problem (caller "(run-checks other)" change/new-fn))))
    (is (= :evidence/incomplete (problem (dissoc (caller change/live-call change/new-fn) :quote))))
    (is (= :evidence/unknown-kind (problem (caller change/live-call change/new-fn :kind :test))))
    (is (= :evidence/unreadable (problem (caller "(defn f" "f" :file change/broken-path))))))

(deftest ^{:stratum 1} quote-must-match-live-code-test
  (testing "a quote that matches only a comment, a definition, a rich comment block, a form every platform discards or quotes, or a discarded form in a syntax-quote shows no use"
    (is (= :evidence/no-live-use (problem (caller "(run-checks ctx :loose)" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "(defn- ^{:stratum 0} run-checks [ctx]" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "run-checks [ctx]" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "(run-checks {} :strict" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "(run-checks ctx :dropped)" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "(run-checks ~ctx :macro)" change/new-fn))))
    (is (= :evidence/no-live-use (problem (caller "(run-checks ctx :quoted)" change/new-fn)))))
  (testing "the name must be a symbol the quote holds, of the alias given, outside the ns form"
    (is (= :evidence/no-live-use (problem (caller change/live-call "run"))))
    (is (= :evidence/no-live-use (problem (caller "(check/all ctx" "other/all"))))
    (is (= :evidence/no-live-use (problem (caller "[ai.x.check :as check]" "check"))))))

(deftest ^{:stratum 1} file-not-found-test
  (testing "no kind of evidence may cite a file it is given no text of"
    (is (= :evidence/file-not-found (problem (caller change/old-call change/old-fn :file change/unchanged-path))))
    (is (= :evidence/file-not-found (problem {:met? true :kind :file :file change/unchanged-path})))))

(deftest ^{:stratum 1} unchanged-file-test
  (testing "a live use in a file the change left alone shows a criterion met before the change: of a var a changed file defines only in rich comment blocks, bare or qualified, or that a changed file only passes to a call whose head starts with def, or only in a form every platform discards or a syntax-quote template, or of a keyword; a rich comment block's head may be qualified with clojure.core or cljs.core"
    (is (nil? (problem (caller change/old-call change/old-fn :file change/unchanged-path) change/unchanged)))
    (is (nil? (problem (caller change/keyword-call ":x/run-checks" :file change/unchanged-path) change/unchanged)))
    (is (nil? (problem (caller change/dropped-call "dropped-fn" :file change/unchanged-path) change/unchanged)))
    (is (nil? (problem (caller change/templated-call "spawned" :file change/unchanged-path) change/unchanged))))
  (testing "but not a use of a var or method a changed file defines, at top level, in a reader conditional inside a do, in a definition's initializer, in a syntax-quote's unquote or in an extend-type, directly or in a reader conditional, nested or spliced, or named or given parameters by one, or in an extend's method map, or in a form whose head is qualified with cljs.core, whose changed behavior a test in the change shows; nor of one named by a dotted path or a record's constructor"
    (doseq [[call cited] [[change/changed-var-call change/new-fn] [change/nested-call "nested-fn"] [change/helper-call "helper"] [change/struct-call "layout"] [change/inline-call "twice"]
                          [change/method-call "stop"] [change/conditional-method-call "halt"] [change/spliced-method-call "pause"] [change/nested-method-call "resume"] [change/spliced-nested-method-call "retire"]
                          [change/conditional-name-call "guard"] [change/spliced-conditional-method-call "drain"] [change/conditional-params-method-call "reset"]
                          [change/dotted-call "ai.x.core.run-checks"] [change/constructor-call "Job."] [change/extended-call "finish"] [change/cljs-method-call "settle"]
                          [change/unquoted-call "snapshot-fn"]]]
      (is (= :evidence/changed-definition (problem (caller call cited :file change/unchanged-path) change/unchanged)) cited)))
  (testing "nor a use of a whole word of a changed file not read as Clojure forms, which may define it, the word cited whole or as the last part of a qualified name, a global `::` name too, though not a word inside another name"
    (is (= :evidence/changed-definition (problem (caller change/script-call "run_checks" :file change/unchanged-script-path) change/unchanged)))
    (is (= :evidence/changed-definition (problem (caller change/dotted-script-call "check.run_checks" :file change/unchanged-script-path) change/unchanged)))
    (is (= :evidence/changed-definition (problem (caller change/global-native-call "::run_checks" :file change/unchanged-native-path) change/unchanged)))
    (is (empty? (evidence/findings 1 [(assoc (caller change/dotted-script-call "run_checks" :file change/unchanged-script-path) :criterion 1)] {change/script-path "def run(ctx):\n    return check_all(ctx)\n"} change/unchanged)))
    (is (= :evidence/changed-definition (problem (caller change/broken-call "f" :file change/unchanged-path) change/unchanged))))
  (testing "nor a :file citation of a file the change left alone or deleted: it names a file the change added or edited"
    (is (= :evidence/not-edited (problem {:met? true :kind :file :file change/unchanged-path} change/unchanged)))
    (is (= :evidence/not-edited (problem {:met? true :kind :file :file change/deleted-path})))))

(deftest ^{:stratum 1} code-and-file-evidence-test
  (testing "a live deftest in a changed test file shows a :code criterion met"
    (is (nil? (problem {:met? true :kind :code :file change/test-path :name "run-checks-test"}))))
  (testing "a :code citation names a live test, in a test file"
    (is (= :evidence/test-not-in-file (problem {:met? true :kind :code :file change/test-path :name "ghost-test"})))
    (is (= :evidence/not-a-test (problem {:met? true :kind :code :file change/source-path :name "run-checks-test"}))))
  (testing "a :file citation names a file the change touched"
    (is (nil? (problem {:met? true :kind :file :file change/doc-path})))))

(deftest ^{:stratum 1} text-file-evidence-test
  (testing "a file that is not Clojure is matched as text, the name a whole word of the quote"
    (is (nil? (problem (caller "check_all(ctx)" "check_all" :file change/script-path))))
    (is (= :evidence/no-live-use (problem (caller "check_all(ctx)" "check" :file change/script-path))))))

(deftest ^{:stratum 1} any-entry-meets-its-criterion-test
  (let [missed (assoc (caller "(run-checks nope" change/new-fn) :criterion 1)
        shown  (assoc (caller change/live-call change/new-fn) :criterion 1)]
    (testing "a criterion cited twice, as split sessions cite it, is met by either entry"
      (is (empty? (evidence/findings 1 [missed shown] change/changed {}))))
    (testing "when none shows it, the first entry and its problem are reported"
      (is (= [{:criterion 1 :problem :evidence/quote-not-in-file :entry missed}]
             (evidence/findings 1 [missed] change/changed {}))))))
