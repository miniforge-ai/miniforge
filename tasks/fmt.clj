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
(ns fmt
  "`bb fmt:md`: wrap and `markdownlint --fix` the staged Markdown files,
   then re-stage them. Both rewrite the working-tree file, so re-staging
   it whole would commit changes left unstaged. A staged file with
   unstaged changes stops the commit instead."
  (:require
   [babashka.process :as p]
   [clojure.string :as str]
   [fmt-wrap]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} staged-files []
  (-> (p/sh "git" "diff" "--cached" "--name-only" "--diff-filter=ACM")
      :out
      str/split-lines
      (->> (remove str/blank?))))

(defn ^{:stratum 0} unstaged-files
  "Files with working-tree changes beyond what is staged, as after
   `git add -p`."
  []
  (-> (p/sh "git" "diff" "--name-only")
      :out
      str/split-lines
      (->> (remove str/blank?))
      set))

(defn ^{:stratum 0} format-and-restage!
  "Wrap long prose lines in FILES, `markdownlint --fix` them, and stage
   the result. Exits with markdownlint's code when it fails."
  [files]
  (println (msg/t :fmt/formatting {:count (count files)}))
  (doseq [f files]
    (when (fmt-wrap/wrap-md-file! f)
      (println (msg/t :fmt/wrapped {:file f}))))
  (let [{:keys [exit]} (apply p/sh "markdownlint" "--fix" files)]
    (when-not (zero? exit)
      (System/exit exit)))
  (doseq [f files]
    (p/sh "git" "add" f)))

(defn ^{:stratum 0} refuse-partially-staged!
  "Stop the commit, naming FILES: staged Markdown files with unstaged
   changes, which formatting would stage whole."
  [files]
  (println (msg/t :severity/error)
           (msg/t :fmt/partially-staged)
           (str/join (msg/t :list/separator) files))
  (System/exit 1))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} staged-by-ext [ext]
  (->> (staged-files)
       (filter (fn [f] (str/ends-with? f ext)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} md-staged []
  (let [md-files (->> (staged-by-ext ".md")
                      ;; Markdown under test-resources/ or fixtures/ is DATA —
                      ;; verbatim copies of a generator's output that tests
                      ;; parse. Wrapping it breaks the verbatim property and
                      ;; can split a frontmatter value across lines, corrupting
                      ;; what the fixture exists to pin. Prose formatting is
                      ;; for prose.
                      (remove #(re-find #"(?i)(^|/)(test-resources|fixtures?)/" %)))]
    (if (seq md-files)
      (let [dirty  (unstaged-files)
            unsafe (filter dirty md-files)]
        (if (seq unsafe)
          (refuse-partially-staged! unsafe)
          (format-and-restage! md-files)))
      (println (msg/t :fmt/no-files)))))
