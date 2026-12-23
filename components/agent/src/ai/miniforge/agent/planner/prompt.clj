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
(ns ai.miniforge.agent.planner.prompt
  "The planner's prompt data and the user prompts built from it: the spec
   turn, with existing files inlined or listed, and the submission retry."
  (:require
   [ai.miniforge.agent.prompts :as prompts]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} planner-prompt-data
  "Full prompt data map for the planner agent.
   Exposes knobs like :prompt/max-turns that gate backend-CLI loop length."
  (delay (prompts/load-prompt-data :planner)))

(defn ^{:stratum 0} format-existing-files
  "Format existing file contents for inclusion in the user prompt.

   Arguments:
   - files - Vector of {:path :content :truncated? :lines} maps

   Returns:
   - Formatted markdown string, or nil if no files"
  [files]
  (when (seq files)
    (->> files
         (map (fn [{:keys [path content truncated?]}]
                (str "\n### " path
                     (when truncated? " (truncated)")
                     "\n```\n" content "\n```")))
         (str/join "\n"))))

(def ^{:stratum 0} ^:private render-template
  "Shared `{{key}}` template renderer (single source in the prompts ns)."
  prompts/render-template)

(defn ^{:stratum 0} format-existing-files-manifest
  "Compact manifest of in-scope files for the shed path (N12 §6): paths and
   size only, not bodies. Keeps the planner aware the files exist and tells
   it to fetch them on demand via context_read."
  [files]
  (when (seq files)
    (str "_Bodies omitted to fit the context window — fetch any on demand "
         "with `context_read`:_\n"
         (->> files
              (map (fn [{:keys [path lines content]}]
                     (str "- " path
                          (cond lines   (str " (" lines " lines)")
                                content (str " (" (count content) " chars)")
                                :else   ""))))
              (str/join "\n")))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} format-existing-files-shed
  "Shed-path file list: `:keep-inline?` bodies (the codex pin) stay inlined."
  [files]
  (let [{kept true shed false} (group-by #(boolean (:keep-inline? %)) files)]
    (->> [(format-existing-files kept) (format-existing-files-manifest shed)]
         (remove nil?)
         (str/join "\n\n"))))

(defn- ^{:stratum 1} existing-files-section
  "Build the planner-prompt section that previews existing in-scope files.
   `files-list-fn` renders the file list — full bodies by default, a
   manifest on the shed path. Empty string when no files are present."
  ([existing-files] (existing-files-section existing-files format-existing-files))
  ([existing-files files-list-fn]
   (if (seq existing-files)
     (render-template (get @planner-prompt-data :prompt/existing-files-template)
                      {:files-list (files-list-fn existing-files)})
     "")))

(defn ^{:stratum 1} submission-retry-prompt
  "Build a short, submission-only retry prompt for planner recovery.
   Template lives in resources/prompts/planner.edn
   (:prompt/submission-retry-template)."
  [spec-text prior-content]
  (render-template (get @planner-prompt-data :prompt/submission-retry-template)
                   {:spec-text     spec-text
                    :prior-content prior-content}))

(defn ^{:stratum 1} create-planner-progress-monitor
  "Planner main-turn progress monitor. Thresholds live in
   resources/prompts/planner.edn (:prompt/progress-monitor)."
  []
  (prompts/load-progress-monitor @planner-prompt-data
                                 :prompt/progress-monitor))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build-user-prompt
  "Render the planner user-turn prompt from the spec text and any existing
   in-scope files. `files-list-fn` selects body inlining (default) vs a
   manifest. Template lives in planner.edn (:prompt/user-template)."
  ([spec-text existing-files] (build-user-prompt spec-text existing-files format-existing-files))
  ([spec-text existing-files files-list-fn]
   (render-template (get @planner-prompt-data :prompt/user-template)
                    {:spec-text              spec-text
                     :existing-files-section (existing-files-section existing-files files-list-fn)})))
