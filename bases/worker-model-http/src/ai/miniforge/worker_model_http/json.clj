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
(ns ai.miniforge.worker-model-http.json
  "Bounded UTF-8 JSON with unambiguous object keys."
  {:miniforge/runtime :jvm-only}
  (:require
   [cheshire.core :as json]
   [cheshire.parse :as parse]
   [clojure.walk :as walk]
   [slingshot.slingshot :refer [try+]])
  (:import
   [com.fasterxml.jackson.core JsonFactory JsonParser$Feature JsonProcessingException StreamReadConstraints]
   [java.io IOException InputStream]
   [java.nio ByteBuffer]
   [java.nio.charset CharacterCodingException StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private max-json-depth 64)

(defn ^{:stratum 0} encode [value]
  (json/generate-string (walk/postwalk #(if (map? %) (into (sorted-map) %) %) value)))

(defn ^{:stratum 0} read-utf8 [^InputStream body limit]
  (try+
    (let [bytes (.readNBytes body (inc (int limit)))]
      (if (> (alength bytes) limit)
        ::too-large
        (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap bytes)))))
    (catch CharacterCodingException _ nil)
    (catch IOException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private factory
  (doto (JsonFactory.)
    (.enable JsonParser$Feature/STRICT_DUPLICATE_DETECTION)
    (.setStreamReadConstraints (-> (StreamReadConstraints/builder) (.maxNestingDepth max-json-depth) .build))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decode [^String text]
  (when (and text (.canEncode (.newEncoder StandardCharsets/UTF_8) text))
    (try+
      (with-open [parser (.createParser ^JsonFactory factory text)]
        (let [value (parse/parse-strict parser identity nil nil)]
          (when (and (nil? (.nextToken parser))
                     ;; Escaped surrogates can also produce malformed Unicode.
                     (.canEncode (.newEncoder StandardCharsets/UTF_8) ^String (encode value)))
            value)))
      (catch JsonProcessingException _ nil))))

(comment (decode "{\"fixture\":true}"))
