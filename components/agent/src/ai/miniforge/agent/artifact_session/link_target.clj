;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.artifact-session.link-target
  "Recording a link on a role file's path, and the file in the worktree that
   a write through it changes."
  (:require
   [ai.miniforge.agent.artifact-session.link-path :as link-path]
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file Files LinkOption Path)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} behind
  "Where a write to `f` lands when a link is on the way to it: `:file`, its
   `:bytes` now (nil when there is no file yet), and `:root`, `workdir` with
   its links followed. Nil when that is outside `workdir`, or is not a file
   that can be read. Nil too when whether a file is there cannot be told,
   as in a directory that cannot be searched: cleanup deletes a file
   recorded as not there."
  [workdir f]
  (try+
    (when-let [file ^Path (some-> (link-path/chain-end f) link-path/landing)]
      (let [root ^Path (fs/real-path workdir)
            there? (fs/exists? file)
            absent? (Files/notExists file (make-array LinkOption 0))]
        (when (and (.startsWith file root) (or absent? (and there? (fs/regular-file? file))))
          (let [bytes (when there? (fs/read-all-bytes file))]
            {:root (str root) :file (str file) :bytes bytes}))))
    (catch java.io.IOException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record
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
