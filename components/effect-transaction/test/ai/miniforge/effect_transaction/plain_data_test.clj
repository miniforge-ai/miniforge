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
(ns ai.miniforge.effect-transaction.plain-data-test
  "The store writes only plain EDN data: nil, booleans, strings, numbers,
   characters, symbols, keywords, instants, UUIDs, and the maps and
   collections that hold them. Anything else is refused as `:invalid-input`
   before it is printed. The depth walk counted an atom, an exception or a
   tagged literal as one part, but the printer writes each as nested forms.
   A symbol spelled as 100,000 brackets inside one printed as 100,000 nested
   vectors, and reading it back threw StackOverflowError."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.fixtures :as fixture]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.effect-transaction.wire-text :as wire-text]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util HashMap UUID]
   [java.util.concurrent.atomic AtomicLong]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} Probe [value])

(def ^{:stratum 0} not-plain-subtype :anomalies.effect-transaction/not-plain-data)

(def ^{:stratum 0} bracket-symbol
  "A symbol whose printed text reads as vectors nested far past the bound."
  (symbol (fixture/nested-brackets fixture/far-past-the-bound)))

(def ^{:stratum 0} bracket-tag
  "A tag that prints as `#t` and then the same brackets. A tag that starts
   with a bracket prints as `#[`, which the reader refuses at once."
  (symbol (str "t" (fixture/nested-brackets fixture/far-past-the-bound))))

(def ^{:stratum 0} plain-values
  "One of each plain scalar, and a Java map and a sorted map holding them."
  (let [scalars [nil true "s" \c 'ns/sym :ns/kw (UUID/randomUUID) fixture/now
                 1 (int 1) (short 1) (byte 1) 1.5 (float 1.5) 1N (biginteger 1) 1.5M 1/3]]
    {:scalars scalars
     :java-map (HashMap. {"k" scalars})
     :sorted-map (sorted-map :a scalars)}))

(defn ^{:stratum 0} propose-without-envelope!
  "Propose `proposal` in an empty store with no envelope, so only the store
   checks it: the result, and the records the store holds after."
  [proposal]
  (let [dir (fixture/tmp-dir)
        options {:effect-class :effect/merge :grant-id (random-uuid) :proposal proposal}]
    {:result (fx/propose! dir options fixture/now)
     :records (fx/list-records dir)}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} carriers
  "Values the walk used to count as one part. The first three print as
   nested forms holding brackets nested far past the bound; the others print
   their own text."
  {:atom (atom bracket-symbol)
   :ex-info (ex-info "carrier" {:test/value bracket-symbol})
   :tagged-literal (tagged-literal bracket-tag :test/value)
   :record (->Probe :test/value)
   :custom-number (AtomicLong. 1)})

(deftest ^{:stratum 1} plain-data-is-within-the-bound-test
  (is (nil? (wire-text/past-bound plain-values))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-value-that-is-not-plain-data-passes-the-bound-test
  (doseq [[label v] carriers]
    (testing (name label)
      (is (= :plain (wire-text/past-bound {:k v}))))))

(deftest ^{:stratum 2} a-proposal-holding-a-carrier-is-refused-test
  (doseq [[label v] carriers
          [path propose!] {"with an envelope" fixture/propose-in-new-store!
                           "without an envelope" propose-without-envelope!}]
    (testing (str (name label) " " path)
      (let [{:keys [result records]} (propose! (fixture/proposal-holding v))]
        (is (= :invalid-input (:anomaly/type result)))
        (is (= not-plain-subtype (anomaly/subtype result)))
        (is (= [] records) "nothing was recorded")))))

(deftest ^{:stratum 2} a-lifecycle-write-holding-a-carrier-is-refused-test
  (doseq [[label v] carriers]
    (testing (name label)
      (let [dir (fixture/tmp-dir)
            {t :transaction} (fixture/merge-case! dir)
            failed (assoc t :effect/state :failed :effect/observed {:test/value v})
            result (store/transition! dir t failed)]
        (is (= not-plain-subtype (anomaly/subtype result)))
        (is (= t (fx/read-record dir (:effect/id t))) "the stored record is unchanged")))))
