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
(ns ai.miniforge.agent.implementer.budget
  "Fits the implementer's user prompt into the model's context window
   (N12 §5), shedding the inlined bodies of existing files to a manifest
   when needed, and the error for a prompt that does not fit even then."
  (:require
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.implementer.prompt :as impl-prompt]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assemble-with-shed
  "`context-budget/assemble-within-budget` for the implementer's prompt,
   with implementer.edn's reserve and inline cap, where `format-shed`
   renders the shed path's existing-files section and `shed-count` is the
   number of bodies it leaves out."
  [task-text input effective-system model format-shed shed-count]
  (context-budget/assemble-within-budget
   {:effective-system    effective-system
    :model               model
    :reserve             (:reserve impl-prompt/implementer-window)
    :max-inline-fraction (:max-inline-fraction impl-prompt/implementer-window)
    :build-full          #(impl-prompt/build-user-prompt task-text input)
    :build-shed          #(impl-prompt/build-user-prompt task-text input format-shed)
    :shed-count          shed-count}))

(defn ^{:stratum 0} overflow-error
  "The error for a prompt `budget` found over the window even after any
   shed, returned before any request is sent (N12 §5.4). It carries
   :context-overflow with the estimate and the window, and
   :implementer/wrote-nothing?, so the phase's curator does not promote
   the task's tree, which holds only earlier rounds' files. Its message
   says whether bodies were shed, were not shed though there were files
   (which happens only when the backend has no context tools), or there
   were none."
  [budget]
  (response/error
   (msg/t (cond (:shed? budget)                   :implementer/context-overflow-after-shed
                (pos? (get budget :file-count 0)) :implementer/context-overflow-unshed
                :else                             :implementer/context-overflow-nothing-to-shed))
   {:data {:context-overflow true
           :estimated-tokens (:est-final budget)
           :context-window (:window budget)
           :implementer/wrote-nothing? true}}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} assemble-within-budget
  "Assemble the implementer's user prompt for `task-text` and `input`
   within `model`'s context window. When the prompt reaches the inline cap
   or overflows the window, the existing files' bodies shed to a manifest,
   which the session's context cache serves through `context_read`.
   `:keep-inline?` bodies (the codex pin) stay inlined unless the prompt
   still overflows with them, as the planner's do.

   When `context-tools?` is false the model cannot fetch a shed body, so
   nothing sheds: the full prompt goes when it fits the window, and one
   past it is over. Returns `context-budget/assemble-within-budget`'s map;
   its :file-count is the number of existing files."
  [task-text input effective-system model context-tools?]
  (let [files    (:task/existing-files input)
        total    (count files)
        kept     (count (filter :keep-inline? files))
        assemble (partial assemble-with-shed task-text input effective-system model)
        r        (assemble impl-prompt/format-existing-files-shed
                           (if context-tools? (- total kept) 0))]
    (if (and context-tools? (pos? kept) (:over-after-shed? r))
      (assemble impl-prompt/format-existing-files-manifest total)
      (assoc r :file-count total))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (assemble-within-budget "Add a login form" {:task/existing-files []} "system" "codellama-34b" true)
  :leave-this-here)
