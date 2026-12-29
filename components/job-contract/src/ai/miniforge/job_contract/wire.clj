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
(ns ai.miniforge.job-contract.wire
  "JSON projection of /v1 values (API surface class 3). Keys and enum
   values are kebab-case keywords in EDN and snake_case strings on the
   wire; instants travel as ISO-8601 UTC strings and uuids as strings.
   Reading is strict: one JSON value per body, no key repeated in an
   object, no unpaired surrogate or noncharacter in any string, and the
   value must match its closed schema."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.messages :as msg]
   [ai.miniforge.job-contract.spelling :as spelling]
   [cheshire.core :as json]
   [cheshire.factory :as factory]
   [clojure.data.json :as exact-json]
   [malli.core :as m]
   [malli.error :as me]
   [malli.transform :as mt]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} version-field
  "The wire field a versioned body names its contract revision in."
  "api_version")

(def ^{:stratum 0} ^:private strict-factory
  "Refuses an object that repeats a key and a raw control character inside
   a string. Cheshire's defaults keep the last value and let the character
   through, though JSON requires it escaped."
  (factory/make-json-factory {:strict-duplicate-detection true
                              :allow-unquoted-control-chars false}))

(def ^{:stratum 0} ^:private transformer
  (mt/transformer
   (mt/key-transformer {:decode spelling/->kebab :encode spelling/->snake})
   (mt/json-transformer)))

(defn- ^{:stratum 0} failure
  "An anomaly of `type` and `subtype`, with the catalog message of `subtype`."
  [type subtype data]
  (anomaly/sub-anomaly type subtype (msg/t subtype) data))

(defn- ^{:stratum 0} explained
  [schema value]
  {:explain (me/humanize (m/explain schema value))})

(defn- ^{:stratum 0} holds-forbidden-code-point?
  "True when a string in `value`, an object key included, at any depth,
   holds a code point I-JSON (RFC 7493 §2.1) forbids: a UTF-16 surrogate
   that is not half of a pair, or a noncharacter (U+FDD0 to U+FDEF and
   the last two code points of every plane). A UTF-8 encoder turns an
   unpaired surrogate into `?`, so two values differing only there would
   hash alike. Java regex reads a pair as one code point, so `\\p{Cs}`
   matches only an unpaired surrogate."
  [value]
  (boolean (some (partial re-find #"[\p{Cs}\p{IsNoncharacter_Code_Point}]")
                 (filter string? (tree-seq coll? seq value)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} json-values
  "The first two JSON values `text` holds, keys as strings, or none when
   the text is malformed, holds a raw control character in a string, or
   repeats a key in an object. Nil reads as empty. Cheshire checks the
   text; a single value is then read with clojure.data.json, decimals as
   BigDecimal, so no digit is lost. Babashka does not expose Cheshire's
   decimal setting, so this works the same there."
  [text]
  (try+
    (binding [factory/*json-factory* strict-factory]
      (let [values (vec (take 2 (json/parsed-seq (StringReader. (str text)))))]
        (if (= 1 (count values))
          [(exact-json/read-str (str text) :bigdec true)]
          values)))
    (catch Exception _ [])))

(defn- ^{:stratum 1} only-value
  "The one value in `values`, or an :invalid-input anomaly when there is
   none or more than one, or when a string in it holds a code point
   I-JSON forbids."
  [values]
  (cond
    (not= 1 (count values)) (failure :invalid-input :anomalies.job-contract/not-json {})
    (holds-forbidden-code-point? (first values))
    (failure :invalid-input :anomalies.job-contract/forbidden-code-point {})
    :else (first values)))

(defn- ^{:stratum 1} decode
  "Wire `data` as a `schema` value, or an :invalid-input anomaly."
  [schema data]
  (let [value (m/decode schema data transformer)]
    (if (m/validate schema value)
      value
      (failure :invalid-input :anomalies.job-contract/invalid-body (explained schema value)))))

(defn ^{:stratum 1} write-value
  "`value` as JSON text, or a :fault anomaly when it is not a `schema`
   value or a string in it holds a code point I-JSON forbids: the service
   never sends a field or state the contract does not declare, nor text
   I-JSON forbids."
  [schema value]
  (cond
    (not (m/validate schema value))
    (failure :fault :anomalies.job-contract/invalid-record (explained schema value))
    (holds-forbidden-code-point? value)
    (failure :fault :anomalies.job-contract/forbidden-code-point {})
    :else (json/generate-string (m/encode schema value transformer))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-value
  "The `schema` value JSON `text` holds, or an :invalid-input anomaly."
  [schema text]
  (let [data (only-value (json-values text))]
    (if (anomaly/anomaly? data) data (decode schema data))))

(defn ^{:stratum 2} read-versioned
  "As `read-value`, for a body naming its revision in `api_version`. A
   revision outside `versions` is an :unsupported anomaly, decided before
   the shape, so a field a later revision added is not reported unknown."
  [schema versions text]
  (let [data    (only-value (json-values text))
        version (when (map? data) (get data version-field))]
    (cond
      (anomaly/anomaly? data) data
      (and (string? version) (not (contains? versions version)))
      (failure :unsupported :anomalies.job-contract/unsupported-version {:api-version version})
      :else (decode schema data))))
