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
(ns ai.miniforge.effect-transaction.lifecycle-round-trip-test
  "A lifecycle write is checked like a create: the store refuses a change
   whose bytes would read back as another record, so it never changes what
   it was given. A Float such as 0.1 printed as `0.1` and read back as a
   Double of another value, and a lone surrogate was written as `?`. Each is
   refused as `:invalid-input`, and the stored record keeps its last state.
   Text holding an unpaired surrogate is refused before it is printed,
   under its own subtype."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unstorable-subtype :anomalies.effect-transaction/unstorable)

(def ^{:stratum 0} surrogate-subtype :anomalies.effect-transaction/unpaired-surrogate)

(def ^{:stratum 0} changed-float
  "A Float whose printed text reads back as a Double of another value."
  (float 0.1))

(def ^{:stratum 0} unchanged-numbers
  "A Float whose value a Double holds exactly, and a Double: each reads
   back equal."
  [(float 1.5) 0.1])

(def ^{:stratum 0} supplementary-code-point
  "A code point outside the Basic Multilingual Plane, which UTF-16 writes
   as a surrogate pair."
  0x1F600)

(def ^{:stratum 0} high-surrogate (char 0xD800))

(def ^{:stratum 0} low-surrogate (char 0xDC00))

(defn ^{:stratum 0} write-observed!
  "Move `t` to `:failed` with `observed`, through the store's lifecycle
   write: the result."
  [dir t observed]
  (store/transition! dir t (assoc t :effect/state :failed :effect/observed observed)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} unpaired-text
  "Each kind of text the surrogate check reads, holding an unpaired half."
  {:string (str "title " high-surrogate)
   :low-half-alone (str low-surrogate "title")
   :reversed-pair (str low-surrogate high-surrogate)
   :character high-surrogate
   :keyword (keyword (str "k" high-surrogate))
   :symbol (symbol (str "s" high-surrogate))})

(def ^{:stratum 1} paired-text
  "One code point outside the Basic Multilingual Plane, a surrogate pair,
   as a string, keyword and symbol."
  (let [pair (String. (Character/toChars (int supplementary-code-point)))]
    [pair (keyword (str "k" pair)) (symbol (str "s" pair))]))

(deftest ^{:stratum 1} a-refused-outcome-stays-committing-for-reconcile-test
  (let [dir (fixture/tmp-dir)
        {g :grant t :transaction} (fixture/merge-case! dir)
        report {:effect/outcome :succeeded :effect/observed {:test/value changed-float}}
        result (fx/commit! dir t g fixture/no-usage fixture/now (constantly report))
        claimed (fx/read-record dir (:effect/id t))
        answer (fixture/probe-answer {:test/value (double changed-float)} true)
        settled (fx/reconcile! dir claimed (constantly answer) fixture/later)]
    (is (= unstorable-subtype (anomaly/subtype result)))
    (is (= :committing (:effect/state claimed)) "the claim stays")
    (is (not (contains? claimed :effect/observed)))
    (is (= :reconciled (:effect/state settled)) "reconcile settles it")
    (is (= settled (fx/read-record dir (:effect/id t))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} unpaired-surrogates-pass-the-bound-test
  (doseq [[label v] unpaired-text]
    (testing (name label)
      (is (= :surrogate (wire-text/past-bound {:k v})) "as a value")
      (is (= :surrogate (wire-text/past-bound {v :k})) "as a key")))
  (testing "a surrogate pair is one code point and passes"
    (is (nil? (wire-text/past-bound paired-text)))))

(deftest ^{:stratum 2} a-lifecycle-write-that-reads-back-changed-is-refused-test
  (doseq [[label value subtype] [[:float changed-float unstorable-subtype]
                                 [:lone-surrogate (:string unpaired-text) surrogate-subtype]]]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            {t :transaction} (fixture/merge-case! dir)
            result (write-observed! dir t {:test/value value})]
        (is (= :invalid-input (:anomaly/type result)))
        (is (= subtype (anomaly/subtype result)))
        (is (= t (fx/read-record dir (:effect/id t))) "the stored record is unchanged")))))

(deftest ^{:stratum 2} a-lifecycle-write-that-reads-back-unchanged-is-written-test
  (doseq [value (into paired-text unchanged-numbers)]
    (let [dir (fixture/tmp-dir)
          {t :transaction} (fixture/merge-case! dir)
          written (write-observed! dir t {:test/value value})]
      (is (= :failed (:effect/state written)) (pr-str value))
      (is (= written (fx/read-record dir (:effect/id t))) (pr-str value)))))

(deftest ^{:stratum 2} a-proposal-holding-an-unpaired-surrogate-is-refused-test
  (let [{:keys [result records]} (fixture/propose-in-new-store!
                                  (fixture/proposal-holding (:string unpaired-text)))]
    (is (= surrogate-subtype (anomaly/subtype result)))
    (is (= [] records) "nothing was recorded")))
