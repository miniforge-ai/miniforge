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
(ns release
  "Release and stability tagging tasks.

   Three tasks:
   - stable!  — Run full test suite, tag as stable if green. For poly change detection.
   - tag-ci-commit! — Tag the commit main CI just passed as stable; ci.yml
                runs it once every other job has passed (see ci-stable-tag).
   - cut!     — Tag a DateVer release + stable tag, push to trigger CI + Homebrew.
                Runs no tests itself: it refuses unless HEAD's ci.yml push run
                on main passed (see release-gate)."
  (:require
   [babashka.process :as p]
   [ci-stable-tag]
   [clojure.string :as str]
   [release-gate]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} sh [& args]
  (let [{:keys [exit out]} (apply p/sh {:out :string :err :string} args)]
    (when (zero? exit) (str/trim out))))

(defn- ^{:stratum 0} today-str []
  (let [now (java.time.LocalDate/now)]
    (format "%d%02d%02d" (.getYear now) (.getMonthValue now) (.getDayOfMonth now))))

(defn ^{:stratum 0} next-datever
  "The DateVer for the next release on `date`: one past the highest N
   among `tags-out` (the `git tag -l vYYYY.MM.DD.*` output for that day),
   or N = 1 when the day has no release tag yet. Only whole
   vYYYY.MM.DD.N tags count: blank lines and any other suffix (rc.99,
   1-rc) are ignored, so empty output gives .1 and a gap left by a
   deleted tag is never reused."
  [^java.time.LocalDate date tags-out]
  (let [taken (keep (fn [tag] (some-> (re-matches #"v\d{4}\.\d{2}\.\d{2}\.(\d+)" (str/trim tag))
                                      second parse-long))
                    (str/split-lines (str tags-out)))
        n     (inc (reduce max 0 taken))]
    (format "%d.%02d.%02d.%d" (.getYear date) (.getMonthValue date) (.getDayOfMonth date) n)))

(def ^{:stratum 0} stable-checks
  "The bb tasks a commit must pass before anyone tags it stable by hand:
   Polylith's tagging guide asks that `poly check` succeed, all code
   compile and all tests pass. The tests load only the code they require,
   so `compile` runs as well. Main CI runs the same checks as jobs."
  ["poly:check" "compile" "test:all"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failed-stable-check
  "Run `stable-checks` in order, stopping at the first that fails: that
   task's name, or nil when all pass."
  []
  (some #(when-not (zero? (:exit (p/sh {:inherit true} "bb" %))) %) stable-checks))

(defn- ^{:stratum 1} datever []
  (let [now    (java.time.LocalDate/now)
        prefix (format "v%d.%02d.%02d." (.getYear now) (.getMonthValue now) (.getDayOfMonth now))]
    (next-datever now (sh "git" "tag" "-l" (str prefix "*")))))

(defn- ^{:stratum 1} on-main? []
  (= "main" (sh "git" "branch" "--show-current")))

(defn- ^{:stratum 1} clean-working-tree? []
  (str/blank? (sh "git" "status" "--porcelain")))

(defn ^{:stratum 1} tag-ci-commit!
  "Tag `sha` stable after main CI's run `run-id` passed every job, unless
   a stable tag already points at it. Runs no tests: ci.yml's stable-tag
   job calls it only after all its other jobs passed. Gives the plan it
   acted on; {:error msg} when origin's tags cannot be listed. A failed
   `git tag` or push throws."
  [sha run-id]
  (let [listed (sh "git" "ls-remote" "--tags" "origin")
        plan (if (nil? listed)
               {:error "Could not list origin's tags; not tagging."}
               (ci-stable-tag/plan (java.time.LocalDate/now java.time.ZoneOffset/UTC)
                                   sha run-id listed))]
    (when-let [tag (:tag plan)]
      (p/shell "git" "-c" (str "user.name=" (:name ci-stable-tag/tagger))
               "-c" (str "user.email=" (:email ci-stable-tag/tagger))
               "tag" "-a" tag sha "-m" (:message plan))
      (p/shell "git" "push" "origin" (str "refs/tags/" tag)))
    (println (or (:error plan) (:skip plan) (str "Pushed " (:tag plan))))
    plan))

;------------------------------------------------------------------------------ Layer 2

;; Stable tag — run tests, tag if green
(defn ^{:stratum 2} stable!
  "Run `stable-checks`: poly check, compile, then the full test suite (brick,
   project integration and development). If all pass, push a
   stable-YYYYMMDD tag so poly only tests changed bricks."
  []
  (when-not (on-main?)
    (println "Must be on main to tag stable.")
    (System/exit 1))
  (println "Running poly check, compile and the full test suite...")
  (if-let [failed (failed-stable-check)]
    (do (println (str "bb " failed " failed — not tagging."))
        (System/exit 1))
    (let [tag (str "stable-" (today-str))]
      (println (str "All checks green. Tagging " tag "..."))
      (p/shell "git" "tag" "-a" tag "-m" (str "Stable: " tag " — full suite green"))
      (p/shell "git" "push" "origin" tag)
      (println (str "Pushed " tag)))))

;; Release — version tag + stable tag, push to trigger CI
(defn ^{:stratum 2} cut!
  "Tag a DateVer release + stable tag, push both to trigger the release
   workflow (CI builds binaries, creates GitHub release, updates Homebrew).
   Runs no tests: refuses unless on main with a clean tree and HEAD's
   ci.yml push run on main passed."
  []
  (when-not (on-main?)
    (println "Must be on main to cut a release.")
    (System/exit 1))
  (when-not (clean-working-tree?)
    (println "Working tree is dirty. Commit or stash first.")
    (System/exit 1))
  (when-let [blocker (release-gate/ci-blocker (sh "git" "rev-parse" "HEAD"))]
    (println blocker)
    (System/exit 1))
  (let [version    (datever)
        vtag       (str "v" version)
        stable-tag (str "stable-" (today-str))]
    (println (str "Cutting release " vtag "..."))
    ;; Version tag — triggers release.yml
    (p/shell "git" "tag" "-a" vtag "-m" (str "Release " version))
    ;; Stable tag — keeps poly change detection current
    (let [existing-stable (sh "git" "tag" "-l" stable-tag)]
      (when (seq existing-stable)
        (println (str "Updating existing " stable-tag " tag..."))
        (p/shell "git" "tag" "-d" stable-tag)
        (p/shell "git" "push" "origin" (str ":refs/tags/" stable-tag))))
    (p/shell "git" "tag" "-a" stable-tag "-m" (str "Stable: " vtag " release"))
    ;; Push both
    (p/shell "git" "push" "origin" vtag stable-tag)
    (println)
    (println (str "Release " vtag " tagged and pushed."))
    (println "CI will build binaries, create GitHub release, and update Homebrew.")
    (println (str "Track: gh run list --workflow release.yml --limit 1"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (datever)
  (today-str)
  (on-main?)
  (clean-working-tree?)
  :leave-this-here)
