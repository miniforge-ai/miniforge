;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-codec-test
  (:require [ai.miniforge.execution-grant.opsv-scope-fixtures :as scope]
            [ai.miniforge.execution-grant.store-codec :as codec]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.charset CharacterCodingException StandardCharsets]
           [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} reason
  "A retained operator reason must survive quoting and multiline serialization."
  "operator requested \"full stop\"\nretain evidence")

(def ^{:stratum 0 :private true} unicode-text
  "Non-ASCII and a supplementary character must survive the exact UTF-8 boundary."
  "policy λ 🚀")

(def ^{:stratum 0 :private true} unpaired-surrogates
  "The first high and low UTF-16 code units, each without its matching partner."
  [(str (char 0xD800)) (str (char 0xDC00))])

(defn- ^{:stratum 0} record-base [state]
  {:workflow-run/id (random-uuid)
   :authority/state state})

(defn- ^{:stratum 0} issued-record []
  (scope/issued :effect/deploy (scope/scope :trial-apply)))

(defn- ^{:stratum 0} hostile-print [wire]
  (binding [*print-length* 0 *print-level* 0 *print-dup* true
            *print-readably* false *print-meta* true *print-namespace-maps* true]
    (codec/wire-text wire)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} active-record [timestamp]
  (assoc (record-base :active) :authority/created-at timestamp))

;; Match run-authority/register-at! and stop-at! record producers in #2530.
(defn- ^{:stratum 1} stopped-record [timestamp]
  (assoc (record-base :full-stop) :intervention/id (random-uuid)
         :authority/stopped-at timestamp :authority/reason reason))

(deftest ^{:stratum 1} test-printer-bindings-cannot-alter-authority-payloads
  (let [wire (codec/->wire (issued-record))
        canonical (codec/wire-text wire)
        encoded (hostile-print wire)]
    (is (= canonical encoded))
    (is (= wire (edn/read-string encoded)))))

(deftest ^{:stratum 1} test-namespace-map-printing-cannot-change-wire-keys
  (let [wire (codec/->wire (issued-record))
        canonical (binding [*print-namespace-maps* false] (codec/wire-text wire))]
    (binding [*print-namespace-maps* true]
      (is (not= canonical (pr-str wire)))
      (is (= canonical (codec/wire-text wire))))
    (is (.contains ^String canonical ":grant/id"))))

(deftest ^{:stratum 1} test-utf8-preserves-unicode-and-refuses-malformed-surrogates
  (is (= unicode-text (String. (codec/strict-utf8 unicode-text) StandardCharsets/UTF_8)))
  (is (empty? (codec/strict-utf8 "")))
  (doseq [text unpaired-surrogates]
    (is (thrown? CharacterCodingException (codec/strict-utf8 text)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-authority-records-replay-with-absent-and-nil-fields-intact
  (let [issued (issued-record)]
    (doseq [record [issued (active-record scope/now) (stopped-record scope/now)]]
      (is (= record (-> record codec/->wire codec/wire-text edn/read-string codec/<-wire))))))

(deftest ^{:stratum 2} test-authority-date-inputs-normalize-to-instants
  (doseq [[factory key] [[active-record :authority/created-at]
                          [stopped-record :authority/stopped-at]]]
    (let [record (factory (Date/from scope/now))]
      (is (= scope/now (get (codec/normalize record) key)))
      (is (= (str scope/now) (get (codec/->wire record) key))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.store-codec-test))
