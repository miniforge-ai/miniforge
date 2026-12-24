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
(ns ai.miniforge.phase-software-factory.capsule-checkout
  "A governed run's capsule checkout as the phases read it. The agent CLI
   edits only the capsule's checkout (N11 §6.1), and nothing copies it
   back to the host worktree, so a phase that read implement's files from
   the host would read the base, without the files the agent created."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} capsule-target
  "The capsule a governed run executes in, as {:execute-fn :executor
   :env-id :workdir}, or nil for a host run. `:workdir` is the capsule's own
   checkout (`:execution/capsule-workdir`): the host worktree path
   `worktree-path` does not exist inside the capsule."
  [ctx worktree-path]
  (let [execute-fn (get ctx :execution/execute-fn)
        executor   (get ctx :execution/executor)
        env-id     (get ctx :execution/environment-id)]
    (when (and (= :governed (get ctx :execution/mode)) execute-fn executor env-id)
      {:execute-fn execute-fn
       :executor   executor
       :env-id     env-id
       ;; The runner sets the key on every run, nil without a capsule
       ;; checkout, so a get default would never apply.
       :workdir    (or (get ctx :execution/capsule-workdir) worktree-path)})))

(defn ^{:stratum 0} read-file
  "`path`'s content in the `capsule` checkout, or nil when it is not a
   regular file that resolves inside the checkout (a link is followed only
   inside it, as the host reader `agent/rehydrate-files` follows none that
   leaves the worktree) or cannot be read there. `gate/capsule-file-text`
   reads it: the policy-pack gates read implement's files with it too."
  [{:keys [execute-fn executor env-id workdir]} path]
  (gate/capsule-file-text {:execution/execute-fn      execute-fn
                           :execution/executor        executor
                           :execution/environment-id  env-id
                           :execution/capsule-workdir workdir}
                          path))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} rehydrate-files
  "`agent/rehydrate-files` for a governed run: the `:code/files` entries for
   `paths`, read from the `capsule` checkout, each with its action from
   `actions` (parallel to `paths`, default :modify). A deletion carries
   empty content. An :unavailable anomaly, naming the paths under :paths,
   when `read-file` cannot read any other path: a phase that judged or
   released the rest would pass a change it has not seen whole."
  [capsule paths actions]
  (let [action-by-path (zipmap paths (or actions (repeat :modify)))
        entries        (mapv (fn [path]
                               (let [action (get action-by-path path :modify)]
                                 {:path    path
                                  :content (if (= :delete action) "" (read-file capsule path))
                                  :action  action}))
                             paths)
        unread         (into [] (comp (remove :content) (map :path)) entries)]
    (if (seq unread)
      (anomaly/anomaly :unavailable
                       (messages/t :capsule/unreadable-files {:paths (str/join ", " (map pr-str unread))})
                       {:paths unread})
      entries)))

(defn ^{:stratum 1} load-files-in-scope
  "`phase/load-files-in-scope` for a governed run: `files-in-scope` read
   from the `capsule` checkout with `read-file`, under the same `opts`
   limits. A path that does not resolve to a regular file inside the
   checkout is left out, as the host loader leaves out a missing one."
  [capsule files-in-scope opts]
  (phase/load-files-with #(read-file capsule %) files-in-scope opts))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (read-file {:execute-fn (fn [& _] {:ok? true :data {:exit-code 0 :stdout "x"}})} "src/a.clj")
  :leave-this-here)
