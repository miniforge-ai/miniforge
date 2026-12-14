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
(ns ai.miniforge.agent.gate-findings
  "Gate denials and warnings as prompt text, one entry per finding with its
   files, matching lines and failing tests. The implementer and reviewer
   prompts both render gate results through here."
  (:require
   [ai.miniforge.repo-index.interface :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} finding->text
  "One gate finding as a `- [gate] message` line, followed by its files,
   matching lines and failing tests on indented lines."
  [gate finding]
  ;; The file list and matching lines ride structurally, not only inside
  ;; :message: when a catalog entry was missing, :message was the bare word
  ;; "stale" and five trap-bench reps never saw the file they had to fix.
  ;; `or`, not destructuring `:or`: an entry built from a gate result with
  ;; no :gate holds :gate nil, which `:or` does not replace.
  (str "- [" (name (or gate :unknown)) "] "
       (or (:message finding) (pr-str finding))
       (when-let [files (seq (:files finding))]
         (str "\n  " (messages/t :prompt/gate-failure-files)
              " " (str/join ", " files)))
       (str/join ""
                 (for [{:keys [file line text]} (:hits finding)]
                   (str "\n  - " file ":" line ": " text)))
       ;; :tests-pass carries verify's failing tests here so the denial
       ;; names what to fix, not only how many.
       (str/join ""
                 (for [{:keys [test location]} (:failures finding)]
                   (str "\n  - " test
                        (when location (str " (" location ")")))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} results->text
  "Each error and each warning of every `{:gate :errors}` or
   `{:gate :warnings}` entry as `finding->text`, one per line. Empty when
   there are none."
  [gate-results]
  (str/join "\n"
            (for [{:keys [gate errors warnings]} gate-results
                  finding (concat errors warnings)]
              (finding->text gate finding))))
