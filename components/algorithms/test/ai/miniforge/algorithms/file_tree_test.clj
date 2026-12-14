;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.algorithms.file-tree-test
  "A walk reads each real directory once, whatever its links do."
  (:require
   [ai.miniforge.algorithms.interface :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} names-under
  "The files under `dir`, as paths relative to `root`."
  [root dir]
  (mapv #(str (fs/relativize root %)) (sut/files-under (fs/file dir))))

(defn- ^{:stratum 0} write-files!
  "Write an empty file at each of `paths` under `root`."
  [root paths]
  (doseq [path paths :let [file (fs/path root path)]]
    (fs/create-dirs (fs/parent file))
    (spit (str file) "")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} files-are-listed-in-path-order-test
  (fs/with-temp-dir [root {}]
    (write-files! root ["b/two" "b/one" "c" "a/deep/er/three"])
    (is (= ["a/deep/er/three" "b/one" "b/two" "c"] (names-under root root)))
    (testing "a path given as text, a file, and nothing at all"
      (is (= ["b/one" "b/two"] (names-under root (str (fs/path root "b")))))
      (is (= [[] []] (map sut/files-under [(str (fs/path root "c")) (str (fs/path root "none"))]))))))

(deftest ^{:stratum 1} links-are-followed-once-test
  (fs/with-temp-dir [root {}]
    (write-files! root ["tree/own" "tree/real/inner" "shared/kept"])
    (doseq [[link target] [["tree/to-itself" "."] ["tree/real/to-its-parent" ".."] ["tree/shared" "../shared"]
                           ["tree/shared-again" "../shared"] ["tree/to-a-file" "own"] ["tree/to-nothing" "none"]]]
      (fs/create-sym-link (fs/path root link) target))
    (testing "loops end, and a directory reached twice is listed once"
      (is (= ["tree/own" "tree/real/inner" "tree/shared/kept" "tree/to-a-file"]
             (names-under root (fs/path root "tree")))))
    (testing "the directory itself can be a link"
      (fs/create-sym-link (fs/path root "entry") "shared")
      (is (= ["entry/kept"] (names-under root (fs/path root "entry")))))))
