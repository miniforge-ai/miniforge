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
(ns ai.miniforge.pr-lifecycle.pr-text
  "The commit message, title and body of the PR a task opens."
  (:require
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} format-acceptance-criteria
  [criteria]
  (->> criteria
       (map #(messages/t :controller/criterion-line {:criterion %}))
       (str/join "\n")))

(defn ^{:stratum 0} task-id-fragment
  "The first characters of a task's id, for a branch name or a title."
  [task-id]
  (let [task-id-string (str task-id)
        fragment-length (min 8 (count task-id-string))]
    (subs task-id-string 0 fragment-length)))

(defn ^{:stratum 0} commit-message
  "The message of the commit a task's PR opens with."
  [task task-id]
  (let [title (get task :task/title (messages/t :controller/default-commit-title))]
    (messages/t :controller/commit-message
                {:title title
                 :task-id task-id})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} title
  "The title of a task's PR: the task's own, else one with its id."
  [task task-id]
  (get task :task/title
       (messages/t :controller/default-pr-title
                   {:task-fragment (task-id-fragment task-id)})))

(defn ^{:stratum 1} body
  "The body of a task's PR: its description and acceptance criteria."
  [task]
  (let [description (get task :task/description
                         (messages/t :controller/default-task-description))
        criteria (format-acceptance-criteria
                  (get task :task/acceptance-criteria []))]
    (messages/t :controller/pr-body-template
                {:description description
                 :criteria criteria})))
