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
(ns ai.miniforge.gate.capabilities-test
  "Tests for injecting mechanical tool gates into the policy-pack registry."
  (:require
   [ai.miniforge.gate.capabilities :as sut]
   [ai.miniforge.gate.git-fixtures :refer [head-of temp-git-repo]]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.gate.lint.check-test :as lint-test]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} register-mechanical-capabilities-test
  (testing "registers the failing mechanical gates as capabilities"
    (let [available (sut/register-mechanical-capabilities!)]
      (doseq [capability-kw [:lint :format :syntax :no-secrets]]
        (is (contains? available capability-kw))
        (is (policy-pack/capability-available? capability-kw)
            (str capability-kw " should be registered"))
        (is (fn? (:check (policy-pack/get-capability capability-kw))))))))

(deftest ^{:stratum 0} no-secrets-capability-surfaces-violation-test
  (testing "a hardcoded secret surfaces as a capability violation"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :no-secrets))
          artifact {:artifact/content "(def api-key \"sk-abcdef0123456789abcdef0123456789abcd\")"
                    :artifact/path "secrets.clj"}
          result   (check artifact {})]
      (is (some? result))
      (is (= :capability (:type result)))
      (is (= :no-secrets (:capability result))))))

(deftest ^{:stratum 0} no-secrets-capability-clean-test
  (testing "a clean artifact yields nil through the no-secrets capability"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :no-secrets))
          artifact {:artifact/content "(def x 42)" :artifact/path "core.clj"}]
      (is (nil? (check artifact {}))))))

(deftest ^{:stratum 0} syntax-capability-surfaces-violation-test
  (testing "a syntax error surfaces as a capability violation through the gate"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :syntax))
          artifact {:artifact/content "(defn broken [] 42" :artifact/path "core.clj"}
          result   (check artifact {})]
      (is (some? result))
      (is (= :capability (:type result)))
      (is (= :syntax (:capability result))))))

(deftest ^{:stratum 0} scoped-syntax-capability-reads-only-its-files-test
  (testing "a :syntax rule scoped to src/** is not failed by a broken changed file outside it"
    (let [dir  (temp-git-repo {"src/core.clj" "(ns core)\n"})
          rule {:rule/id :test/syntax :rule/enabled? true :rule/severity :critical
                :rule/applies-to {:phases #{:verify} :file-globs ["src/**"]}
                :rule/detection {:type :capability :capability :syntax}
                :rule/enforcement {:action :hard-halt :message "does not read"}}
          ctx  {:policy-packs [{:pack/id "p" :pack/name "P" :pack/rules [rule]}]
                :execution/worktree-path dir}
          code (fn [content] {:code/files [{:path "src/core.clj" :content content :action :modify}]})]
      (spit (str dir "/src/core.clj") "(ns core)\n(def x 1)\n")
      (spit (str dir "/scratch.clj") "(ns scratch\n")
      (is (gate/passed? (gate/check-gate :policy-verify (code "(ns core)\n(def x 1)\n") ctx)))
      (is (not (gate/passed? (gate/check-gate :policy-verify (code "(ns core)\n(def x\n") ctx)))
          "a broken file in its scope still fails it"))))

(deftest ^{:stratum 0} lint-capability-runs-the-declared-linters-test
  (sut/register-mechanical-capabilities!)
  (testing "described as the repository's declared linters, not one tool"
    (is (= :declared-linters (get-in (policy-pack/get-capability :lint) [:meta :tool]))))
  (testing "a rule's per-file artifact is denied by the declared linter for that file"
    (let [dir   (temp-git-repo lint-test/declared-base)
          base  (head-of dir)
          _     (lint-test/write! dir {"src/wide.clj" lint-test/wide-src})
          check (:check (policy-pack/get-capability :lint))
          v     (check {:artifact/path "src/wide.clj" :code/base-refs [base]}
                       {:execution/worktree-path dir})]
      (is (= [:lint "src/wide.clj"] [(:capability v) (:artifact-path v)]))
      (is (= :stratum-lint (-> v :matches first :linter))))))

(deftest ^{:stratum 0} format-capability-surfaces-format-drift-test
  (testing "unformatted content surfaces as a deterministic format violation"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :format))
          artifact {:artifact/content           "(defn x []\n42)"
                    :artifact/formatted-content "(defn x []\n  42)"
                    :artifact/path              "core.clj"}
          result   (check artifact {})]
      (is (some? result))
      (is (= :capability (:type result)))
      (is (= :format (:capability result))))))

(deftest ^{:stratum 0} format-capability-clean-test
  (testing "formatted content yields nil"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :format))
          artifact {:artifact/content           "(defn x []\n  42)"
                    :artifact/formatted-content "(defn x []\n  42)"
                    :artifact/path              "core.clj"}]
      (is (nil? (check artifact {}))))))

(deftest ^{:stratum 0} format-capability-missing-check-fails-loud-test
  (testing "format capability never silently passes without a check contract"
    (sut/register-mechanical-capabilities!)
    (let [check    (:check (policy-pack/get-capability :format))
          artifact {:artifact/content "(defn x [] 42)"
                    :artifact/path    "core.clj"}
          result   (check artifact {})]
      (is (some? result))
      (is (= :format (:capability result)))
      (is (re-find #"requires" (:message result))))))

(deftest ^{:stratum 0} registration-idempotent-test
  (testing "repeated registration is safe and stays stable"
    (sut/register-mechanical-capabilities!)
    (let [before (policy-pack/list-capabilities)]
      (sut/register-mechanical-capabilities!)
      (is (= (set (filter #{:lint :format :syntax :no-secrets} before))
             (set (filter #{:lint :format :syntax :no-secrets}
                          (policy-pack/list-capabilities))))))))
