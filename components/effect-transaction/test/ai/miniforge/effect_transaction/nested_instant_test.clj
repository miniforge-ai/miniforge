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
(ns ai.miniforge.effect-transaction.nested-instant-test
  "A record the store accepts reads back as it was written, wherever its
   instants sit (#2745). Before the fix an Instant outside the two
   top-level instant fields printed as `#object[java.time.Instant ...]`,
   and every later read of that record failed."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.effect-transaction.store :as store]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.sql Timestamp]
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-08-01T00:00:00Z"))

(def ^{:stratum 0} observed-at
  "Nanosecond precision, which a java.util.Date cannot hold."
  (Instant/parse "2026-08-01T00:00:01.123456789Z"))

(def ^{:stratum 0} old-record-id #uuid "6f1c2a52-8d3e-4b0f-9a57-3c1d2e4f5a60")

(def ^{:stratum 0} old-record-text
  "A record exactly as the store wrote it before #2745: top-level instants
   as ISO text, a nested java.util.Date in Clojure's own `#inst` form, and
   namespaced-map syntax from clojure.main's printer bindings."
  (str "#:effect{:id #uuid \"6f1c2a52-8d3e-4b0f-9a57-3c1d2e4f5a60\", :class :effect/merge, "
       ":grant-id #uuid \"0b7e4d21-5c3a-4f8e-b912-7a6d5e4c3b2a\", "
       ":proposal {:pr/repo \"miniforge-ai/miniforge\", :pr/number 42, "
       ":opsv/envelope #:envelope{:at #inst \"2026-08-01T00:00:00.120-00:00\"}}, "
       ":state :proposed, :at \"2026-08-01T00:00:00Z\", :updated-at \"2026-08-01T00:00:00Z\"}"))

(defn ^{:stratum 0} tmp-dir []
  (str (.toFile (Files/createTempDirectory "fx-nested-instant-test" (into-array FileAttribute [])))))

(defn ^{:stratum 0} failed-with
  "Move `proposed` to :failed through the store's lifecycle write, which
   publishes with `replace!`."
  [dir proposed observed]
  (let [failed (assoc proposed
                      :effect/state :failed
                      :effect/observed observed)]
    (store/transition! dir proposed failed)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record
  [overrides]
  (merge {:effect/id (random-uuid)
          :effect/class :effect/merge
          :effect/grant-id (random-uuid)
          :effect/proposal {:pr/repo "miniforge-ai/miniforge" :pr/number 42}
          :effect/state :proposed
          :effect/at now
          :effect/updated-at now}
         overrides))

(deftest ^{:stratum 1} record-in-the-old-format-still-reads-test
  (let [dir (tmp-dir)]
    (spit (store/record-file dir old-record-id) old-record-text :encoding "UTF-8")
    (is (= {:effect/id old-record-id
            :effect/class :effect/merge
            :effect/grant-id #uuid "0b7e4d21-5c3a-4f8e-b912-7a6d5e4c3b2a"
            :effect/proposal {:pr/repo "miniforge-ai/miniforge"
                              :pr/number 42
                              :opsv/envelope {:envelope/at (Instant/parse "2026-08-01T00:00:00.120Z")}}
            :effect/state :proposed
            :effect/at now
            :effect/updated-at now}
           (fx/read-record dir old-record-id)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} lifecycle-record-holding-an-anomaly-reads-back-as-written-test
  (let [dir (tmp-dir)
        proposed (store/create! dir (record {}))
        refusal (anomaly/anomaly :unavailable "provider refused" {:attempt 1})
        failed (failed-with dir proposed {:opsv/dispatch-refusal refusal})]
    (is (inst? (:anomaly/at refusal)) "an anomaly carries an instant from construction")
    (is (= failed (fx/read-record dir (:effect/id proposed))))
    (testing "one such record does not make the whole store unlistable"
      (is (= [failed] (fx/list-records dir))))
    (testing "the next compare-and-set matches the record read back"
      (let [reconciled (assoc failed :effect/state :reconciled)]
        (is (= reconciled (store/transition! dir failed reconciled)))))))

(deftest ^{:stratum 2} proposal-holding-a-nested-instant-reads-back-as-written-test
  (let [dir (tmp-dir)
        proposed (record {:effect/proposal {:pr/repo "miniforge-ai/miniforge"
                                            :opsv/envelope {:envelope/at observed-at}}})]
    (is (= proposed (store/create! dir proposed)))
    (is (= proposed (fx/read-record dir (:effect/id proposed)))
        "nanoseconds survive: the instant is not narrowed to a Date")))

(deftest ^{:stratum 2} nested-date-reads-back-as-an-instant-test
  ;; The store has one instant type, Instant, as it already does for the
  ;; top-level fields. A Date reads back as the Instant of the same moment,
  ;; and the write returns the record in that form, so the returned record
  ;; is the next compare-and-set's expected value.
  (let [dir (tmp-dir)
        proposed (store/create! dir (record {}))
        at (Date/from (Instant/parse "2026-08-01T00:00:00.120Z"))
        failed (failed-with dir proposed {:observed/at at})
        read-back (fx/read-record dir (:effect/id proposed))
        reconciled (assoc failed :effect/state :reconciled)]
    (is (= (.toInstant at) (get-in read-back [:effect/observed :observed/at])))
    (is (= failed read-back))
    (is (= reconciled (store/transition! dir failed reconciled)))))

(deftest ^{:stratum 2} nested-timestamp-keeps-its-nanoseconds-test
  (let [dir (tmp-dir)
        proposed (record {:effect/proposal {:pr/repo "miniforge-ai/miniforge"
                                            :db/written-at (Timestamp/from observed-at)}})
        stored (store/create! dir proposed)]
    (is (= observed-at (get-in stored [:effect/proposal :db/written-at])))
    (is (= stored (fx/read-record dir (:effect/id proposed))))))

(deftest ^{:stratum 2} caller-printer-bindings-do-not-change-the-written-record-test
  (let [dir (tmp-dir)
        proposed (record {:effect/proposal {:pr/repo "miniforge-ai/miniforge"
                                            :pr/labels ["a" "b" "c"]
                                            :pr/nested {:depth {:of {:three true}}}}})]
    (binding [*print-length* 1 *print-level* 1]
      (store/create! dir proposed))
    (is (= proposed (fx/read-record dir (:effect/id proposed))))))

(deftest ^{:stratum 2} sorted-collections-of-instants-read-back-as-written-test
  ;; EDN has no sorted form, so a sorted set or map reads back as a plain
  ;; one, equal to it. Its comparator must never see the `#inst` literals
  ;; the printer puts in, nor an Instant normalized from a Date.
  (let [dir (tmp-dir)
        proposed (store/create! dir (record {}))
        by-millis (fn [^Date a ^Date b] (compare (.getTime a) (.getTime b)))
        second-1 (Instant/ofEpochSecond 1)
        failed (failed-with dir proposed
                            {:observed/times (sorted-set (Date. 0) (Date. 1000))
                             :observed/by-time (sorted-map Instant/EPOCH :a second-1 :b)
                             :observed/by-millis (sorted-set-by by-millis (Date. 0) (Date. 1000))})
        read-back (fx/read-record dir (:effect/id proposed))]
    (is (not (anomaly/anomaly? failed)))
    (is (= failed read-back))
    (is (= {:observed/times #{Instant/EPOCH second-1}
            :observed/by-time {Instant/EPOCH :a second-1 :b}
            :observed/by-millis #{Instant/EPOCH second-1}}
           (:effect/observed read-back)))))

(deftest ^{:stratum 2} a-date-and-an-instant-of-one-moment-as-two-keys-are-refused-test
  ;; Written, the two keys would read back as one, so the store refuses the
  ;; record rather than publish it short an entry.
  (let [dir (tmp-dir)
        proposed (store/create! dir (record {}))]
    (testing "two map keys, on a lifecycle write"
      (let [result (failed-with dir proposed
                                {:observed/by-time (array-map (Date. 0) :first Instant/EPOCH :second)})]
        (is (= :anomalies.effect-transaction/write-failed (anomaly/subtype result)))
        (is (= proposed (fx/read-record dir (:effect/id proposed))) "the durable record is unchanged")))
    (testing "two set elements, on a create"
      (let [proposal (record {:effect/proposal {:pr/times (hash-set (Date. 0) Instant/EPOCH)}})
            result (store/create! dir proposal)]
        (is (= :anomalies.effect-transaction/write-failed (anomaly/subtype result)))
        (is (nil? (fx/read-record dir (:effect/id proposal))) "nothing was published")))))
