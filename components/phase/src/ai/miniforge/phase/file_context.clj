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
   visibility into existing implementations."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Defaults
(def ^{:stratum 0} defaults
  "Default limits for file loading. Override via opts map."
  {:max-files 25
   :max-lines-per-file 500})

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

(defn ^{:stratum 0} host-file-text
  "The content of PATH under WORKTREE-PATH on this host, or nil for a
   non-existent or directory path or an unreadable file."
  [worktree-path path]
  (try
    (let [f (io/file worktree-path path)]
      (when (and (.exists f) (.isFile f))
        (slurp f)))
    (catch Exception _
      nil)))

;------------------------------------------------------------------------------ Layer 1

;; Loading
(defn ^{:stratum 1} load-files-with
  "Load file contents for files in scope, each read with READ-TEXT, a
   function of a relative path returning its text or nil.

   Arguments:
   - read-text - (fn [path] text-or-nil)
   - files-in-scope - Seq of relative file paths
   - opts - Optional map with :max-files and :max-lines-per-file overrides

   Returns:
   - Vector of file maps {:path :content :truncated? :lines},
     capped at max-files. Paths READ-TEXT returns nil for are removed."
  [read-text files-in-scope opts]
  (let [{:keys [max-files max-lines-per-file]} (merge defaults opts)]
    (when (seq files-in-scope)
      (into []
            (keep #(some->> (read-text %) (limited-entry % max-lines-per-file)))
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
