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
(ns ai.miniforge.workflow.dag-plan-bricks
  "Which Polylith bricks a plan task creates, and which it names.

   A task creates a brick when it lists the brick's `deps.edn` among its
   exclusive files and the brick does not exist yet. A task names a brick
   when its description or one of its exclusive files contains the
   brick's name as a whole name (see `brick-name-pattern`)."
  (:require
   [clojure.string :as str])
  (:import
   (java.util.regex Pattern)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} brick-dirs
  "Workspace directories that hold Polylith bricks."
  #{"components" "bases"})

(def ^{:stratum 0} brick-deps-file
  "The file every brick has at its root."
  "deps.edn")

(defn ^{:stratum 0} brick-name
  "The brick's name in BRICK-DIR, such as `canary` in `components/canary`."
  [brick-dir]
  (second (str/split brick-dir #"/")))

(defn ^{:stratum 0} brick-name-pattern
  "A regex matching BRICK-NAME, or its underscore form as in source
   paths, as a whole name: not preceded or followed by a word character
   or a hyphen. `index-quality` matches in `index-quality.interface`,
   `index-quality/measure-quality` and `index_quality/core.clj`, but not
   in `repo-index-quality-measured`."
  [brick-name]
  (let [forms (distinct [brick-name (str/replace brick-name "-" "_")])
        alternatives (str/join "|" (map #(Pattern/quote %) forms))]
    (re-pattern (str "(?<![\\w-])(?:" alternatives ")(?![\\w-])"))))

(defn ^{:stratum 0} task-texts
  "The text of TASK that can name a brick: its description, then each of
   its exclusive files."
  [task]
  (cons (str (get task :task/description))
        (get task :task/exclusive-files)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} brick-deps-dir
  "The brick directory, such as `components/canary`, when PATH is that
   brick's `deps.edn`; otherwise nil."
  [path]
  (let [[dir brick file & more] (str/split path #"/")]
    (when (and (contains? brick-dirs dir)
               (seq brick)
               (= brick-deps-file file)
               (empty? more))
      (str dir "/" brick))))

(defn ^{:stratum 1} names-brick?
  "True when TASK's description or one of its exclusive files names the
   brick at BRICK-DIR."
  [task brick-dir]
  (let [pattern (brick-name-pattern (brick-name brick-dir))]
    (boolean (some #(re-find pattern %) (task-texts task)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} created-bricks
  "The brick directories whose `deps.edn` TASK lists among its exclusive
   files and for which EXISTING-BRICK? returns false."
  [task existing-brick?]
  (->> (get task :task/exclusive-files)
       (keep brick-deps-dir)
       (remove existing-brick?)
       distinct))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (created-bricks {:task/exclusive-files ["components/canary/deps.edn"]} (constantly false))
  (names-brick? {:task/description "Uses index-quality.interface."} "components/index-quality")

  :leave-this-here)
