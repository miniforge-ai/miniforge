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
(ns ai.miniforge.agent.implementer.collect
  "Collection of the files an implementer session wrote, and
   re-normalization of a session's result channels."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer.code :as impl-code]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} collect-promoted-artifact
  "Collect code files from the current promoted worktree/container state.
   A capsule session's files are read from the capsule's checkout
   (`artifact-session/capsule-workdir`), not `working-dir`, the host
   worktree a governed run also holds."
  [context session-mode working-dir]
  (let [base-refs (impl-session/base-ref-candidates context)]
    (if (= :capsule session-mode)
      (when-let [exec! (:execution/execute-fn context)]
        (file-artifacts/collect-worktree-files-via-executor
         exec!
         (:execution/executor context)
         (:execution/environment-id context)
         (artifact-session/capsule-workdir context)
         base-refs))
      (file-artifacts/collect-worktree-files working-dir base-refs))))

(defn ^{:stratum 0} session-stop
  "What the context's :execution/session-check-fn returns when called
   after an agent session, before any git command reads the working tree
   the session wrote: nil to go on, anything else, `false` included, to
   stop, so that no such command runs. Nil when the context has no check.
   Callers call it once per session and pass the result on. A session can
   write the repository's git config, and `git status` runs the
   fsmonitor hook and the filters it names."
  [context]
  (when-let [check (:execution/session-check-fn context)]
    (check)))

(defn- ^{:stratum 0} without-session-checkpoint
  "`artifact` without the session's checkpoint file
   (`impl-session/session-checkpoint-path`), which the session writes in
   the working tree before its files are collected; nil when no other
   file remains."
  [artifact]
  (let [files (into [] (remove (comp #{impl-session/session-checkpoint-path} :path))
                    (:code/files artifact))]
    (when (seq files)
      (assoc artifact :code/files files))))

(defn- ^{:stratum 0} collect-written-artifact
  "Collect the files this session wrote, measured against its pre-session
   snapshot, from the capsule's checkout for a capsule session, as in
   `collect-promoted-artifact`."
  [context session-mode working-dir pre-session-snapshot]
  (if (= :capsule session-mode)
    (when-let [exec! (:execution/execute-fn context)]
      (file-artifacts/collect-written-files-via-executor
       pre-session-snapshot
       exec!
       (:execution/executor context)
       (:execution/environment-id context)
       (artifact-session/capsule-workdir context)))
    (file-artifacts/collect-written-files pre-session-snapshot
                                          working-dir)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} collect-session-artifact
  "Collect a file artifact from the promoted or written working tree,
   without the session checkpoint (`without-session-checkpoint`); nil,
   and no git command run, when `stop`, the session's `session-stop`
   result, is not nil.

   The promoted tree holds every change since the task base, earlier
   rounds' included. When the call failed, nothing is collected unless
   this session wrote files itself."
  [context session-mode working-dir pre-session-snapshot stop call-succeeded?]
  (when (nil? stop)
    (let [promoted #(without-session-checkpoint
                     (collect-promoted-artifact context session-mode working-dir))
          written  #(without-session-checkpoint
                     (collect-written-artifact context session-mode working-dir
                                               pre-session-snapshot))]
      (if call-succeeded?
        (or (promoted) (written))
        (when-let [own (written)]
          (or (promoted) own))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize-implementer-result
  "Re-normalize a session's raw channels into the implementer result shape,
   re-collecting the file artifact from what was written this turn. Used by the
   submission-recovery turn (the main turn normalizes inline so it can also
   surface the file artifact for its fallback log). Called only for a
   session the session check let go on. A refused recovery session
   (`artifact-session/session-refused?`) collects no files: the agent CLI
   never ran, so nothing in the working tree is that turn's work."
  [{:keys [llm-result artifact worktree-artifacts pre-session-snapshot session-mode]}
   context working-dir]
  (let [file-artifact (when-not (artifact-session/session-refused? llm-result)
                        (collect-session-artifact context session-mode working-dir
                                                  pre-session-snapshot nil
                                                  (llm/success? llm-result)))]
    (result-boundary/normalize-llm-result
     {:role :implement
      :response llm-result
      :worktree-artifacts worktree-artifacts
      :artifact artifact
      :fallback-artifact file-artifact
      :parse-response impl-code/parse-code-response
      :derive-artifact impl-code/code-from-blocks})))
