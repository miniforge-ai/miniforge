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
(ns ai.miniforge.sandbox-lifecycle.document
  "One bounded UTF-8 JSON object. Preserve numeric tokens and reject duplicate keys."
  (:require
   [cheshire.core :as json]
   [cheshire.factory :as factory]
   [clojure.data.json :as exact])
  (:import
   (java.io StringReader)
   (java.nio ByteBuffer)
   (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} strict
  (factory/make-json-factory {:strict-duplicate-detection true :allow-unquoted-control-chars false}))

(defn- ^{:stratum 0} shallow? [^String text limit]
  ;; Count all containers before parsing, including sibling arrays.
  (loop [pos 0 quoted false openings 0]
    (cond
      (> openings limit) false
      (>= pos (.length text)) true
      :else (let [c (.charAt text pos)]
              (cond
                (and quoted (= c \\)) (recur (+ 2 pos) true openings)
                (= c \") (recur (inc pos) (not quoted) openings)
                (and (not quoted) (#{\{ \[} c)) (recur (inc pos) false (inc openings))
                :else (recur (inc pos) quoted openings))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-object
  ([data] (read-object data 3))
  ([data limit]
    (binding [factory/*json-factory* strict]
      (let [text (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap data)))]
        (when (shallow? text limit)
          (with-open [input (StringReader. text)]
            (when (= 1 (count (take 2 (json/parsed-seq input false))))
              (let [value (exact/read-str text :bigdec true)]
                (when (map? value) value)))))))))
