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

(defn- ^{:stratum 0} problem [entry]
  (let [entries [(assoc entry :criterion 1)]]
    (:problem (first (evidence/findings 1 entries change/changed change/new-names)))))

(defn- ^{:stratum 0} caller [line cited & {:as more}]
  (merge {:met? true :file change/source-path :quote line :name cited} more))

(deftest ^{:stratum 0} defined-names-test
  (testing "a created file's definitions are new, past their metadata"
    (is (= #{"f" "g"}
           (evidence/defined-names
             [{:path change/source-path :action :create
               :content "(defn- ^{:stratum 0} f [])\n(def ^:private g 1)\n(defmethod h :x [_])"}]
             nil))))
  (testing "a definition an added line binds is new; one the change only edits is not"
    (is (= #{"added"}
           (evidence/defined-names
             [{:path change/source-path :action :modify :content ""}]
             "--- a/x\n+++ b/x\n-(defn edited [a]\n+(defn edited [a b]\n+(defn added [])\n"))))
  (testing "a definition moved into a created file is not new"
    (is (empty? (evidence/defined-names
                  [{:path change/source-path :action :create :content "(defn moved [])"}]
                  "--- a/x\n+++ b/x\n-(defn moved [])\n")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} criterion-without-evidence-test
  (let [entries [(assoc (caller "(run-checks" change/new-fn) :criterion 1)]]
    (is (= [{:criterion 2 :problem :criterion/no-evidence}]
           (evidence/findings 2 entries change/changed change/new-names)))))

(deftest ^{:stratum 1} behavior-evidence-test
  (testing "a changed source line that calls the code meets the criterion"
    (is (nil? (problem (caller "(run-checks ctx :strict)" change/new-fn)))))
  (testing "an alias before the name, and an elided or unclosed quote, still match"
    (is (nil? (problem (caller "(check/all ...)" "check/all"))))
    (is (nil? (problem (caller "(run-checks … :strict" change/new-fn)))))
  (testing "each way a citation fails names its problem"
    (is (= :criterion/unmet (problem (caller "(run-checks ctx" change/new-fn :met? false))))
    (is (= :evidence/test-caller (problem (caller "(core/run! {})" "run!" :file change/test-path))))
    (is (= :evidence/quote-not-in-file (problem (caller "(run-checks other)" change/new-fn))))
    (is (= :evidence/name-not-in-quote (problem (caller "(run-checks ctx" "run"))))
    (is (= :evidence/definition-quoted (problem (caller "(defn- ^{:stratum 0} run-checks [ctx]" change/new-fn))))
    (is (= :evidence/incomplete (problem (dissoc (caller "(run-checks" change/new-fn) :quote))))
    (is (= :evidence/unknown-kind (problem (caller "(run-checks" change/new-fn :kind :test))))))

(deftest ^{:stratum 1} unchanged-caller-test
  (testing "a file the change left alone is not read"
    (is (nil? (problem (caller "(old-fn x)" "old-fn" :file change/unchanged-path)))))
  (testing "but nothing unchanged can call code the change defines"
    (is (= :evidence/unchanged-caller
           (problem (caller "(run-checks x)" change/new-fn :file change/unchanged-path))))))

(deftest ^{:stratum 1} code-and-file-evidence-test
  (testing "a deftest in a changed test file shows a :code criterion met"
    (is (nil? (problem {:met? true :kind :code :file change/test-path :name "run-checks-test"}))))
  (testing "a :code citation names a test that is there, in a test file"
    (is (= :evidence/test-not-in-file
           (problem {:met? true :kind :code :file change/test-path :name "other-test"})))
    (is (= :evidence/not-a-test
           (problem {:met? true :kind :code :file change/source-path :name "run-checks-test"}))))
  (testing "a :file citation names a file the change touched"
    (is (nil? (problem {:met? true :kind :file :file change/doc-path})))
    (is (= :evidence/file-not-in-change
           (problem {:met? true :kind :file :file change/unchanged-path})))))

(deftest ^{:stratum 1} any-entry-meets-its-criterion-test
  (let [missed (assoc (caller "(run-checks nope" change/new-fn) :criterion 1)
        shown  (assoc (caller "(run-checks ctx" change/new-fn) :criterion 1)]
    (testing "a criterion cited twice, as split sessions cite it, is met by either entry"
      (is (empty? (evidence/findings 1 [missed shown] change/changed change/new-names))))
    (testing "when none shows it, the first entry and its problem are reported"
      (is (= [{:criterion 1 :problem :evidence/quote-not-in-file :entry missed}]
             (evidence/findings 1 [missed] change/changed change/new-names))))))
