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
(ns ai.miniforge.cli.main.commands.semantic-judge-test
  "The scan's semantic pass refuses every rule its judge did not complete:
   one that timed out, one that failed, each rule when judging throws, and
   the pass itself when loading its rules throws. A refused rule makes the
   scan incomplete, so a judge that could not judge never reads as clean.
   The judge, the LLM client and the standards are stubbed."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.scan.semantic :as sut]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.interface :as semantic]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private finding
  "A violation the judge found."
  {:rule/id :std/c :file "core.clj" :line 1})

(defn- ^{:stratum 0} result
  "A judge result for `rule-id` with `status` and `extra` keys."
  [rule-id status & {:as extra}]
  (merge {:rule/id rule-id :violations [] :files-analyzed 1 :duration-ms 1 :status status} extra))

(defn- ^{:stratum 0} refused-as
  "`[<type> <rule id>]` of each refusal in `pass`."
  [pass]
  (mapv (juxt :anomaly/type (comp :rule/id :anomaly/data)) (:rules-refused pass)))

(defn- ^{:stratum 0} run-pass
  "Run the semantic pass over the behavioral rules `rule-ids`, each with a
   file to judge, with `judge` standing in for `analyze-rules-parallel` and
   `client` for `llm/create-client`. Returns `{:pass :output}`."
  [rule-ids client judge]
  (let [pass (atom nil)
        output (with-out-str
                 (with-redefs [policy-pack/compile-standards-pack (fn [_] {:success? true :pack {:pack/rules []}})
                               semantic/behavioral-rules         (fn [_] (mapv #(hash-map :rule/id %) rule-ids))
                               semantic/select-files-for-rule    (fn [& _] ["core.clj"])
                               llm/create-client                 client
                               semantic/analyze-rules-parallel   judge]
                   (reset! pass (sut/run-semantic-analysis "." "standards"))))]
    {:pass @pass :output output}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-rule-the-judge-did-not-complete-is-refused-test
  (let [{:keys [pass]} (run-pass [:std/a :std/b :std/c] (constantly :client)
                                 (fn [& _] [(result :std/a :timeout)
                                            (result :std/b :error :error "rate limited")
                                            (result :std/c :completed :violations [finding])]))
        [_ failed] (:rules-refused pass)]
    (is (= [[:timeout :std/a] [:unavailable :std/b]] (refused-as pass)))
    (is (re-find #"rate limited" (:anomaly/message failed)))
    (is (= [finding] (:violations pass)) "a completed rule's findings are kept")))

(deftest ^{:stratum 1} judging-that-throws-refuses-every-rule-test
  (let [{:keys [pass output]} (run-pass [:std/a :std/b] (fn [& _] (throw (ex-info "no LLM" {})))
                                        (fn [& _] (throw (ex-info "not reached" {}))))]
    (is (re-find #"Semantic analysis unavailable: no LLM" output))
    (is (= [[:unavailable :std/a] [:unavailable :std/b]] (refused-as pass)))
    (is (every? #(re-find #"no LLM" (:anomaly/message %)) (:rules-refused pass)))))

(deftest ^{:stratum 1} a-pass-that-cannot-load-its-rules-is-refused-test
  (testing "loading the rules throws: the pass judges none and refuses itself"
    (let [pass   (atom nil)
          output (with-out-str
                   (with-redefs [policy-pack/compile-standards-pack (fn [_] {:success? true :pack {:pack/rules []}})
                                 semantic/behavioral-rules (fn [_] (throw (IllegalStateException. "bad pack")))]
                     (reset! pass (sut/run-semantic-analysis "." "standards"))))]
      (is (re-find #"Semantic analysis unavailable: bad pack" output))
      (is (= [[:unavailable :semantic-pass]] (refused-as @pass))))))
