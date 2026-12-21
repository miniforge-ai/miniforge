;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.artifact-session.link-target
  "Recording a link on a role file's path, and the file in the worktree that
   a write through it changes."
  (:require
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file LinkOption Path)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private most-links
  "How many links in a row are followed, as many as Linux does."
  40)

(defn- ^{:stratum 0} real-path
  "Where `f` leads, every link followed. Throws when there is nothing."
  ^Path [f]
  (.toRealPath (fs/path f) (make-array LinkOption 0)))

(defn- ^{:stratum 0} next-path
  "Where the link `f` points."
  ^Path [f]
  (.resolve ^Path (fs/parent f) ^Path (fs/read-link f)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} behind
  "Where a write to `f` lands when a link is on the way to it: `:file`, its
   `:bytes` now (nil when there is no file yet), and `:root`, `workdir` with
   its links followed. Nil when that is outside `workdir`, or is not a file
   that can be read."
  [workdir f]
  (try+
   (when-let [end ^Path (first (drop-while fs/sym-link? (take most-links (iterate next-path (fs/path f)))))]
     (let [root (real-path workdir)
           file (.resolve (real-path (fs/parent end)) (.getFileName end))
           there? (fs/exists? file)]
       (when (and (.startsWith file root) (or (not there?) (fs/regular-file? file)))
         {:root (str root) :file (str file) :bytes (when there? (fs/read-all-bytes file))})))
   (catch java.io.IOException _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record
  "What to keep of `link`, an entry on the way from `workdir` to the role
   file `f`, so that both can be put back: `:link` and `:target`, and as
   `:behind` the file in the worktree that a write to `f` would change. No
   `:behind` when that file is elsewhere, so it is never written or
   deleted."
  [workdir link f]
  (let [file (behind workdir f)]
    (cond-> {:link (str link) :target (str (fs/read-link link))}
      file (assoc :behind file))))

(comment
  (record "." ".miniforge" ".miniforge/implement.edn"))
