;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.knowledge.file-tree
  "Walking a directory of rule files whose links can lead back into it."
  (:require
   [clojure.java.io :as io])
  (:import
   [java.io File]
   [java.nio.file LinkOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} walk
  "`[visited files]` with `directory`'s files added, unless its real path
   is in `visited`."
  [[visited files] ^File directory]
  (let [real-path (.toRealPath (.toPath directory) (make-array LinkOption 0))]
    (if (contains? visited real-path)
      [visited files]
      (reduce (fn [[seen found :as walked] ^File entry]
                (cond
                  (.isDirectory entry) (walk walked entry)
                  (.isFile entry) [seen (conj found entry)]
                  :else walked))
              [(conj visited real-path) files]
              (.listFiles directory)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} files-under
  "The files under `dir`, a path or a File, as a vector in the order that
   `file-seq` finds them. Links are followed, but each real directory is
   read once, under the first path that reaches it, so links that lead back
   into the tree end the walk. Empty when `dir` is not a directory."
  [dir]
  (let [root (io/file dir)]
    (if (.isDirectory root)
      (peek (walk [#{} []] root))
      [])))
