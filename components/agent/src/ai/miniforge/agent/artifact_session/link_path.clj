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

(defn- ^{:stratum 0} unmade?
  "True when nothing, not even a link, is at `p`."
  [p]
  (not (fs/exists? p {:nofollow-links true})))

(defn- ^{:stratum 0} ancestry
  "`end`'s directories, nearest first, up to the root."
  [end]
  (take-while some? (iterate fs/parent (fs/parent end))))

(defn- ^{:stratum 0} names-below
  "The names below the directories `unmade`, nearest first, down to `end`."
  [unmade ^Path end]
  (conj (mapv #(.getFileName ^Path %) (reverse unmade)) (.getFileName end)))

(defn- ^{:stratum 0} under
  "`names` resolved in turn below `dir`."
  ^Path [^Path dir names]
  (reduce #(.resolve ^Path %1 ^Path %2) dir names))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} chain-end
  "The first entry on the way from `f` that is not a link. The way may
   hold up to `most-links` links; nil when it holds more. Throws an
   IOException when a link cannot be read. `f` is made absolute first,
   without normalizing it, so each link on the way has a directory its
   target is read from."
  ^Path [f]
  (first (drop-while fs/sym-link? (take (inc most-links) (iterate next-path (fs/absolutize f))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} landing
  "Where a write to `end`, which is not a link, lands: the nearest of its
   directories that is there, every link followed, then the names below it
   not made yet. A directory there that is a link counts as where the link
   leads, which may not be made yet either. Nil for a root, when one of
   those names is `.` or `..`, as where it leads depends on what is made
   there, or past `most-links` directory links."
  ^Path [^Path end]
  (loop [end end hops 0]
    (let [[unmade [made]] (split-with unmade? (ancestry end))
          names (names-below unmade end)]
      (cond
        (or (nil? made) (some (comp stepping-names str) names)) nil
        (not (fs/sym-link? made)) (under (fs/real-path made) names)
        (< hops most-links) (when-let [beyond (some-> (chain-end made) (under names))] (recur beyond (inc hops)))))))

(comment
  (landing (chain-end ".miniforge/implement.edn")))
