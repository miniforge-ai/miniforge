;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.knowledge.file-tree
  "Walking a directory of rule files whose links can lead back into it."
  (:require
   [clojure.java.io :as io]
   [slingshot.slingshot :refer [try+]])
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
    (try+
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
    (try+
      (io/file (.toFile (.toRealPath (.toPath (.getParentFile entry)) (make-array LinkOption 0)))
               (.getName entry))
      (catch IOException _ entry))))

(defn- ^{:stratum 0} listed-first
  "`pending` with what `directory` lists put before it, in listing order."
  [pending ^File directory]
  (into pending (reverse (.listFiles directory))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} files-under
  "The files under `dir`, a path or a File, as a vector in the order that
   `file-seq` finds them. Links are followed, but each real directory is
   read once, under the first path that reaches it, so links that lead back
   into the tree end the walk. Empty when `dir` is not a directory."
  [dir]
  (let [root (io/file dir)]
    (loop [pending (listed-first () root)
           visited #{(identity-of root)}
           files []]
      (if (empty? pending)
        files
        (let [entry ^File (reachable (peek pending))
              others (pop pending)]
          (if (.isFile entry)
            (recur others visited (conj files entry))
            (let [id (identity-of entry)]
              (recur (cond-> others (not (contains? visited id)) (listed-first entry))
                     (conj visited id)
                     files))))))))
