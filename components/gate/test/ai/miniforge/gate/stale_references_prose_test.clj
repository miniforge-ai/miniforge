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
  "A producer's docstrings, comments, rich comments and discarded forms
   are not its contract. Dogfood run 14: deleting a no-op function whose
   docstring named a shared key was denied as removing the key, and the
   agent copied the keys into code to get past the gate. Dogfood
   2026-12-06: deleting example lines from a rich comment was denied as
   removing the keys they named."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.git-fixtures :refer [temp-git-repo]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} long-literal-length
  "Characters in a string literal long enough that a backtracking
   pattern overflows the stack on it."
  200000)

(def ^{:stratum 0} producer
  "The changed producer file in each gate fixture."
  "src/producer.clj")

(def ^{:stratum 0} consumer
  "A file outside the change that imports or reads the producer."
  "tasks/runner.clj")

(deftest ^{:stratum 0} removed-tokens-skip-unevaluated-forms-anywhere
  (testing "given a discarded def, a qualified rich comment nested in a fn,
            or a rich comment after `v'`, headed past `#_` or metadata, or
            whose head a character literal ends, deleted → no token is removed"
    (is (= [] (stale/removed-tokens ["(ns a)\n#_(def workflow {:workflow/id 1})"] ["(ns a)"])))
    (is (= [] (stale/removed-tokens ["(ns a)\n(defn f [] (clojure.core/comment (def workflow {:workflow/id 1})) 1)"]
                                    ["(ns a)\n(defn f [] 1)"])))
    (is (= [] (stale/removed-tokens ["(ns a)\nv'(comment (def workflow {:workflow/id 1}))"] ["(ns a)\nv'"])))
    (doseq [head ["#_ :ignored comment" "^:m comment" "#^:m comment" "comment\\a"]]
      (is (= [] (stale/removed-tokens [(str "(ns a)\n(" head " {:ledger/skipped 0})")] ["(ns a)"])))))
  (testing "given rich comments as a map value, set members or map keys,
            some beside a number equal to their offset, beside a removed
            read → the read is not removed"
    (doseq [coll ["{:example (clojure.core/comment :unused)}" "#{(clojure.core/comment :a) (clojure.core/comment :b)}"
                  "{(clojure.core/comment :a) 1 (clojure.core/comment :b) 2}" "#{22 (clojure.core/comment :a)}"
                  "{23 1 (clojure.core/comment :a) 2}"]]
      (is (= [] (stale/removed-tokens [(str "(ns a)\n(def opts " coll ")\n(defn f [m] (get m :read/only))")]
                                      [(str "(ns a)\n(def opts " coll ")\n(defn f [m] m)")])))))
  (testing "given a key right before a rich comment, deleted → it is removed"
    (is (= [":ledger/skipped"] (stale/removed-tokens ["(ns a)\n(def d [:ledger/skipped(clojure.core/comment :x)])"]
                                                     ["(ns a)\n(def d [(clojure.core/comment :x)])"]))))
  (testing "given a comment list in quoted data, or a call to a local named
            comment → its key is still produced, so removing it is removed"
    (doseq [quoted ["'[(comment {:ledger/skipped 0})]" "' (comment {:ledger/skipped 0})"
                    "(quote [(comment {:ledger/skipped 0})])" "(^:m quote [(comment {:ledger/skipped 0})])"
                    "(fn [comment] (comment {:ledger/skipped 0}))" "(#^:m quote [(clojure.core/comment {:ledger/skipped 0})])"]]
      (is (= [":ledger/skipped"] (stale/removed-tokens [(str "(ns a)\n(def defaults " quoted ")")]
                                                       ["(ns a)\n(def defaults '[])"]))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-producer-change
  "Commit `producer` at `before` beside `files` ({path content}), rewrite
   it to `after` in the worktree, and run the gate on that change."
  [before after files]
  (let [dir (temp-git-repo (assoc files producer before))]
    (spit (str dir "/" producer) after)
    (check/check-stale-references
     {:code/files [{:path producer :content after :action :modify}]}
     {:execution/worktree-path dir})))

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
  (testing "given named and unicode character literals → no part of a name
            is left as a token"
    (let [code (stale/code-text "[\\space \\newline \\u0041]")]
      (is (not-any? #(stale/token-present? code %) ["pace" "ewline" "0041"]))))
  (testing "given a space character literal → it ends at the next whitespace,
            as the reader's does"
    (is (stale/token-present? (stale/code-text "[\\  :kept/key]") ":kept/key")))
  (testing "given a character literal before a non-ASCII space → it ends
            there, as the reader's does"
    (is (stale/token-present?
         (stale/code-text (str "[\\a" (char 0x3000) ":kept/key]"))
         ":kept/key")))
  (testing "given a regex literal that escapes a newline → it ends at its own
            closing quote, and the code before the next string is kept"
    (is (= #{"kept-def" ":kept/key"}
           (stale/content-tokens
            (stale/code-text
             "(def p #\"a\\\nb\")\n(def kept-def :kept/key)\n(f \"s\")")))))
  (testing "given a line comment ended by a carriage return → the code
            after it is kept"
    (is (stale/token-present? (stale/code-text ";; note\r(f :kept/key)")
                              ":kept/key")))
  (testing "given a string type hint → the def it hints is still read"
    (is (contains? (stale/content-tokens
                    (stale/code-text "(def ^\"[B\" ledger-bytes (byte-array 0))"))
                   "ledger-bytes")))
  (testing "given a long string literal, with or without escapes → it
            becomes an empty literal without overflowing the stack"
    (doseq [body [(apply str (repeat long-literal-length "a"))
                  (apply str (repeat (quot long-literal-length 2) "\\\""))]]
      (is (= "\"\" :kept/after"
             (stale/code-text (str "\"" body "\" :kept/after")))))))

(deftest ^{:stratum 1} code-text-blanks-unevaluated-forms
  (testing "given a rich comment holding a long string literal, then a
            discarded form → both are blanked without overflowing the
            stack, and the code after them is kept"
    (is (= #{":kept/after"}
           (stale/content-tokens
            (stale/code-text
             (str "(comment \"" (apply str (repeat long-literal-length "a")) "\")\n"
                  "#_:gone/key :kept/after")))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-passes-when-a-docstring-naming-a-key-is-deleted
  (testing "given a deleted function whose docstring names a key another
            file reads → nothing was removed"
    (is (= {:passed? true}
           (check-producer-change
            (str "(ns producer)\n"
                 "(defn noop\n  \"Ignores :execution/worktree-path in `ctx`.\"\n  [ctx] ctx)\n"
                 "(defn run [ctx] ctx)")
            "(ns producer)\n(defn run [ctx] ctx)"
            {consumer "(ns runner)\n(get {} :execution/worktree-path)"})))))

(deftest ^{:stratum 2} check-denies-a-removal-a-comment-still-names
  (testing "given a renamed key the producer's comment still names → the
            consumer is listed, and the key survives nowhere"
    (is (= [[":ledger/skipped" [consumer] []]]
           (->> (check-producer-change
                 "(ns producer)\n(defn read-ledger [] {:ledger/skipped 0})"
                 (str "(ns producer)\n"
                      ";; :ledger/skipped is now :ledger/torn\n"
                      "(defn read-ledger [] {:ledger/torn 0})")
                 {consumer "(ns runner)\n(get {} :ledger/skipped)"})
                :errors
                (mapv (juxt :token :files :survives-in)))))))

(deftest ^{:stratum 2} check-denies-removing-a-def-a-character-literal-spells
  (testing "given a removed `pace` in a producer that keeps a `\\space`
            literal → the importer that calls it is listed"
    (let [kept "(defn pad [s] (str s \\space))"]
      (is (= [["pace" [consumer]]]
             (->> (check-producer-change
                   (str "(ns producer)\n(defn pace [] 1)\n" kept)
                   (str "(ns producer)\n" kept)
                   {consumer "(ns runner (:require [producer :as p]))\n(p/pace)"})
                  :errors
                  (mapv (juxt :token :files))))))))

(deftest ^{:stratum 2} check-denies-removing-a-string-hinted-def
  (testing "given a removed def with a string type hint → the importer that
            reads it is listed"
    (is (= [["ledger-bytes" [consumer]]]
           (->> (check-producer-change
                 "(ns producer)\n(def ^\"[B\" ledger-bytes (byte-array 0))\n(defn f [] 1)"
                 "(ns producer)\n(defn f [] 1)"
                 {consumer "(ns runner (:require [producer :as p]))\n(alength p/ledger-bytes)"})
                :errors
                (mapv (juxt :token :files)))))))

(deftest ^{:stratum 2} check-passes-when-rich-comment-examples-are-deleted
  (testing "given deleted rich-comment lines that alone name keys and a def
            an importer reads → nothing was removed"
    (is (= {:passed? true}
           (check-producer-change
            (str "(ns producer)\n(defn run [ctx] ctx)\n"
                 "(comment\n"
                 "  (run {:gates [:syntax :no-secrets]})\n"
                 "  (def workflow {:workflow/id :test})\n"
                 "  :leave-this-here)")
            "(ns producer)\n(defn run [ctx] ctx)\n(comment\n  :leave-this-here)"
            {consumer (str "(ns runner (:require [producer :as p]))\n"
                           "(p/run {:workflow/id p/workflow :gates [:no-secrets]})")})))))

(deftest ^{:stratum 2} check-denies-a-removal-an-unevaluated-form-still-names
  (doseq [[shows kept] {"a rich comment" "(comment\n  {:ledger/skipped 0})"
                        "a discarded form" "#_{:ledger/skipped 0}"}]
    (testing (str "given a renamed key " shows " still names → the consumer
                   is listed, and the key survives nowhere")
      (is (= [[":ledger/skipped" [consumer] []]]
             (->> (check-producer-change
                   "(ns producer)\n(defn read-ledger [] {:ledger/skipped 0})"
                   (str "(ns producer)\n(defn read-ledger [] {:ledger/torn 0})\n" kept)
                   {consumer "(ns runner)\n(get {} :ledger/skipped)"})
                  :errors
                  (mapv (juxt :token :files :survives-in))))))))

(deftest ^{:stratum 2} check-reads-the-code-after-a-rich-comment
  (testing "given a rich comment whose string and character literal hold
            unbalanced parens, ahead of code that renames a key → the
            consumer is listed"
    (let [example "(comment\n  (str \"(\" \\( :example))\n"]
      (is (= [[":ledger/skipped" [consumer]]]
             (->> (check-producer-change
                   (str "(ns producer)\n" example "(defn read-ledger [] {:ledger/skipped 0})")
                   (str "(ns producer)\n" example "(defn read-ledger [] {:ledger/torn 0})")
                   {consumer "(ns runner)\n(get {} :ledger/skipped)"})
                  :errors
                  (mapv (juxt :token :files))))))))
