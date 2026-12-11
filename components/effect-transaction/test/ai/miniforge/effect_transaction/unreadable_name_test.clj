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
(ns ai.miniforge.effect-transaction.unreadable-name-test
  "The store refuses a record holding a symbol or keyword whose printed text
   does not read back as itself, as `:invalid-input`, and writes nothing.
   The printer writes a name's text unescaped. A symbol spelled as 100,000
   brackets is one part at one level, so the depth bound passed it, but it
   printed as 100,000 nested vectors. Reading that back threw
   StackOverflowError out of `propose!`. A string prints quoted, so the same
   brackets in a string are stored."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nesting
  "Levels a crafted name's text nests: far past `wire-text/max-depth`, and
   deep enough to overflow an unbounded EDN reader on any default stack."
  100000)

(def ^{:stratum 0} file-separator
  "A control character Java's `Character/isWhitespace` counts as whitespace,
   so the EDN reader skips it, though the regex class `\\s` does not match it."
  (char 0x1C))

(def ^{:stratum 0} unreadable-subtype :anomalies.effect-transaction/unreadable-name)

(defn ^{:stratum 0} nested-brackets
  "Text that reads as vectors nested `n` levels deep."
  [n]
  (str (apply str (repeat n "[")) (apply str (repeat n "]"))))

(defn ^{:stratum 0} chained-discards
  "Text that reads as `n` nested discards of the symbol `x`."
  [n]
  (str (apply str (repeat n "#_")) "x"))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} unreadable-names
  "Names whose printed text reads back as another value. Each but the last
   overflowed the reader's stack before the check. The keyword's text needs
   one token character after its colon, or the reader refuses `:` alone."
  {:bracket-symbol (symbol (nested-brackets nesting))
   :bracket-keyword (keyword (str "k" (nested-brackets nesting)))
   :discard-symbol (symbol (chained-discards nesting))
   :whitespace-symbol (symbol (str file-separator (nested-brackets nesting)))
   :nil-symbol (symbol "nil")})

(def ^{:stratum 1} readable-values
  "Values whose printed text reads back as themselves. A string prints
   quoted, so its brackets stay inside one token."
  {:namespaced-symbol 'ns/sym
   :namespaced-keyword :ns/kw
   :bracket-string (nested-brackets nesting)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-name-that-reads-back-changed-passes-the-bound-test
  (doseq [[label v] unreadable-names]
    (testing (name label)
      (is (= :name (wire-text/past-bound {:k v})) "as a value")
      (is (= :name (wire-text/past-bound {v :k})) "as a key")))
  (doseq [[label v] readable-values]
    (testing (name label)
      (is (nil? (wire-text/past-bound {:k v}))))))

(deftest ^{:stratum 2} a-proposal-holding-an-unreadable-name-is-refused-test
  (doseq [[label v] unreadable-names]
    (testing (name label)
      (let [{:keys [result records]} (fixture/propose-in-new-store! (fixture/proposal-holding v))]
        (is (= :invalid-input (:anomaly/type result)))
        (is (= unreadable-subtype (anomaly/subtype result)))
        (is (= [] records) "nothing was recorded")))))

(deftest ^{:stratum 2} a-lifecycle-write-holding-an-unreadable-name-is-refused-test
  (doseq [label [:bracket-symbol :bracket-keyword]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            {t :transaction} (fixture/merge-case! dir)
            observed {:test/value (unreadable-names label)}
            failed (assoc t :effect/state :failed :effect/observed observed)
            result (store/transition! dir t failed)]
        (is (= unreadable-subtype (anomaly/subtype result)))
        (is (= t (fx/read-record dir (:effect/id t))) "the stored record is unchanged")))))

(deftest ^{:stratum 2} a-proposal-holding-readable-values-is-recorded-test
  (doseq [[label v] readable-values]
    (testing (name label)
      (let [{:keys [result records]} (fixture/propose-in-new-store! (fixture/proposal-holding v))]
        (is (= v (get-in result [:effect/proposal :test/value])))
        (is (= [result] records) "it reads back as stored")))))
