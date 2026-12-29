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
(ns ai.miniforge.repo-index.commit-source-test
  "The commit source's parts that run no git: blob reads give what the
   disk reads give for the same bytes, and the batch header, the scan's
   skips and the search index from stubbed blobs. The integration test in
   projects/miniforge runs git."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.repo-index.blob-content :as blob-content]
            [ai.miniforge.repo-index.factory :as factory]
            [ai.miniforge.repo-index.interface :as repo-index]
            [ai.miniforge.repo-index.scanner :as scanner]
            [ai.miniforge.repo-index.scanner-git :as scanner-git]
            [ai.miniforge.repo-index.search-lex-index :as lex-index]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]])
  (:import (java.io ByteArrayInputStream)
           (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private texts
  "Texts whose line breaks the reads must treat alike: line feeds, carriage
   returns alone and before a line feed, empty lines inside and at the
   end, a multi-byte character, and none at all."
  ["" "a" "a\n" "a\r\n" "\r" "\r\r" "a\rb" "\n\n" "\na" "a\n\n\nb" "a\n\n" "é\r\nx\n" "a\r" "x\n\r"
   "a\nb\nc\nd\n\n\ne"])

(defn- ^{:stratum 0} feed
  "Reduce the bytes of TEXT with RF, CHUNK bytes at a time, as
   `scanner-git/read-blobs!` does, dropping the rest once RF is reduced."
  [rf text chunk]
  (let [bs (.getBytes ^String text "UTF-8")]
    (loop [acc (rf) off 0]
      (if (or (>= off (alength bs)) (reduced? acc))
        (rf (unreduced acc))
        (let [n (min chunk (- (alength bs) off))]
          (recur (rf acc (java.util.Arrays/copyOfRange bs (int off) (int (+ off n))) n) (+ off n)))))))

(defn- ^{:stratum 0} with-file
  "Call F with the directory and name of a file holding TEXT, deleted after."
  [text f]
  (let [dir (Files/createTempDirectory "commit-source" (make-array FileAttribute 0))
        file (.toFile (.resolve dir "f.txt"))]
    (try
      (spit file text)
      (f (str dir) "f.txt")
      (finally
        (io/delete-file file true)
        (io/delete-file (.toFile dir) true)))))

(deftest ^{:stratum 0} test-the-capped-read-stops-at-the-first-line-past-the-cap
  (testing "given two lines and a cap of one → the step past the second line's first byte is reduced"
    (let [rf (blob-content/first-lines 1)
          bs (.getBytes "a\nb\nc")]
      (is (reduced? (rf (rf) bs (alength bs)))))))

(deftest ^{:stratum 0} test-the-batch-header-names-the-asked-blob-and-its-size
  (let [id (apply str (repeat 40 "a"))]
    (testing "given a header for the blob asked for → its size"
      (is (= 12 (#'scanner-git/blob-size id (str id " blob 12")))))
    (testing "given `missing`, another id, another kind or no header → nil"
      (doseq [header [(str id " missing") (str (apply str (repeat 40 "b")) " blob 12") (str id " tree 12") nil]]
        (is (nil? (#'scanner-git/blob-size id header)) (pr-str header))))
    (testing "given a line → it without its line feed; given no line feed or a line past the cap → nil"
      (let [read #(#'scanner-git/read-header (ByteArrayInputStream. (.getBytes ^String %)) 8)]
        (is (= "abc" (read "abc\nrest")))
        (is (nil? (read "abc")))
        (is (nil? (read "abcdefghijk\n")))))))

(deftest ^{:stratum 0} test-a-tree-record-is-read-only-with-its-type-s-size
  (let [sha    (apply str (repeat 40 "a"))
        record #(#'scanner-git/parse-ls-tree-line (str % "\tp"))]
    (testing "given a blob with a size in digits and a submodule with `-` → both records"
      (is (= ["blob" "commit"] (map (comp :type record) [(str "100644 blob " sha " 2") (str "160000 commit " sha " -")]))))
    (testing "given a blob with `-` or `BAD`, or a submodule with digits → nil, as main's parser gave"
      (is (every? nil? (map record [(str "100644 blob " sha " -") (str "100644 blob " sha " BAD") (str "160000 commit " sha " 2")]))))))

(deftest ^{:stratum 0} test-the-commit-scan-skips-by-the-tree-s-own-data
  (testing "given a link, a submodule, a path outside the tree and a file → their reasons, and none for the file"
    (is (= [:symlink :submodule :outside-tree nil]
           (map #'scanner/commit-skip-reason
                [{:path "l" :type "blob" :mode "120000"}
                 {:path "sub" :type "commit" :mode "160000"}
                 {:path "a/../b" :type "blob" :mode "100644"}
                 {:path "src/a.clj" :type "blob" :mode "100644"}])))))

(deftest ^{:stratum 0} test-a-commit-index-searches-its-blobs
  (let [files [(factory/->file-record "src/a.clj" "a1" 12 1 "clojure" false)
               (factory/->file-record "out/x.min.js" "g1" 9 1 "javascript" true)
               (factory/->file-record "README.md" "r1" 10 1 "markdown" false)]
        index (assoc (factory/->repo-index "abc1234" "/no/such/repo" files {}) :source :commit)]
    (testing "given the blobs' texts → their documents, and no blob asked for the generated file"
      (let [asked  (atom nil)
            search (with-redefs [scanner-git/read-blobs! (fn [_ ids rf] (reset! asked [ids rf]) ["(ns a) alpha" "alpha beta"])]
                     (repo-index/build-search-index index))]
        (is (= [["a1" "r1"] blob-content/text] @asked))
        (is (= {"src/a.clj" (#'lex-index/doc-entry "src/a.clj" "(ns a) alpha")
                "README.md" (#'lex-index/doc-entry "README.md" "alpha beta")}
               (:docs search)))
        (is (= ["README.md"] (map :path (repo-index/search-lex search "beta"))))))
    (testing "given an index whose only file is generated → a search index with no documents, and no blob asked for"
      (let [asked  (atom nil)
            search (with-redefs [scanner-git/read-blobs! (fn [_ ids _] (reset! asked (vec ids)) (mapv (constantly "x") ids))]
                     (repo-index/build-search-index (assoc index :files [(second files)])))]
        (is (= [] @asked))
        (is (not (anomaly/anomaly? search)))
        (is (zero? (:doc-count search)))))
    (testing "given git that does not give every blob → the unavailable anomaly, with catalog text"
      (let [search (with-redefs [scanner-git/read-blobs! (constantly nil)] (repo-index/build-search-index index))]
        (is (anomaly/anomaly? search))
        (is (= :unavailable (:anomaly/type search)))
        (is (= :anomalies.repo-index/search-commit-unreadable (anomaly/subtype search)))
        (is (= (repo-index/t :anomalies.repo-index/search-commit-unreadable) (:anomaly/message search)))))
    (testing "given an index read from disk with no files → a search index with no documents"
      (let [search (repo-index/build-search-index (factory/->repo-index "abc1234" "/no/such/repo" [] {}))]
        (is (not (anomaly/anomaly? search)))
        (is (zero? (:doc-count search)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-blob-reads-as-the-disk-reads-the-same-bytes
  (doseq [text texts]
    (with-file text
      (fn [dir file]
        (doseq [chunk [1 3 8192]]
          (testing (str "given " (pr-str text) " in chunks of " chunk " → the scanner's line count on disk")
            (is (= (#'scanner/count-lines dir file) (feed blob-content/line-count text chunk))))
          (testing (str "given " (pr-str text) " in chunks of " chunk " → the search index's disk read")
            (is (= (#'lex-index/read-file-content dir file) (feed blob-content/text text chunk))))
          (doseq [max-lines [0 1 2 3 500]]
            (testing (str "given " (pr-str text) ", " max-lines " lines, chunks of " chunk " → get-file's disk read")
              (is (= (dissoc (#'repo-index/read-file-limited dir file max-lines) :path)
                     (feed (blob-content/first-lines max-lines) text chunk))))))))))

(deftest ^{:stratum 1} test-a-blob-s-malformed-utf-8-reads-as-the-disk-reads-it
  (doseq [bytes [[0xC3] [0xFF 0x61] [0x61 0xF0 0x9F 0x98] [0xED 0xA0 0x80] [0xC0 0xAF]]]
    (with-file ""
      (fn [dir file]
        (let [bs (byte-array (map unchecked-byte bytes))]
          (io/copy bs (io/file dir file))
          (testing (str "given the bytes " bytes ", one at a time → the search index's disk read, U+FFFD for each bad byte")
            (is (= (#'lex-index/read-file-content dir file)
                   (blob-content/text (reduce (fn [acc b] (blob-content/text acc (byte-array [b]) 1))
                                              (blob-content/text) bs))))))))))
