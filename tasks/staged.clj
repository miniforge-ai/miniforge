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
   staged path that has content in the index."
  (:require
   [babashka.process :as p]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} files
  "Paths staged for the next commit that are added, copied, modified or
   renamed, the new name for a rename. Deleted paths are left out, since
   there is no file to check. Without R, a file renamed and edited in
   the same commit was never linted or formatted, because `git diff`
   detects renames by default. Paths are read NUL-separated (`-z`), so a
   name git would quote, such as one with a non-ASCII letter, comes back
   as it is."
  []
  (-> (p/sh "git" "diff" "--cached" "--name-only" "-z" "--diff-filter=ACMR")
      :out
      (str/split #"\u0000")
      (->> (remove str/blank?))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (files)
  :leave-this-here)
