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
(ns ai.miniforge.repo-index.search-lex
  "BM25 lexical search over repo file contents.

   Pure Clojure implementation — no JNI dependencies. Suitable for
   single-repo indexing (thousands of files, not millions).

   Index construction, configuration and scoring live in
   `search-lex-index`, `search-lex-config` and `search-lex-score`.

   Depends on factory."
  (:require [clojure.string :as str]
            [ai.miniforge.repo-index.factory :as factory]
            [ai.miniforge.repo-index.search-lex-config :as lex-config]
            [ai.miniforge.repo-index.search-lex-index :as lex-index]
            [ai.miniforge.repo-index.search-lex-score :as lex-score]))

;------------------------------------------------------------------------------ Layer 0

;; Context extraction
(defn- ^{:stratum 0} extract-snippet
  "Extract a snippet around a matching line with context."
  [lines line-idx context-lines]
  (let [start (max 0 (- line-idx context-lines))
        end (min (count lines) (+ line-idx context-lines 1))]
    (factory/->snippet (inc start) (inc (dec end))
                       (str/join "\n" (subvec lines start end)))))

(defn- ^{:stratum 0} find-matching-lines
  "Find line indices containing any query term."
  [content query-terms]
  (let [lines (str/split-lines content)
        lower-lines (mapv str/lower-case lines)]
    (->> (range (count lower-lines))
         (filter (fn [i]
                   (let [line (nth lower-lines i)]
                     (some #(str/includes? line %) query-terms))))
         vec)))

;; Candidate collection
(defn- ^{:stratum 0} collect-candidates
  "Collect all document paths matching any query term."
  [search-index query-terms]
  (reduce
   (fn [paths term]
     (into paths (get (:term->doc-ids search-index) term #{})))
   #{}
   query-terms))

(defn ^{:stratum 0} build-search-index
  "Build a BM25 search index from a repo index.

   Arguments:
   - repo-index - RepoIndex map from scanner/scan or build-index

   Returns:
   - SearchIndex map with inverted index, doc entries, and corpus stats.
     An index with `:source :commit` reads its files' blobs
     (`search-lex-index/blob-doc-entries`), not the disk: nil when git does
     not give every blob."
  [repo-index]
  (let [repo-root (:repo-root repo-index)
        files (->> (:files repo-index) (remove :generated?))]
    (when-let [docs (if (= :commit (:source repo-index))
                      (lex-index/blob-doc-entries repo-root files)
                      (->> files (keep (partial lex-index/build-doc-entry repo-root)) vec))]
      (let [doc-map (into {} (map (fn [d] [(:path d) d]) docs))
            inv-idx (lex-index/build-inverted-index docs)]
        (factory/->search-index doc-map (count docs)
                                (lex-index/compute-avg-doc-length docs)
                                (:term->doc-ids inv-idx)
                                (:doc-freq inv-idx))))))

(defn- ^{:stratum 0} default-max-results [] (get @lex-config/search-config :default-max-results 10))

(defn- ^{:stratum 0} default-context-lines [] (get @lex-config/search-config :default-context-lines 3))

(defn- ^{:stratum 0} default-max-hits [] (get @lex-config/search-config :default-max-hits 5))

(defn- ^{:stratum 0} score-and-rank
  "Score candidate documents and return top results."
  [search-index candidate-paths query-terms max-results]
  (->> candidate-paths
       (map (fn [path]
              (let [doc (get (:docs search-index) path)]
                {:path path
                 :score (lex-score/score-document doc query-terms search-index)
                 :doc doc})))
       (sort-by :score >)
       (take max-results)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} build-snippets
  "Build preview snippets for matching lines in a document."
  [content query-terms context-lines max-hits]
  (let [lines (into [] (str/split-lines content))
        matching (find-matching-lines content query-terms)]
    (->> matching
         (take max-hits)
         (mapv #(extract-snippet lines % context-lines))
         (filterv #(not (str/blank? (:text %)))))))

;------------------------------------------------------------------------------ Layer 2

;; Public search API
(defn ^{:stratum 2} search
  "Search the index with a query string.

   Arguments:
   - search-index - SearchIndex from build-search-index
   - query        - Search query string
   - opts         - Optional map:
     - :max-results   - Maximum results to return (default from config)
     - :context-lines - Lines of context around hits (default from config)
     - :max-hits      - Max snippet hits per file (default from config)

   Returns:
   - Vector of SearchHit maps, sorted by BM25 score descending:
     [{:path :score :snippets [{:start-line :end-line :text}]}]"
  ([search-index query] (search search-index query {}))
  ([search-index query opts]
   (let [max-results (get opts :max-results (default-max-results))
         ctx-lines (get opts :context-lines (default-context-lines))
         max-hits (get opts :max-hits (default-max-hits))
         query-terms (lex-index/tokenize query)
         candidates (collect-candidates search-index query-terms)
         scored (score-and-rank search-index candidates query-terms max-results)]
     (->> scored
          (mapv (fn [{:keys [path score doc]}]
                  (factory/->search-hit
                   path score
                   (build-snippets (:content doc) query-terms ctx-lines max-hits))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[ai.miniforge.repo-index.scanner :as scanner])

  (def idx (scanner/scan "."))
  (def si (build-search-index idx))

  (:doc-count si)
  (:avg-doc-length si)

  (def results (search si "implement phase interceptor"))
  (count results)
  (map :path results)
  (first results)

  :leave-this-here)
