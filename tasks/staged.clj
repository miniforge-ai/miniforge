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
(ns staged
  "The files the pre-commit hook's lint and format steps check: every
   staged path that has content in the index, and the paths with changes
   left unstaged."
  (:require
   [babashka.process :as p]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} names
  "The paths `git diff --name-only` lists with ARGS. They are read
   NUL-separated (`-z`), so a name git would quote, such as one with a
   non-ASCII letter, comes back as it is, the same in every list.
   Throws when git fails: an empty list would pass every check, and
   would pass a partly staged file off as fully staged, so fixing and
   restaging it would commit its unstaged changes."
  [& args]
  (-> (apply p/shell {:out :string} "git" "diff" (concat args ["--name-only" "-z"]))
      :out
      (str/split #"\u0000")
      (->> (remove str/blank?))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} files
  "Paths staged for the next commit that are added, copied, modified or
   renamed, the new name for a rename. Deleted paths are left out, since
   there is no file to check. Without R, a file renamed and edited in
   the same commit was never linted or formatted, because `git diff`
   detects renames by default."
  []
  (names "--cached" "--diff-filter=ACMR"))

(defn ^{:stratum 1} unstaged
  "The set of paths with working-tree changes beyond what is staged, as
   `files` names them: a partly staged file (after `git add -p`) is in
   both."
  []
  (set (names)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (files)
  (unstaged)
  :leave-this-here)
