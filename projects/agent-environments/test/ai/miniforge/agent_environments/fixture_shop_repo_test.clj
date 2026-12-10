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
(ns ai.miniforge.agent-environments.fixture-shop-repo-test
  "Integration test, real files and git: fixture-shop written as a git
   repository gives the same files, tree hash and commit SHA from every
   write, digests that match the bytes on disk and in the commit, and no
   write into a directory that holds files."
  (:require
   [ai.miniforge.agent-environments.fixture-shop :as fixture]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base-tree-hash
  "Tree hash of the base. Changing a base file changes it and the commit."
  "sha256:a11059e1aa0ca8103b89a83bb96ff0b1ad655b29d82d8e057142f7896229a245")

(def ^{:stratum 0} base-commit
  "Commit SHA of the base under the fixture's identity and date."
  "39d4e61013c84e44c504f39c19c02c3054e145df")

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "fixture-shop" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [dir]
  (run! io/delete-file (reverse (file-seq (io/file dir)))))

(defn- ^{:stratum 0} file-digest
  "`sha256:<hex>` of the bytes on disk, computed apart from the helper."
  [^File file]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (Files/readAllBytes (.toPath file)))]
    (str fixture/digest-prefix (.formatHex (HexFormat/of) digest))))

(defn- ^{:stratum 0} on-disk-paths
  "Paths of the regular files under `repo`, outside .git."
  [repo]
  (let [root (.toPath (io/file repo))]
    (into (sorted-set)
          (comp (filter #(.isFile ^File %))
                (map #(str/join "/" (.relativize root (.toPath ^File %))))
                (remove #(str/starts-with? % ".git/")))
          (file-seq (io/file repo)))))

(defn- ^{:stratum 0} committed-paths
  "Paths in `repo`'s HEAD commit. git gets only PATH, so a GIT_DIR or
   GIT_INDEX_FILE set by a surrounding hook cannot point it elsewhere."
  [repo]
  (let [argv ["env" "-i" (str "PATH=" (System/getenv "PATH")) "git" "ls-tree" "-r" "--name-only" "HEAD"]
        run (subprocess/run-bounded argv {:dir repo :timeout-ms fixture/git-timeout-ms})]
    (into (sorted-set) (str/split-lines (:out run)))))

(deftest ^{:stratum 0} test-the-tree-hash-does-not-depend-on-map-order
  (let [sorted (fixture/digests (fixture/files))
        unordered (into {} (shuffle (seq sorted)))]
    (is (= (fixture/tree-hash sorted) (fixture/tree-hash unordered)))
    (is (= (fixture/tree-hash sorted) (fixture/tree-hash (into {} (reverse (seq sorted))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} written
  "Write `variant` (nil: the base) into a fresh directory, then delete it:
   `[result on-disk-paths committed-paths on-disk-digests]`."
  [variant]
  (let [dir (temp-dir)
        result (fixture/write-repo! dir variant)
        paths (on-disk-paths dir)]
    (try
      [result paths (committed-paths dir) (into (sorted-map) (map (juxt identity #(file-digest (io/file dir %)))) paths)]
      (finally (delete-tree! dir)))))

(deftest ^{:stratum 1} test-a-directory-that-holds-files-is-refused
  (let [dir (temp-dir)]
    (spit (io/file dir "notes.txt") "kept")
    (is (= :conflict (:anomaly/type (fixture/write-repo! dir))))
    (is (= ["notes.txt"] (vec (.list (io/file dir)))))
    (delete-tree! dir)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-write-gives-the-same-tree-and-commit
  (let [[result] (written nil)
        [again] (written nil)]
    (testing "given two writes of the base → the same digests, tree hash and SHAs"
      (is (= result again)))
    (testing "given the base → the pinned tree hash and commit"
      (is (= base-tree-hash (:fixture/tree-hash result)))
      (is (= base-commit (:fixture/commit result))))
    (testing "given each variant written twice → one commit, distinct from the base and the other variants"
      (let [commits (mapv (fn [variant]
                            (let [[one] (written variant) [two] (written variant)]
                              (is (= (:fixture/commit one) (:fixture/commit two)) (name variant))
                              (:fixture/commit one)))
                          (keys (:fixture/variants (fixture/descriptor))))]
        (is (apply distinct? base-commit commits))))))

(deftest ^{:stratum 2} test-digests-match-the-files-on-disk-and-in-the-commit
  (doseq [variant (cons nil (keys (:fixture/variants (fixture/descriptor))))
          :let [[result paths committed on-disk] (written variant)]]
    (testing (str "given " (if variant (name variant) "the base") " → every file listed with its sha256")
      (is (= (set (keys (:fixture/files result))) paths committed))
      (is (= (:fixture/files result) on-disk))
      (is (= (:fixture/tree-hash result) (fixture/tree-hash on-disk))))))
