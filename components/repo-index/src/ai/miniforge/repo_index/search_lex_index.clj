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
(ns ai.miniforge.repo-index.search-lex-index
  "Index construction for `repo-index.search-lex`: tokens, document
   entries read from disk, the inverted index and corpus stats."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [ai.miniforge.repo-index.factory :as factory]))

;------------------------------------------------------------------------------ Layer 0

;; Tokenization
(defn ^{:stratum 0} tokenize
  "Split text into lowercase word tokens."
  [text]
  (->> (str/split (str/lower-case text) #"[^a-z0-9_-]+")
       (remove str/blank?)))

;; Index construction
(defn- ^{:stratum 0} read-file-content
  "Read file content from disk. Returns nil for binary/unreadable files."
  [repo-root path]
  (try
    (let [f (io/file repo-root path)]
      (when (.isFile f)
        (slurp f)))
    (catch Exception _
      nil)))

(defn ^{:stratum 0} build-inverted-index
  "Build an inverted index from document entries.
   Returns {:term->doc-ids {term #{doc-id ...}} :doc-freq {term count}}."
  [docs]
  (reduce
   (fn [acc {:keys [path term-freqs]}]
     (reduce-kv
      (fn [acc2 term _freq]
        (-> acc2
            (update-in [:term->doc-ids term] (fnil conj #{}) path)
            (update-in [:doc-freq term] (fnil inc 0))))
      acc
      term-freqs))
   (factory/->inverted-index)
   docs))

(defn ^{:stratum 0} compute-avg-doc-length
  "Compute average document length from doc entries."
  [docs]
  (if (seq docs)
    (double (/ (reduce + 0 (map :token-count docs)) (count docs)))
    0.0))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} build-doc-entry
  "Build a document entry for the inverted index."
  [repo-root {:keys [path]}]
  (when-let [content (read-file-content repo-root path)]
    (let [tokens (tokenize content)]
      (factory/->doc-entry path (count tokens) (frequencies tokens) content))))
