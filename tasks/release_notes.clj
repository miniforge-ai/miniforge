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
(ns release-notes
  "release.yml's check, before it creates a GitHub release, that the notes
   GitHub generates fit in the release body. GitHub refuses a body over
   125000 characters, and the generated notes list every PR since the last
   published release, so after a long gap they alone run past it. When
   they do not fit, or cannot be measured, the release goes out without
   them, and its Changes line links the comparison with the last release."
  (:require
   [babashka.process :as p]
   [clojure.string :as str]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-notes-chars
  "Longest generated notes that still fit beside release.yml's body
   template, about 3000 characters, under GitHub's 125000."
  120000)

(defn ^{:stratum 0} changes-line
  "The release body's Changes line. When the notes fit, GitHub appends
   them below it; otherwise it links the comparison of `tag` with
   `previous`, the last published release, or `tag`'s commit list when
   there is none or it is `tag` itself (a rerun after `tag` was published,
   whose comparison would be empty). It is release-page text, so it comes
   from the user-locale catalog."
  [repo tag previous fits]
  (cond
    fits                  (msg/user-t :release-notes/below)
    (or (str/blank? previous)
        (= previous tag)) (msg/user-t :release-notes/too-many
                                      {:url (str "https://github.com/" repo "/commits/" tag)})
    :else                 (msg/user-t :release-notes/too-many
                                      {:url (str "https://github.com/" repo "/compare/" previous "..." tag)})))

(defn ^{:stratum 0} output-lines
  "The step's GITHUB_OUTPUT lines: `fits` and `changes`."
  [fits changes]
  (str "fits=" fits "\nchanges=" changes "\n"))

(defn ^{:stratum 0} gh-api
  "Trimmed output of `gh api` with `args`, or nil when it fails or prints
   nothing."
  [& args]
  (let [{:keys [exit out]} (apply p/sh "gh" "api" args)]
    (when (zero? exit)
      (not-empty (str/trim (str out))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fits?
  "True when `length`, the generated notes' character count, is known and
   at most `max-notes-chars`."
  [length]
  (boolean (and (int? length) (<= length max-notes-chars))))

(defn ^{:stratum 1} notes-length
  "Character count of the notes GitHub would generate for `tag` in `repo`,
   or nil when they cannot be measured."
  [repo tag]
  (some-> (gh-api (str "repos/" repo "/releases/generate-notes")
                  "-f" (str "tag_name=" tag) "--jq" ".body | length")
          parse-long))

(defn ^{:stratum 1} latest-tag
  "Tag of `repo`'s latest published release, or nil when it has none."
  [repo]
  (gh-api (str "repos/" repo "/releases/latest") "--jq" ".tag_name"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check!
  "Measure the notes GitHub would generate for `tag` in `repo`, print the
   result, and append the step's outputs to the file `output`; with no
   arguments, for TAG in GITHUB_REPOSITORY, to GITHUB_OUTPUT. The last
   release is looked up only when the notes do not fit, for the Changes
   line's link, so a lookup that stalls cannot hold back notes that fit."
  ([]
   (check! {:repo   (System/getenv "GITHUB_REPOSITORY")
            :tag    (System/getenv "TAG")
            :output (System/getenv "GITHUB_OUTPUT")}))
  ([{:keys [repo tag output]}]
   (let [length   (notes-length repo tag)
         fits     (fits? length)
         previous (when-not fits (latest-tag repo))]
     (println (msg/t :release-notes/measured
                     {:length   (if length (str length) (msg/t :release-notes/unknown))
                      :fits     fits
                      :previous (cond fits     (msg/t :release-notes/not-looked-up)
                                      previous previous
                                      :else    (msg/t :release-notes/none))}))
     (spit output (output-lines fits (changes-line repo tag previous fits)) :append true))))
