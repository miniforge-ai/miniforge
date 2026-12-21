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
(ns ci-stable-tag
  "Naming and planning the stable tag main CI writes on each commit that
   passed every job. Poly's `since:stable` takes the newest stable tag
   reachable from HEAD, so a tag per green main commit keeps a pull
   request's test scope to its own change. `release/tag-ci-commit!` runs
   the git commands."
  (:require
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prefix
  "Start of every stable tag main CI writes. `stable-` puts the tag inside
   workspace.edn's `:stable` pattern, which poly reads as a regex, and
   bb-test-runner's `stable-*` glob. `ci-` keeps it apart from the
   `stable-YYYYMMDD` tag that `release/cut!` deletes and re-creates."
  "stable-ci-")

(def ^{:stratum 0} sha-length
  "Hex digits of the commit id in a CI stable tag's name: the same commit
   always gets the same suffix, and it stays short enough to read."
  12)

(def ^{:stratum 0} tagger
  "Git identity on the tags main CI writes: GitHub's Actions bot, the
   account behind the workflow token that pushes them."
  {:name "github-actions[bot]"
   :email "41898282+github-actions[bot]@users.noreply.github.com"})

(def ^{:stratum 0} full-commit-id
  "A full 40-hex-digit commit id, as GITHUB_SHA gives it."
  #"[0-9a-f]{40}")

(defn ^{:stratum 0} tagged-objects
  "Every object a stable tag points at, from `git ls-remote --tags`
   output: the commit for a lightweight tag; for an annotated tag, the
   tag object and, on its `^{}` line, the commit."
  [ls-remote-out]
  (set (for [line (str/split-lines (str ls-remote-out))
             :let [[object ref] (str/split (str/trim line) #"\s+")]
             :when (and ref (str/starts-with? ref "refs/tags/stable-"))]
         object)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} tag-name
  "The stable tag main CI writes for `sha` on `date`: `prefix`, the date
   as YYYYMMDD, and the commit id's first `sha-length` digits."
  [^java.time.LocalDate date sha]
  (str prefix
       (.format date java.time.format.DateTimeFormatter/BASIC_ISO_DATE)
       "-" (subs sha 0 sha-length)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} plan
  "What main CI does for `sha`, which its run `run-id` passed, given
   origin's tags as `ls-remote-out`. {:error msg} when `sha` is not a full
   commit id; {:skip msg} when a stable tag already points at it, as after
   a re-run or a tag made by hand; else {:tag name :message text}."
  [date sha run-id ls-remote-out]
  (cond
    (not (and (string? sha) (re-matches full-commit-id sha)))
    {:error (str "Not a full commit id: " (pr-str sha) "; not tagging.")}

    (contains? (tagged-objects ls-remote-out) sha)
    {:skip (str "A stable tag already points at " sha "; not tagging.")}

    :else
    {:tag (tag-name date sha)
     :message (str "Stable: ci.yml run " run-id " passed every job on main")}))
