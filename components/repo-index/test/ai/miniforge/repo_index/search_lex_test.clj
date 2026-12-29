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
(ns ai.miniforge.repo-index.search-lex-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.repo-index.interface :as repo-index]
            [ai.miniforge.repo-index.schema :as schema]
            [ai.miniforge.repo-index.search-lex-config :as lex-config]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} corpus
  "A search index over FILES, {path text}, written to a temporary
   directory that is deleted once the index holds their text."
  [files]
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory
                      "search-lex-test" (make-array java.nio.file.attribute.FileAttribute 0)))]
    (try
      (doseq [[path text] files] (spit (io/file dir path) text))
      (repo-index/build-search-index {:repo-root (str dir) :files (mapv #(hash-map :path %) (keys files))})
      (finally (run! io/delete-file (reverse (file-seq dir)))))))

(deftest ^{:stratum 0} test-the-search-config-comes-from-search-edn
  (testing "given the search.edn resource → the config holds its five keys"
    (is (= #{:bm25-k1 :bm25-b :default-max-results :default-context-lines :default-max-hits}
           (set (keys @lex-config/search-config))))))

(deftest ^{:stratum 0} build-search-index-test
  (testing "builds a search index from a repo index"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)]
      (is (some? si))
      (is (pos? (:doc-count si)))
      (is (pos? (:avg-doc-length si)))
      (is (map? (:docs si)))
      (is (map? (:term->doc-ids si)))
      (is (map? (:doc-freq si))))))

(deftest ^{:stratum 0} search-basic-test
  (testing "search returns ranked results"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "scanner language detection")]
      (is (vector? results))
      (is (pos? (count results)))
      (is (every? #(contains? % :path) results))
      (is (every? #(contains? % :score) results))
      (is (every? #(contains? % :snippets) results)))))

(deftest ^{:stratum 0} search-schema-test
  (testing "search results conform to SearchHit schema"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "implement phase")]
      (doseq [hit results]
        (is (m/validate schema/SearchHit hit)
            (str "SearchHit schema mismatch for " (:path hit)))))))

(deftest ^{:stratum 0} search-relevance-test
  (testing "search ranks relevant files in top results"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "repo-index scanner")
          top-paths (set (map :path (take 5 results)))]
      (is (pos? (count results)))
      (is (some #(re-find #"scanner" %) top-paths)
          (str "Expected scanner file in top 5, got: " top-paths)))))

(deftest ^{:stratum 0} search-max-results-test
  (testing "search respects :max-results"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "defn" {:max-results 3})]
      (is (<= (count results) 3)))))

(deftest ^{:stratum 0} search-snippets-test
  (testing "snippets contain context around matches"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "build-search-index")]
      (is (pos? (count results)))
      (let [first-hit (first results)
            snippets (:snippets first-hit)]
        (is (pos? (count snippets)))
        (doseq [s snippets]
          (is (pos? (:start-line s)))
          (is (>= (:end-line s) (:start-line s)))
          (is (string? (:text s))))))))

(deftest ^{:stratum 0} search-no-results-test
  (testing "search returns empty vector when no terms match"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          ;; Generate a query dynamically so it doesn't appear as a literal in any file
          nonsense (str (random-uuid) (random-uuid))
          results (repo-index/search-lex si nonsense)]
      (is (vector? results))
      (is (zero? (count results))))))

(deftest ^{:stratum 0} search-scores-descending-test
  (testing "results are sorted by score descending"
    (let [idx (repo-index/build-index ".")
          si (repo-index/build-search-index idx)
          results (repo-index/search-lex si "interface namespace")]
      (when (> (count results) 1)
        (is (apply >= (map :score results)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-term-in-every-file-ranks-the-file-with-more-of-it-first
  (testing "given x in both files, twice in one → that file first, with the higher score"
    (let [hits (repo-index/search-lex (corpus {"one.txt" "x y" "two.txt" "x x"}) "x")]
      (is (= ["two.txt" "one.txt"] (mapv :path hits)))
      (is (apply > (map :score hits))))))

(deftest ^{:stratum 1} test-a-shorter-file-scores-higher-by-its-length-against-the-average
  (testing "given a query term once in a 2-token and a 6-token file, average length 3 → scores in the ratio 3.1 / 1.9"
    ;; BM25 with search.edn's k1 1.2 and b 0.75 scores each file idf × 2.2 / (1 + 1.2 × (0.25 + 0.75 × length / 3)).
    ;; The ratio cancels idf: (1 + 1.2 × 1.75) / (1 + 1.2 × 0.75) = 3.1 / 1.9.
    (let [hits  (repo-index/search-lex (corpus {"a.txt" "apple banana"
                                                "b.txt" "apple banana cherry date egg fig"
                                                "c.txt" "banana"})
                                       "apple")
          score (into {} (map (juxt :path :score)) hits)]
      (is (= ["a.txt" "b.txt"] (mapv :path hits)))
      (is (< (abs (- (/ 3.1 1.9) (/ (score "a.txt") (score "b.txt")))) 1e-9)))))

(deftest ^{:stratum 1} test-the-config-s-max-results-limits-a-search
  (let [index (corpus {"a.txt" "apple" "b.txt" "apple apple" "c.txt" "apple pear" "d.txt" "pear"})]
    (testing "given a config whose :default-max-results is 2 and three matching files → two hits"
      (with-redefs [lex-config/search-config (delay {:default-max-results 2})]
        (is (= 2 (count (repo-index/search-lex index "apple"))))))
    (testing "given the same files with search.edn's config → all three"
      (is (= 3 (count (repo-index/search-lex index "apple")))))))
