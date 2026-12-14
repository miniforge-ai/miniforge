;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.knowledge.file-tree
  "Walking a directory of rule files whose links can lead back into it."
  (:require
   [clojure.java.io :as io])
  (:import
   [java.io File IOException]
   [java.nio.file Files LinkOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} identity-of
  "What `directory` is under every path that reaches it: the system's key
   for it, or its real path where the system gives no key. Nil when it is
   gone."
  [^File directory]
  (let [path (.toPath directory)
        through-links (make-array LinkOption 0)]
    (try
      (or (Files/getAttribute path "fileKey" through-links)
          (.toRealPath path through-links))
      (catch IOException _ nil))))

(defn- ^{:stratum 0} reachable
  "`entry`, or when no file answers to it, the same name under its
   directory's real path. A system follows only so many links in one path,
   and the links that led to the directory count."
  [^File entry]
  (if (.exists entry)
    entry
    (try
      (io/file (.toFile (.toRealPath (.toPath (.getParentFile entry)) (make-array LinkOption 0)))
               (.getName entry))
      (catch IOException _ entry))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} walk
  "`[visited files]` with `directory`'s files added, unless it is in
   `visited`. One that is gone has none."
  [[visited files] ^File directory]
  (let [id (identity-of directory)]
    (if (contains? visited id)
      [visited files]
      (reduce (fn [[seen found :as walked] listed]
                (let [entry ^File (reachable listed)]
                  (cond
                    (.isDirectory entry) (walk walked entry)
                    (.isFile entry) [seen (conj found entry)]
                    :else walked)))
              [(conj visited id) files]
              (.listFiles directory)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} files-under
  "The files under `dir`, a path or a File, as a vector in the order that
   `file-seq` finds them. Links are followed, but each real directory is
   read once, under the first path that reaches it, so links that lead back
   into the tree end the walk. Empty when `dir` is not a directory."
  [dir]
  (peek (walk [#{} []] (io/file dir))))
