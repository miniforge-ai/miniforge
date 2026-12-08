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
(ns ai.miniforge.gate.stale-references-prose-test
  "A producer's docstrings and comments are not its contract. Dogfood
   run 14: deleting a no-op function whose docstring named a shared key
   was denied as removing the key, and the agent copied the keys into
   code to get past the gate."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references-test :as base]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} long-literal-length
  "Characters in a string literal long enough that a backtracking
   pattern overflows the stack on it."
  200000)

(deftest ^{:stratum 0} check-passes-when-a-docstring-naming-a-key-is-deleted
  (testing "given a deleted function whose docstring names a key another
            file reads → nothing was removed"
    (let [producer "src/producer.clj"
          dir (base/temp-git-repo
               {producer (str "(ns producer)\n"
                              "(defn noop\n  \"Ignores :execution/worktree-path in `ctx`.\"\n  [ctx] ctx)\n"
                              "(defn run [ctx] ctx)")
                "tasks/runner.clj" "(ns runner)\n(get {} :execution/worktree-path)"})
          new-producer "(ns producer)\n(defn run [ctx] ctx)"
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (= {:passed? true} result)))))

(deftest ^{:stratum 0} check-denies-a-removal-a-comment-still-names
  (testing "given a renamed key the producer's comment still names → the
            consumer is listed, and the key survives nowhere"
    (let [producer "src/producer.clj"
          consumer "tasks/report.clj"
          dir (base/temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:ledger/skipped 0})"
                consumer "(ns report)\n(get {} :ledger/skipped)"})
          new-producer (str "(ns producer)\n"
                            ";; :ledger/skipped is now :ledger/torn\n"
                            "(defn read-ledger [] {:ledger/torn 0})")
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[":ledger/skipped" [consumer] []]]
             (mapv (juxt :token :files :survives-in) (:errors result)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} code-text-blanks-prose-and-keeps-code
  (testing "given keywords in a docstring, a comment and a regex literal →
            they are blanked, and a keyword in code is kept"
    (let [code (stale/code-text
                (str "(defn f\n  \"Reads :execution/worktree-path.\"\n  [ctx]\n"
                     "  ;; also :execution/comment-key\n"
                     "  (re-find #\":regex/key\" (get ctx :execution/run-id)))"))]
      (is (not (stale/token-present? code ":execution/worktree-path")))
      (is (not (stale/token-present? code ":execution/comment-key")))
      (is (not (stale/token-present? code ":regex/key")))
      (is (stale/token-present? code ":execution/run-id"))))
  (testing "given an escaped quote inside a string → the string ends at its
            closing quote"
    (let [code (stale/code-text "(f \"say \\\":inner/key\\\" here\" :after/key)")]
      (is (not (stale/token-present? code ":inner/key")))
      (is (stale/token-present? code ":after/key"))))
  (testing "given a quote character literal → it opens no string"
    (is (stale/token-present? (stale/code-text "(= c \\\") :kept/quote \"s\"")
                              ":kept/quote")))
  (testing "given a semicolon character literal → it opens no comment"
    (is (stale/token-present? (stale/code-text "(= c \\;) :kept/semi")
                              ":kept/semi")))
  (testing "given a long string literal, with or without escapes → it is
            blanked without overflowing the stack"
    (doseq [body [(apply str (repeat long-literal-length "a"))
                  (apply str (repeat (quot long-literal-length 2) "\\\""))]]
      (is (= "  :kept/after"
             (stale/code-text (str "\"" body "\" :kept/after")))))))
