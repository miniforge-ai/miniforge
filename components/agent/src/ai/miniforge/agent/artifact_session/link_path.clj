;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.artifact-session.link-path
  "The links on a path, followed as the file system follows them, and
   where a write to the path's end lands."
  (:require
   [babashka.fs :as fs])
  (:import
   (java.nio.file Path)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private most-links
  "How many links in a row are followed, as many as Linux does."
  40)

(def ^{:stratum 0} ^:private stepping-names
  "Names that step within the path rather than naming an entry."
  #{"." ".."})

(defn- ^{:stratum 0} next-path
  "Where the link `f` points."
  ^Path [f]
  (.resolve ^Path (fs/parent f) ^Path (fs/read-link f)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} chain-end
  "The first entry on the way from `f` that is not a link. The way may
   hold up to `most-links` links; nil when it holds more. Throws an
   IOException when a link cannot be read."
  ^Path [f]
  (first (drop-while fs/sym-link? (take (inc most-links) (iterate next-path (fs/path f))))))

(defn ^{:stratum 1} landing
  "Where a write to `end`, which is not a link, lands: the nearest of its
   directories that is there, every link followed, then the names below it
   not made yet. Nil for a root, or when one of those names is `.` or `..`,
   as where it leads depends on what is made there."
  ^Path [^Path end]
  (let [[unmade [made]] (split-with #(not (fs/exists? % {:nofollow-links true}))
                                    (take-while some? (iterate fs/parent (fs/parent end))))
        names (conj (mapv #(.getFileName ^Path %) (reverse unmade)) (.getFileName end))]
    (when (and made (not-any? (comp stepping-names str) names))
      (reduce #(.resolve ^Path %1 ^Path %2) (fs/real-path made) names))))

(comment
  (landing (chain-end ".miniforge/implement.edn")))
