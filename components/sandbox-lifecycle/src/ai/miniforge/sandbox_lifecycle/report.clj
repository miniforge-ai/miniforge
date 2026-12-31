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
(ns ai.miniforge.sandbox-lifecycle.report
  "Read or write one bounded redacted N6 report using the digest of the original bytes."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io PushbackReader StringReader)
   (java.nio ByteBuffer)
   (java.nio.charset CharacterCodingException StandardCharsets)
   (java.security MessageDigest)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Label
  [:and :string [:fn #(and (not (str/blank? %)) (.canEncode (.newEncoder StandardCharsets/UTF_8) ^String %))]])

(defn- ^{:stratum 0} evidence? [{:keys [status evidence-ref missing-reason]}]
  (if evidence-ref (nil? missing-reason) (and (not= status :pass) (some? missing-reason))))

(defn- ^{:stratum 0} ordered? [{:keys [started-at ended-at]}]
  (let [start (Instant/parse started-at) end (Instant/parse ended-at)]
    (and (= (str start) started-at) (= (str end) ended-at) (not (.isAfter start end)))))

(defn- ^{:stratum 0} shallow? [text]
  ;; The deepest v1 collection is a check map. Exclude reader macros before parsing.
  (let [scanner (re-matcher #"\G(?:[\p{javaWhitespace},]++|;[^\r\n]*+|\"(?:[^\"\\]++|\\[\s\S])*+\"|[\[\]{}]|:[a-z][a-z0-9/-]*+)" text)]
    (loop [index 0 depth 0]
      (cond
        (not (<= 0 depth 3)) false
        (= index (count text)) (zero? depth)
        (.find scanner) (recur (.end scanner)
                               (case (.group scanner)
                                 ("[" "{") (inc depth)
                                 ("]" "}") (dec depth)
                                 depth))
        :else false))))

(defn- ^{:stratum 0} one-form [text]
  (with-open [in (PushbackReader. (StringReader. text))]
    (let [end (Object.) opts {:eof end} doc (edn/read opts in)]
      (when (and (map? doc) (identical? end (edn/read opts in))) doc))))

(defn ^{:stratum 0} digest [data]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") data))))

(defn- ^{:stratum 0} report-bytes [doc]
  (binding [*print-length* nil *print-level* nil *print-meta* false
            *print-readably* true *print-dup* false *print-namespace-maps* false]
    (.getBytes (pr-str doc) StandardCharsets/UTF_8)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [row [:and
             [:map {:closed true}
              [:scope Label] [:check Label] [:source Label] [:expected Label] [:status [:enum :pass :fail :unrun]]
              [:evidence-ref {:optional true} Label] [:missing-reason {:optional true} [:and Label [:string {:max 256}]]]]
             [:fn evidence?]]]
    (m/validator
     [:and
      [:map {:closed true}
       [:report/version [:= "sandbox/v1.0"]] [:target [:enum :synthetic :real-local :hosted]]
       [:revision Label] [:inventory-revision Label] [:observer Label] [:adapters [:map-of {:min 1} Label Label]]
       [:configuration-digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]] [:started-at Label] [:ended-at Label]
       [:checks [:vector {:min 1} row]] [:metadata {:optional true} [:map-of Label Label]]]
      [:fn ordered?]])))

(defn- ^{:stratum 1} read-data [data]
  (let [text (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap data)))]
    (when (shallow? text) (one-form text))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decode [limit data expected]
  (when (and (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit) (string? expected))
    (try+
      ;; The caller still owns the input array. Parse only the bytes that were hashed.
      (let [copy (aclone ^bytes data)]
        (when (= (digest copy) expected)
          (let [doc (read-data copy)]
            (when (valid? doc) doc))))
      (catch CharacterCodingException _ nil)
      (catch RuntimeException _ nil))))

(defn ^{:stratum 2} encode [limit doc]
  (try+
    (let [data (and (pos-int? limit) (valid? doc) (report-bytes doc))]
      (when (and data (<= (alength ^bytes data) limit))
        {:data data :sha256 (digest data)}))
    (catch RuntimeException _ nil)))

(comment (encode 1 {}))
