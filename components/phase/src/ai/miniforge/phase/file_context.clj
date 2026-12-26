;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.phase.file-context
  "Load existing file contents for agent context.

   Reads files with safety limits, from disk or through a reader the
   caller supplies (a governed run's capsule checkout), providing agents
   visibility into existing implementations. The limits come from
   `file-context-config/limits`."
  (:require [ai.miniforge.phase.file-context-config :as file-context-config]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.nio.charset StandardCharsets)
           (java.nio.file LinkOption)))

;------------------------------------------------------------------------------ Layer 0

;; File reading
(defn ^{:stratum 0} limited-entry
  "The file map for PATH's TEXT, truncated to MAX-LINES lines:
   {:path :content :truncated? :lines}."
  [path max-lines text]
  (let [all-lines (str/split-lines text)
        line-count (count all-lines)
        truncated? (> line-count max-lines)]
    {:path path
     :content (str/join "\n" (take max-lines all-lines))
     :truncated? truncated?
     :lines (min line-count max-lines)}))

(defn ^{:stratum 0} byte-prefix
  "TEXT cut to at most MAX-BYTES bytes of UTF-8, at a character boundary,
   or TEXT itself when it fits."
  [text max-bytes]
  (let [bytes (.getBytes ^String text StandardCharsets/UTF_8)]
    (if (<= (alength bytes) max-bytes)
      text
      ;; Back up over continuation bytes (10xxxxxx) to a character's start.
      (let [end (loop [i (long max-bytes)]
                  (if (and (pos? i) (= 0x80 (bit-and (aget bytes i) 0xC0))) (recur (dec i)) i))]
        (String. bytes 0 (int end) StandardCharsets/UTF_8)))))

(defn ^{:stratum 0} file-within-root
  "The file at relative `path` under `worktree-path`, at its real path, or
   nil when it is missing, when `path` is absolute, or when its real path,
   with `..` segments and symlinks resolved, is outside the worktree's real
   path. An empty path or `.` gives the worktree itself, which
   `host-file-text` refuses as a directory. A symlink in a checked-out
   tree can point at any file on this host: `mf pr respond` checks out any PR, a fork's included, and reading
   through such a link would put that file in an agent's prompt."
  [worktree-path path]
  (try
    (let [follow-links (make-array LinkOption 0)
          root (.toRealPath (.toPath (io/file worktree-path)) follow-links)
          real (.toRealPath (.toPath (io/file worktree-path path)) follow-links)]
      (when (.startsWith real root)
        (.toFile real)))
    (catch java.io.IOException _ nil)
    ;; io/file refuses an absolute second path.
    (catch IllegalArgumentException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} host-file-text
  "The content of PATH under WORKTREE-PATH on this host, or nil for a
   non-existent or directory path, an unreadable file, or a path whose real
   path is outside the worktree (`file-within-root`)."
  [worktree-path path]
  (try
    (when-let [f (file-within-root worktree-path path)]
      (when (.isFile f)
        (slurp f)))
    (catch Exception _
      nil)))

;; Loading
(defn ^{:stratum 1} load-files-with
  "Load file contents for files in scope, each read with READ-TEXT, a
   function of a relative path returning its text or nil.

   Arguments:
   - read-text - (fn [path] text-or-nil)
   - files-in-scope - Seq of relative file paths
   - opts - Optional map with :max-files and :max-lines-per-file overrides,
     and :max-bytes-per-file, a cap in bytes with no default
     (`byte-prefix`), applied before the line cap

   Returns:
   - Vector of file maps {:path :content :truncated? :lines},
     capped at max-files. Paths READ-TEXT returns nil for are removed. A
     cut by bytes marks :truncated? as a cut by lines does."
  [read-text files-in-scope opts]
  (let [{:keys [max-files max-lines-per-file max-bytes-per-file]} (merge file-context-config/limits opts)]
    (when (seq files-in-scope)
      (into []
            (keep (fn [path]
                    (when-let [text (read-text path)]
                      (let [cut (cond-> text max-bytes-per-file (byte-prefix max-bytes-per-file))]
                        (cond-> (limited-entry path max-lines-per-file cut)
                          (< (count cut) (count text)) (assoc :truncated? true))))))
            (take max-files files-in-scope)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-files-in-scope
  "Load existing file contents for files in scope, from WORKTREE-PATH on
   this host (`load-files-with`, `host-file-text`).

   Arguments:
   - worktree-path - Root directory of the worktree
   - files-in-scope - Seq of relative file paths
   - opts - Optional map with :max-files and :max-lines-per-file overrides

   Returns:
   - Vector of file maps {:path :content :truncated? :lines},
     capped at max-files. Nil entries are removed."
  ([worktree-path files-in-scope]
   (load-files-in-scope worktree-path files-in-scope {}))
  ([worktree-path files-in-scope opts]
   (load-files-with #(host-file-text worktree-path %) files-in-scope opts)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Load files from the current directory
  (load-files-in-scope "." ["deps.edn" "README.md"])

  ;; Load through a reader of your own
  (load-files-with {"a.clj" "(ns a)"} ["a.clj" "missing.clj"] {:max-lines-per-file 50})

  :leave-this-here)
