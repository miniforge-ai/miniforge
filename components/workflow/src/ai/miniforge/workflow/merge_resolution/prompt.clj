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
(ns ai.miniforge.workflow.merge-resolution.prompt
  "Resolution prompt builders (Stage 2C, spec §6.1.3): the task input
   the implementer agent receives from
   `merge-resolution/agent-driven-edit-fn`. Keeping prompt building
   apart from the agent-invocation closure lets a policy pack swap
   catalog templates without touching the invocation wiring.

   Spec §6.1.3 — policy-overridable prompts. The default prompt
   templates live in the workflow message catalog under
   :dag.merge.resolution.prompt/*. A loaded policy pack can substitute
   its own templates through the same plumbing the policy interface
   already uses for other agent prompts — that override happens at the
   messages/t lookup layer, not here."
  (:require
   [ai.miniforge.workflow.messages :as messages]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} format-parent-line
  [parent]
  (messages/t :dag.merge.resolution.prompt/parent-line
              {:task-id    (:task/id parent)
               :commit-sha (:commit-sha parent)}))

(defn- ^{:stratum 0} format-conflict-line
  [conflict]
  (messages/t :dag.merge.resolution.prompt/conflict-line
              {:path   (:path conflict)
               :stages (str/join "/" (:stages conflict))}))

(defn- ^{:stratum 0} read-conflict-file
  "Slurp one conflicted file from `worktree-path`. Returns the
   `{:path :content :truncated?}` map the implementer's
   `format-existing-files` expects, or nil if the file is missing or
   unreadable (skip rather than fail — the agent can still try to
   resolve markers in the files we did manage to read; the curator's
   marker scan on the next iteration is the authoritative gate)."
  [worktree-path conflict]
  (let [rel-path (:path conflict)
        f (io/file worktree-path rel-path)]
    (when (and (.exists f) (.canRead f))
      (try {:path rel-path
            :content (slurp f)
            :truncated? false}
           (catch Exception _ nil)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} build-resolution-prompt
  "Build the resolution-task description from the conflict-input.
   Iteration count and max-iterations let the prompt give the agent
   awareness of its budget. Returns a string suitable for
   `:task/description` on the implementer's task input."
  [conflict-input iteration max-iterations]
  (let [parents (:merge/parents conflict-input)
        conflicts (:merge/conflicts conflict-input)
        strategy (:merge/strategy conflict-input)]
    (str/join "\n\n"
              [(messages/t :dag.merge.resolution.prompt/header
                           {:parent-count (count parents)})
               (messages/t :dag.merge.resolution.prompt/iteration
                           {:iteration (inc iteration)
                            :max-iterations max-iterations})
               (messages/t :dag.merge.resolution.prompt/strategy-line
                           {:strategy strategy})
               (str (messages/t :dag.merge.resolution.prompt/parents-header)
                    "\n"
                    (str/join "\n" (map format-parent-line parents)))
               (str (messages/t :dag.merge.resolution.prompt/conflicts-header)
                    "\n"
                    (str/join "\n" (map format-conflict-line conflicts)))
               (messages/t :dag.merge.resolution.prompt/instructions)])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build-resolution-task
  "Build the task map agent.implementer expects.

   `:task/existing-files` is a vector of `{:path :content :truncated?}`
   maps — the shape the implementer's `format-existing-files` and
   context-cache writer expect. Path-strings would yield nil paths and
   nil contents in the prompt and poison the session context-cache.
   Files that can't be read are skipped (logged would be better but
   the resolution loop owns logging; here we just emit what the agent
   can see)."
  [conflict-input worktree-path iteration max-iterations]
  {:task/description       (build-resolution-prompt conflict-input
                                                    iteration max-iterations)
   :task/type              :merge-resolution
   :task/existing-files    (->> (:merge/conflicts conflict-input)
                                (keep (partial read-conflict-file
                                                worktree-path))
                                vec)
   :task/worktree-path     worktree-path})

;------------------------------------------------------------------------------ Rich Comment
(comment
  (build-resolution-task
   {:merge/parents [{:task/id :a :commit-sha "aaa"}
                    {:task/id :b :commit-sha "bbb"}]
    :merge/strategy :git-merge
    :merge/conflicts [{:path "src/conflict.txt" :stages ["1" "2" "3"]}]}
   "/tmp/some-worktree-with-markers" 0 5)

  :leave-this-here)
