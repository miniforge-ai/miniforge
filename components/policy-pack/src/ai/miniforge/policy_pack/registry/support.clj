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
(ns ai.miniforge.policy-pack.registry.support
  "Version comparison, glob matching, rule applicability, dedup, and
   signature-decoding helpers for `ai.miniforge.policy-pack.registry`.

   Split out of `registry` (rule 210: the combined namespace measured 5
   real layers, over the budget of 3) — the protocol, the stateful
   InMemoryPackRegistry, and the registry constructor stay in the
   parent namespace; the pure functions they compose live here.

   Layer 0: parse-datever, glob-matches? (a delegate to the `glob`
     namespace, which owns the pattern syntax), decode-signature,
     dedupe-by-id, artifact-paths
   Layer 1: compare-versions (over parse-datever), path-in-scope? (over
     glob-matches?), artifact-matches-globs? (over glob-matches? and
     artifact-paths)
   Layer 2: latest-version (over compare-versions), rule-applies? (over
     artifact-matches-globs?)"
  (:require
   [ai.miniforge.policy-pack.glob :as glob]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Version comparison helpers
(defn ^{:stratum 0} parse-datever
  "Parse DateVer string (YYYY.MM.DD) into comparable vector."
  [version-str]
  (when version-str
    (try
      (mapv parse-long (str/split version-str #"\."))
      (catch Exception _
        nil))))

;; Rule applicability checking
(def ^{:stratum 0} glob-matches?
  "Glob pattern matching for rule path scope. Delegates to
   `ai.miniforge.policy-pack.glob/matches?`, which owns the syntax
   (`*`, `?`, `**`, `**/`, `{a,b}`, `[abc]`) and the one deliberate
   difference from `java.nio.file.PathMatcher`: `**/x` matches a
   root-level `x`.

   Kept as a var here because `interface.registry` and
   `external.matching` reference it by this name."
  glob/matches?)

(defn ^{:stratum 0} decode-signature
  "Base64 pack signature to bytes; nil when the field is not a string or not
   base64. A pack reaching verification has not necessarily been through
   schema validation, so the type check belongs here."
  [sig-str]
  (when (string? sig-str)
    (try
      (.decode (java.util.Base64/getDecoder) ^String sig-str)
      (catch IllegalArgumentException _
        nil))))

(defn ^{:stratum 0} dedupe-by-id
  "Remove duplicate rules, keeping the last occurrence (later pack wins)."
  [rules]
  (vals (reduce (fn [acc rule]
                  (assoc acc (:rule/id rule) rule))
                {}
                rules)))

(defn ^{:stratum 0} artifact-paths
  "The paths an artifact covers: its `:artifact/paths` when it spans several
   files, else its single `:artifact/path`, else `[\"\"]` (no path, which
   matches no path-specific glob)."
  [artifact]
  (or (seq (:artifact/paths artifact))
      [(:artifact/path artifact "")]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} compare-versions
  "Compare two DateVer version strings.
   Returns negative if a < b, 0 if equal, positive if a > b."
  [a b]
  (let [va (or (parse-datever a) [0 0 0])
        vb (or (parse-datever b) [0 0 0])]
    (compare va vb)))

(defn ^{:stratum 1} path-in-scope?
  "Whether `path` is inside a rule's `:rule/applies-to` path scope.

   Scope is `:file-globs` minus `:exclude-globs`. Absent or empty
   `:file-globs` means every path is included, as before. `:exclude-globs`
   is checked in either case and wins — a rule scoped by `alwaysApply`
   alone is still path-tested here, and the carve-out has to reach it.

   This is the ONE place the two-sided rule lives. Both `rule-applies?`
   below and `applicability/rule-applies-to-artifact?` call it, so an
   exclusion cannot be honoured on one path and ignored on the other.

   Arguments:
   - applies-to - A rule's :rule/applies-to map (may be nil)
   - path       - Artifact path, '/'-delimited (nil is treated as \"\")

   Returns:
   - true when the rule's path scope covers `path`"
  [applies-to path]
  (let [{:keys [file-globs exclude-globs]} applies-to
        p (or path "")]
    (and (or (empty? file-globs)
             (boolean (some #(glob-matches? % p) file-globs)))
         (not-any? #(glob-matches? % p) exclude-globs))))

(defn ^{:stratum 1} artifact-matches-globs?
  "True when any of the artifact's paths is in scope: it matches one of
   `file-globs` (any path does when they are empty) and none of
   `exclude-globs`."
  [file-globs exclude-globs artifact]
  (letfn [(matches-any? [globs path] (some #(glob-matches? % path) globs))
          (in-scope? [path]
            (and (or (empty? file-globs) (matches-any? file-globs path))
                 (not (matches-any? exclude-globs path))))]
    (boolean (some in-scope? (artifact-paths artifact)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rule-applies?
  "Check if a rule applies to the given context.

   Context map:
   - :task - Task with :task/intent containing :intent/type
   - :artifact - Artifact with :artifact/path (or :artifact/paths when it
     spans several files), :artifact/type
   - :repo - Repository with :repo/type
   - :phase - Current workflow phase keyword"
  [rule context]
  (let [{:keys [task-types file-globs exclude-globs repo-types phases]}
        (:rule/applies-to rule)]
    (and
     ;; Task type filter
     (or (nil? task-types)
         (empty? task-types)
         (contains? task-types (get-in context [:task :task/intent :intent/type])))

     ;; File glob filter
     (artifact-matches-globs? file-globs exclude-globs (:artifact context))

     ;; Repo type filter
     (or (nil? repo-types)
         (empty? repo-types)
         (contains? repo-types (get-in context [:repo :repo/type])))

     ;; Phase filter
     (or (nil? phases)
         (empty? phases)
         (contains? phases (:phase context))))))

(defn ^{:stratum 2} latest-version
  "Get the latest version from a collection of version strings."
  [versions]
  (when (seq versions)
    (first (sort-by identity (comparator #(pos? (compare-versions %1 %2))) versions))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Version comparison
  (compare-versions "2026.01.22" "2026.01.15")
  ;; => 7 (positive, first is later)

  (latest-version ["2025.12.01" "2026.01.22" "2026.01.15"])
  ;; => "2026.01.22"

  ;; Glob matching
  (glob-matches? "**/*.tf" "modules/vpc/main.tf")
  ;; => true

  (glob-matches? "*.tf" "main.tf")
  ;; => true

  (glob-matches? "*.tf" "modules/main.tf")
  ;; => false

  :leave-this-here)
