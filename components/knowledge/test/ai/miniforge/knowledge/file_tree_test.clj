;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.knowledge.file-tree-test
  "A walk reads each real directory once, whatever its links do."
  (:require
   [ai.miniforge.knowledge.interface :as sut]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} links-in-chain
  "More links than a system follows in one path: Linux takes 40, macOS 32."
  45)

(def ^{:private true :stratum 0} deep-levels
  "Directories within each other: few enough to fit macOS's limit on a
   path, 1024 bytes, and to be read quickly."
  100)

(def ^{:private true :stratum 0} small-stack-bytes
  "A stack that a call for each of those levels would not fit in."
  (* 128 1024))

(def ^{:private true :stratum 0} walk-timeout-ms "How long a walk may take." 10000)

(defn- ^{:stratum 0} names-under
  "The files under `dir`, sorted, as paths relative to `root` with `/`
   between their names on every system."
  [root dir]
  (sort (map #(fs/unixify (fs/relativize root %)) (sut/files-under (fs/file dir)))))

(defn- ^{:stratum 0} write-files!
  "Write an empty file at each of `paths` under `root`."
  [root paths]
  (doseq [path paths :let [file (fs/path root path)]]
    (fs/create-dirs (fs/parent file))
    (spit (str file) "")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} files-are-listed-as-they-are-found-test
  (fs/with-temp-dir [root {}]
    (write-files! root ["b/two" "b/one" "c" "a/deep/er/three"])
    (testing "given a tree without links → its files in file-seq's order, as a pack's last rule of an id counts"
      (is (= (filter fs/regular-file? (file-seq (fs/file root))) (sut/files-under (fs/file root))))
      (is (= ["a/deep/er/three" "b/one" "b/two" "c"] (names-under root root))))
    (testing "given a path as text, a file, and nothing at all"
      (is (= ["b/one" "b/two"] (names-under root (str (fs/path root "b")))))
      (is (= [[] []] (map sut/files-under [(str (fs/path root "c")) (str (fs/path root "none"))]))))))

(deftest ^{:stratum 1} a-link-back-into-the-tree-ends-there-test
  (doseq [[link target] [["tree/to-itself" "."] ["tree/real/to-its-parent" ".."]]]
    (fs/with-temp-dir [root {}]
      (write-files! root ["tree/own" "tree/real/inner"])
      (fs/create-sym-link (fs/path root link) target)
      (testing (str link " → each file is listed once")
        (is (= ["tree/own" "tree/real/inner"] (names-under root (fs/path root "tree"))))))))

(deftest ^{:stratum 1} links-are-followed-once-test
  (fs/with-temp-dir [root {}]
    (write-files! root ["tree/own" "shared/kept"])
    (doseq [[link target] [["tree/shared" "../shared"] ["tree/shared-again" "../shared"]
                           ["tree/to-a-file" "own"] ["tree/to-nothing" "none"]]]
      (fs/create-sym-link (fs/path root link) target))
    (testing "given two links to one directory → its file is listed once, under whichever came first"
      (is (= ["kept" "own" "to-a-file"] (sort (map fs/file-name (names-under root (fs/path root "tree")))))))
    (testing "the directory itself can be a link"
      (fs/create-sym-link (fs/path root "entry") "shared")
      (is (= ["entry/kept"] (names-under root (fs/path root "entry")))))))

(deftest ^{:stratum 1} a-long-chain-of-links-hides-no-file-test
  (testing "given a directory behind as many links as a system follows → a link in it is still followed"
    (fs/with-temp-dir [root {}]
      (write-files! root ["kept"])
      (run! #(fs/create-dir (fs/path root (str %))) (range (inc links-in-chain)))
      (run! #(fs/create-sym-link (fs/path root (str %) "next") (str "../" (inc %))) (range links-in-chain))
      (run! #(fs/create-sym-link (fs/path root (str %) (str "rule-" %)) "../kept") (range (inc links-in-chain)))
      (let [files (sut/files-under (fs/file root "0"))]
        (is (= (set (map #(str "rule-" %) (range (inc links-in-chain)))) (set (map fs/file-name files))))
        (is (every? fs/regular-file? files) "each can be read by the path given")))))

(deftest ^{:stratum 1} a-deep-tree-needs-no-deep-stack-test
  (testing "given directories hundreds deep and a thread with a small stack → the file at the bottom is found"
    (fs/with-temp-dir [root {}]
      (write-files! root [(str (str/join (repeat deep-levels "d/")) "bottom")])
      (let [found (promise)]
        (doto (Thread. nil #(deliver found (try (mapv fs/file-name (sut/files-under (fs/file root))) (catch Throwable t t)))
                       "small stack" small-stack-bytes)
          (.setDaemon true)
          (.start))
        (is (= ["bottom"] (deref found walk-timeout-ms :timed-out)))))))
