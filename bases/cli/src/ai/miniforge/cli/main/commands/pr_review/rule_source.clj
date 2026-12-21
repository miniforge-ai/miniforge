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
(ns ai.miniforge.cli.main.commands.pr-review.rule-source
  "Whether the PR under review changes the rules it is reviewed against.
   The review reads its standards directory or pack file from the working
   directory. In the URL flow that is the PR's own checkout, so the PR
   could remove or loosen the rules it is checked by.

   Layer 0: a rule path relative to the repo, a changed path that touches
            it, the files the PR changes
   Layer 1: the refusal when the PR changes its own rule source"
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} repo-relative
  "The forms of `path`, resolved against the working directory as the
   review reads it, relative to `repo-path`: as written, and with links
   resolved, each kept when it lies in the repo. \"\" stands for the repo
   root. Empty when `path` lies outside the repo."
  [repo-path path]
  (let [forms (fn [p] [(fs/normalize (fs/absolutize p)) (fs/canonicalize p)])]
    (set (for [[root target] (map vector (forms repo-path) (forms path))
               :when (fs/starts-with? target root)]
           (str (fs/relativize root target))))))

(defn ^{:stratum 0} touches?
  "True when `changed`, a path git lists as changed, is `rel`, lies under
   it, or is a directory above it, which the PR may have replaced, such as
   with a link. Every path touches \"\", the repo root."
  [rel changed]
  (or (= "" rel)
      (= rel changed)
      (str/starts-with? changed (str rel "/"))
      (str/starts-with? rel (str changed "/"))))

(defn ^{:stratum 0} changed-files
  "The paths the PR's own commits change, `git diff --name-only
   <base-ref>...HEAD` in `repo-path`: changes on the base after the PR
   branched are not the PR's. Nil when git fails."
  [repo-path base-ref]
  (let [{:keys [exit out]} (process/sh {:dir (str repo-path)}
                                       "git" "diff" "--name-only" "--end-of-options"
                                       (str base-ref "...HEAD") "--")]
    (when (zero? exit)
      (vec (remove str/blank? (str/split-lines out))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pr-rules-refusal
  "The `:invalid-input` anomaly when the PR under review changes `path`,
   the rule source the review reads, or a directory above it. Only a path
   inside `repo-path` is checked: rules read from elsewhere are not the
   PR's. When git cannot list the PR's changes against `base-ref`, the
   review cannot tell, so that is refused too. Nil otherwise."
  [repo-path base-ref path]
  (let [rels (repo-relative repo-path path)]
    (when (seq rels)
      (if-let [changed (changed-files repo-path base-ref)]
        (when-let [file (first (for [f changed rel rels :when (touches? rel f)] f))]
          (anomaly/anomaly :invalid-input
                           (messages/t :pr/review-rules-in-pr {:path path :file file})
                           {:rules path :changed file}))
        (anomaly/anomaly :invalid-input
                         (messages/t :pr/review-changes-unknown {:path path :base base-ref})
                         {:rules path :base-ref base-ref})))))
