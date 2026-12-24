;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format.file-write
  "The format gate's write of an LSP formatting result into a file: the
   edits applied to its content, the file replaced in place. Split out of
   `gate.format` (rule 210 layer budget)."
  (:require [ai.miniforge.gate.format.text-edits :as text-edits]
            [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption Path StandardCopyOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} apply-text-edits
  [content edits]
  (let [line-starts (text-edits/line-start-offsets content)
        spans (->> edits
                   (map #(text-edits/text-edit->span line-starts content %))
                   (sort-by :start >))]
    (reduce (fn [acc {:keys [start end text]}]
              (str (subs acc 0 start) text (subs acc end)))
            content
            spans)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} apply-format-result!
  [file result]
  (when (:success? result)
    (let [edits (:result result)]
      (when (seq edits)
        ;; Replace the real file, not a symlink pointing at it, and give
        ;; the temp file the original's mode before writing to it: a new
        ;; file gets the umask default, which would drop an exec bit or
        ;; leave a 0600 file's contents readable while the write runs.
        ;; A per-file ACL is not carried: babashka has no ACL attribute
        ;; view, and Linux POSIX ACLs are invisible to NIO anyway. A git
        ;; worktree's files only hold ACLs inherited from their directory,
        ;; which the temp file, created there too, inherits the same way.
        (let [content   (slurp file)
              formatted (apply-text-edits content edits)
              ^Path target (.toRealPath (.toPath (io/file file))
                                        (make-array LinkOption 0))
              tmp       (java.io.File/createTempFile ".fmt-" ".tmp"
                                                     (.toFile (.getParent target)))]
          (try
            (when (.supportsFileAttributeView (Files/getFileStore target) "posix")
              (Files/setPosixFilePermissions
               (.toPath tmp)
               (Files/getPosixFilePermissions target (make-array LinkOption 0))))
            (spit tmp formatted)
            (Files/move (.toPath tmp) target
                        (into-array StandardCopyOption
                                    [StandardCopyOption/ATOMIC_MOVE
                                     StandardCopyOption/REPLACE_EXISTING]))
            (catch Throwable e
              (try (Files/deleteIfExists (.toPath tmp))
                   (catch Throwable cleanup-e (.addSuppressed e cleanup-e)))
              (throw e)))))
      true)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
