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
            [ai.miniforge.context-pack.interface :as context-pack]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase-software-factory.capsule-reads-config :as capsule-reads]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [clojure.string :as str])
  (:import [java.nio.charset StandardCharsets]))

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

(defn ^{:stratum 0} max-bytes-per-file
  "The most bytes `load-files-in-scope` reads of one file unless told
   otherwise: the implement phase's context-pack budget in characters
   (`context-pack/phase-budget` times `context-pack/chars-per-token`) over
   the most files read (`phase/file-context-limits`), so the files read
   together fit that budget. Today that is 100000 × 4 ÷ 25 = 16000 bytes;
   a change to the budget or to the file count moves it."
  []
  (quot (* (context-pack/phase-budget :implement) context-pack/chars-per-token)
        (:max-files phase/file-context-limits)))

(defn ^{:stratum 0} read-file-head
  "At most `max-bytes` plus one byte of `path` in the `capsule` checkout,
   or nil when it is not a regular file that resolves inside the checkout
   (a link is followed only inside it) or cannot be read there
   (`gate/capsule-file-head`). The byte past the cap tells a file that must
   be cut from one that fits."
  [{:keys [execute-fn executor env-id workdir]} path max-bytes]
  (gate/capsule-file-head {:execution/execute-fn      execute-fn
                           :execution/executor        executor
                           :execution/environment-id  env-id
                           :execution/capsule-workdir workdir}
                          path max-bytes))

(defn- ^{:stratum 0} byte-count
  "The number of bytes `text` takes in UTF-8."
  [^String text]
  (alength (.getBytes text StandardCharsets/UTF_8)))

(defn- ^{:stratum 0} quoted-paths
  "`paths` as a message names them: each printed, comma-separated."
  [paths]
  (str/join ", " (map pr-str paths)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-files-in-scope
  "`phase/load-files-in-scope` for a governed run: `files-in-scope` read
   from the `capsule` checkout with `read-file-head`, under the same `opts`
   limits. A path that does not resolve to a regular file inside the
   checkout is left out, as the host loader leaves out a missing one. Each
   file is read and kept to at most `max-bytes-per-file` bytes, or opts'
   :max-bytes-per-file, so a large file never reaches the host whole; a
   file cut is :truncated?."
  [capsule files-in-scope opts]
  (let [opts (merge {:max-bytes-per-file (max-bytes-per-file)} opts)]
    (phase/load-files-with #(read-file-head capsule % (:max-bytes-per-file opts)) files-in-scope opts)))

(defn ^{:stratum 1} rehydrate-files
  "`agent/rehydrate-files` for a governed run: the `:code/files` entries for
   `paths`, read from the `capsule` checkout with `read-file-head`, each
   with its action from `actions` (parallel to `paths`, default :modify). A
   deletion carries empty content and is not read. A file is read whole or
   the change is refused: an :unavailable anomaly, naming the paths under
   :paths, when `read-file-head` cannot read one, and an :exhausted anomaly,
   naming them under :paths and the cap under :max-bytes, when one is
   larger than capsule-reads.edn's :capsule/max-file-bytes. The cap keeps a
   large file planted in the capsule from reaching the host whole. A phase
   that judged or released the rest, or part of a file, would pass a change
   it has not seen whole."
  [capsule paths actions]
  (let [max-bytes      (:capsule/max-file-bytes capsule-reads/reads)
        action-by-path (zipmap paths (or actions (repeat :modify)))
        entries        (mapv (fn [path]
                               (let [action (get action-by-path path :modify)]
                                 {:path    path
                                  :content (if (= :delete action) "" (read-file-head capsule path max-bytes))
                                  :action  action}))
                             paths)
        unread         (into [] (comp (remove :content) (map :path)) entries)
        over-cap       (into [] (comp (filter #(some->> (:content %) byte-count (< max-bytes))) (map :path)) entries)]
    (cond
      (seq unread)
      (anomaly/anomaly :unavailable
                       (messages/t :capsule/unreadable-files {:paths (quoted-paths unread)})
                       {:paths unread})

      (seq over-cap)
      (anomaly/anomaly :exhausted
                       (messages/t :capsule/files-over-cap {:paths (quoted-paths over-cap) :max-bytes max-bytes})
                       {:paths over-cap :max-bytes max-bytes})

      :else entries)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (read-file-head {:execute-fn (fn [& _] {:ok? true :data {:exit-code 0 :stdout "x"}})} "src/a.clj" 10)
  :leave-this-here)
