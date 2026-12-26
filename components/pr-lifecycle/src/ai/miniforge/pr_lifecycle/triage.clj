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
(ns ai.miniforge.pr-lifecycle.triage
  "Triage for PR fixes: the words that mark a comment as asking for a
   change (the classifier scores comments with them), CI failure parsing,
   and requested changes grouped by file."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Comment classification
(def ^{:stratum 0} actionable-indicators
  "Keywords/phrases that indicate an actionable comment."
  #{;; Direct requests
    "please" "should" "must" "need to" "needs to" "required"
    "change" "fix" "update" "modify" "add" "remove" "delete"
    ;; Problems identified
    "bug" "error" "wrong" "incorrect" "broken" "fails" "failing"
    "issue" "problem" "missing" "undefined" "null" "exception"
    ;; Security/quality
    "security" "vulnerability" "unsafe" "injection" "xss"
    "performance" "memory leak" "race condition"
    ;; Design/architecture
    "violation" "constraint" "requirement" "spec"})

(defn ^{:stratum 0} score-indicators
  "Score text against a set of indicators.
   Returns count of matching indicators."
  [text indicators]
  (let [lower-text (str/lower-case (or text ""))]
    (->> indicators
         (filter #(str/includes? lower-text %))
         count)))

;; CI failure triage
(defn ^{:stratum 0} parse-ci-failure
  "Parse CI failure logs into structured actionable items.

   Arguments:
   - logs: CI log output (string or lines)

   Returns {:test-failures [...] :lint-errors [...] :build-errors [...]
            :actionable-summary string}"
  [logs]
  (let [lines (if (string? logs)
                (str/split-lines logs)
                logs)
        _lower-lines (map str/lower-case lines)

        ;; Extract test failures
        test-failures (->> lines
                           (filter #(or (str/includes? % "FAIL")
                                        (str/includes? % "ERROR")
                                        (str/includes? % "AssertionError")
                                        (re-find #"expected:.*actual:" %)))
                           (take 20)
                           vec)

        ;; Extract lint errors
        lint-errors (->> lines
                         (filter #(or (str/includes? % "warning:")
                                      (str/includes? % "error:")
                                      (re-find #":\d+:\d+:" %)))
                         (take 20)
                         vec)

        ;; Extract build errors
        build-errors (->> lines
                          (filter #(or (str/includes? % "BUILD FAILED")
                                       (str/includes? % "compilation failed")
                                       (str/includes? % "Could not resolve")))
                          vec)]
    {:test-failures test-failures
     :lint-errors lint-errors
     :build-errors build-errors
     :actionable-summary (str/join "\n"
                                   (concat
                                    (when (seq test-failures)
                                      [(str (count test-failures) " test failure(s)")])
                                    (when (seq lint-errors)
                                      [(str (count lint-errors) " lint error(s)")])
                                    (when (seq build-errors)
                                      [(str (count build-errors) " build error(s)")])))}))

(defn ^{:stratum 0} extract-failing-files
  "Extract file paths mentioned in CI failures.

   Returns set of file paths."
  [ci-failure]
  (let [all-lines (concat (:test-failures ci-failure)
                          (:lint-errors ci-failure)
                          (:build-errors ci-failure))
        ;; Common file path patterns
        path-patterns [#"([a-zA-Z0-9_/\-\.]+\.(clj|cljs|cljc|edn|java|py|js|ts))"
                       #"at\s+([a-zA-Z0-9_/\-\.]+):\d+"
                       #"in\s+file\s+([a-zA-Z0-9_/\-\.]+)"]]
    (->> all-lines
         (mapcat (fn [line]
                   (mapcat #(re-seq % line) path-patterns)))
         (map second)
         (filter some?)
         (remove #(str/starts-with? % "java."))
         set)))

;; Review request triage
(defn ^{:stratum 0} extract-requested-changes
  "Extract specific requested changes from review comments.

   Returns sequence of {:file path :change description :original comment}"
  [actionable-comments]
  (->> actionable-comments
       (map (fn [{:keys [comment]}]
              (let [body (:comment/body comment)
                    path (:comment/path comment)
                    line (:comment/line comment)]
                {:file path
                 :line line
                 :change body
                 :original comment})))
       (filter :file) ; Only comments with file context
       vec))

(defn ^{:stratum 0} group-changes-by-file
  "Group requested changes by file for efficient processing."
  [requested-changes]
  (->> requested-changes
       (group-by :file)
       (map (fn [[file changes]]
              {:file file
               :changes (vec changes)
               :lines (set (keep :line changes))}))
       vec))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Parse CI failures
  (parse-ci-failure
   "FAIL in (test-foo)
    expected: 1
    actual: 2
    at foo_test.clj:42

    BUILD FAILED")
  ; => {:test-failures [...] :build-errors [...] ...}

  ;; Extract files from failures
  (extract-failing-files
   {:test-failures ["at foo_test.clj:42"]
    :lint-errors ["src/bar.clj:10:5: error: undefined symbol"]
    :build-errors []})
  ; => #{"foo_test.clj" "src/bar.clj"}

  :leave-this-here)
