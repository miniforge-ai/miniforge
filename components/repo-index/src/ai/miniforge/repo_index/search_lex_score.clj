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
(ns ai.miniforge.repo-index.search-lex-score
  "BM25 scoring for `repo-index.search-lex`."
  (:require [ai.miniforge.repo-index.search-lex-config :as lex-config]))

;------------------------------------------------------------------------------ Layer 0

;; BM25 scoring
(defn- ^{:stratum 0} idf
  "The inverse document frequency of a term found in DOC-FREQ-FOR-TERM (df)
   of DOC-COUNT (N) documents: BM25's ln(1 + (N - df + 0.5) / (df + 0.5)),
   above 0 for every df up to N, a term in every document included."
  [doc-count doc-freq-for-term]
  (Math/log (+ 1.0 (/ (+ (- doc-count doc-freq-for-term) 0.5)
                      (+ doc-freq-for-term 0.5)))))

(defn- ^{:stratum 0} bm25-k1 [] (get @lex-config/search-config :bm25-k1 1.2))

(defn- ^{:stratum 0} bm25-b  [] (get @lex-config/search-config :bm25-b 0.75))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bm25-term-score
  "Compute BM25 score for a single term in a single document."
  [tf-in-doc doc-length avg-doc-length idf-value]
  (let [k1 (bm25-k1)
        b (bm25-b)
        numerator (* tf-in-doc (+ k1 1.0))
        denominator (+ tf-in-doc
                       (* k1 (+ (- 1.0 b) (* b (/ doc-length avg-doc-length)))))]
    (* idf-value (/ numerator denominator))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} score-document
  "Score a document against query terms."
  [doc query-terms search-index]
  (let [{:keys [avg-doc-length doc-count doc-freq]} search-index
        {:keys [term-freqs token-count]} doc]
    (reduce
     (fn [score term]
       (let [tf (get term-freqs term 0)]
         (if (zero? tf)
           score
           (let [df (get doc-freq term 1)
                 idf-val (idf doc-count df)]
             (+ score (bm25-term-score tf token-count avg-doc-length idf-val))))))
     0.0
     query-terms)))
