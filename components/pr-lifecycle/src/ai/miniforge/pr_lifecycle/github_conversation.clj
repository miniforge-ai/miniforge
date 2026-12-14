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
(ns ai.miniforge.pr-lifecycle.github-conversation
  "High-level reply and review-thread resolution workflows."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.github-conversation-resolution :as resolution]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reply-failure-result
  [pr-number comment-id reply-result logger]
  (when logger
    (log/warn logger :pr-lifecycle :github/reply-failed
              {:message "Failed to post reply to comment"
               :data {:error (:error reply-result) :pr-number pr-number
                      :comment-id comment-id}}))
  (dag/err :reply-failed
           (get-in reply-result [:error :message]
                   "Failed to post reply to comment")
           {:pr-number pr-number :comment-id comment-id
            :cause (:error reply-result)}))

(defn- ^{:stratum 0} continue-after-reply
  [worktree-path pr-number comment-id reply-result auto-resolve logger]
  (when logger
    (log/info logger :pr-lifecycle :github/reply-posted
              {:message "Posted reply to comment"
               :data {:reply-url (:url (:data reply-result))}}))
  (resolution/resolve-after-reply worktree-path pr-number comment-id
                                  reply-result auto-resolve logger))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reply-and-resolve
  "Post `message` as a reply to review comment `comment-id` on PR
   `pr-number`, then resolve its thread unless `:auto-resolve` is false.
   A failed resolution keeps the reply's success."
  [worktree-path pr-number comment-id message logger
   & {:keys [auto-resolve] :or {auto-resolve true}}]
  (let [reply-result (github/reply-to-comment worktree-path pr-number
                                              comment-id message)]
    (if (dag/err? reply-result)
      (reply-failure-result pr-number comment-id reply-result logger)
      (continue-after-reply worktree-path pr-number comment-id reply-result
                            auto-resolve logger))))
