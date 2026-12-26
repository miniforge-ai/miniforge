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
(ns ai.miniforge.mcp-context-server.context-cache.state
  "Context cache state: the cache atom, the source and write roots, path
   confinement, recording and flushing misses, reads and answers, and
   reading and saving the cross-phase cache file."
  (:require [ai.miniforge.mcp-context-server.messages :as msg]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.nio.file CopyOption Files StandardCopyOption)))

;------------------------------------------------------------------------------ Layer 0

;; Stateful cache operations
;; Cache atom holding :files (`cache-key` → content), :mtimes (`cache-key` →
;; epoch-ms of the file when its content was cached, for write-invalidation),
;; :names (paths that reach a file through a symlink, see `record-name!`), :misses
;; (recorded cache misses), and :reads (every context_read resolution, hit or
;; miss — the recorded-flows half of the Codex SPEC §7.4 blackboard contract:
;; whether an agent consulted a pinned artifact must be an answerable
;; question).
(defonce ^{:stratum 0} cache-state
  (atom {:files {} :mtimes {} :names #{} :misses [] :reads [] :answers []
         :source-root nil :artifact-dir nil :workdir nil}))

(def ^{:stratum 0} ^:private persistent-cache-relpath ".miniforge/context-cache.edn")

(defn- ^{:stratum 0} from-root
  "The file `path` names: `path` itself when absolute, else beneath `root`."
  ^java.io.File [root path]
  (let [f (io/file path)]
    (if (.isAbsolute f) f (io/file root path))))

(defn- ^{:stratum 0} linked-entry
  "The first entry on the way from `root` down to `relpath` (`root` itself
   excluded) that is a symbolic link, or nil."
  [root relpath]
  (->> (str/split relpath #"/")
       (reductions io/file (io/file root))
       rest
       (some (fn [^java.io.File entry]
               (when (Files/isSymbolicLink (.toPath entry)) entry)))))

(defn- ^{:stratum 0} write-edn-atomically!
  "Write `data` as EDN to `path` via a sibling temp file and an atomic rename,
   so a crash or concurrent phase server never leaves a truncated cache file.
   The temp file is removed if the write or rename fails."
  [path data]
  (let [target (io/file path)
        tmp    (io/file (.getParentFile target) (str (.getName target) "." (random-uuid) ".tmp"))]
    (io/make-parents target)
    (try
      (spit tmp (pr-str data))
      (Files/move (.toPath tmp) (.toPath target)
                  (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE
                                          StandardCopyOption/REPLACE_EXISTING]))
      (finally (io/delete-file tmp true)))))

(defn ^{:stratum 0} read-cache-edn
  "Read {:files .. :mtimes ..} from an EDN cache file, or nil on missing/bad."
  [path]
  (let [f (and path (io/file path))]
    (when (and f (.exists f))
      (try (edn/read-string (slurp f))
           (catch Exception _ nil)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confined-path
  "Resolve `path` against `root` (an absolute path is taken as is) and
   return it when it canonicalizes to `root` or somewhere beneath it, else
   nil. Canonicalizing resolves `..` and symlinks, so neither steps out."
  [root path]
  (when path
    (let [resolved (from-root root path)
          root-c   (.getCanonicalPath (io/file root))
          target-c (.getCanonicalPath resolved)]
      (when (or (= target-c root-c)
                (str/starts-with? target-c (str root-c java.io.File/separator)))
        (.getPath resolved)))))

(defn ^{:stratum 1} cache-key
  "The cache's name for the file `path` names from `root`: its path beneath
   `root` with `.`, `..` and symlinks resolved, and `/` between the parts.
   All spellings of a file have this one name, so a write under one of them
   replaces what a read under another cached."
  [root path]
  (let [canonical #(.toPath (.getCanonicalFile ^java.io.File %))]
    (str/join "/" (.relativize (canonical (io/file root)) (canonical (from-root root path))))))

(defn ^{:stratum 1} reset-state!
  "Reset cache state. Intended for test isolation."
  []
  (reset! cache-state {:files {} :mtimes {} :names #{} :misses [] :reads [] :answers []
                       :source-root nil :artifact-dir nil :workdir nil}))

(defn ^{:stratum 1} set-workdir!
  "Set the write target for context_write and context_edit — the agent's
   worktree, distinct from `:source-root` (the read reference). Reads resolve
   against source-root; writes land in the worktree where the run collects the
   diff. Agent-agnostic: every backend's context server is launched with the
   same command, so this applies to Claude/Codex/Cursor alike."
  [workdir]
  (swap! cache-state assoc :workdir workdir))

(defn ^{:stratum 1} source-root
  []
  (or (:source-root @cache-state) "."))

(defn ^{:stratum 1} persistent-cache-path
  "Worktree-resident cross-phase cache file, or nil when there's no
   source-root. Under .miniforge/ (gitignored) so it rides workspace
   persistence into containers across phases. Also nil, and logged, when
   the file or its directory is a symbolic link: a repository can commit
   one, and it can lead out of the worktree."
  [source-root]
  (when-not (str/blank? source-root)
    (if-let [link (linked-entry source-root persistent-cache-relpath)]
      (binding [*out* *err*]
        (println (msg/t :cache/linked {:path (str link)})))
      (str source-root "/" persistent-cache-relpath))))

(defn ^{:stratum 1} flush-misses!
  "Write accumulated cache misses to context-misses.edn in artifact-dir."
  [artifact-dir]
  (let [misses (:misses @cache-state)]
    (when (seq misses)
      (let [path (str artifact-dir "/context-misses.edn")]
        (spit path (pr-str misses))
        (binding [*out* *err*]
          (println (msg/t :cache/misses-written {:count (count misses) :path path})))))))

(defn ^{:stratum 1} flush-reads!
  "Write every recorded context_read resolution to context-reads.edn in
   artifact-dir — the recorded flows a §7.4.3 gate condition reads."
  [artifact-dir]
  (let [reads (:reads @cache-state)]
    (when (seq reads)
      (spit (str artifact-dir "/context-reads.edn") (pr-str reads)))))

(defn ^{:stratum 1} flush-answers!
  "Write every recorded answer_peg call to answers.edn in artifact-dir —
   the explicit half of the Codex §7.7 answer channel (§7.7.2). Same
   contract as flush-reads!: no answers, no file."
  [artifact-dir]
  (let [answers (:answers @cache-state)]
    (when (seq answers)
      (spit (str artifact-dir "/answers.edn") (pr-str answers)))))

(defn ^{:stratum 1} record-miss!
  "Record a cache miss for meta-loop learning."
  [tool-name params tokens]
  (swap! cache-state update :misses conj
         (merge {:tool tool-name
                 :tokens tokens
                 :timestamp (str (java.time.Instant/now))}
                params)))

(defn ^{:stratum 1} record-read!
  "Record every context_read resolution — hit AND miss. `source` is
   :cache | :filesystem | :refresh | :absent. Misses track what the
   pre-load lacked; reads answer the different question of what the agent
   actually consulted (Codex SPEC §7.4.2)."
  [path source]
  (swap! cache-state update :reads conj
         {:path path
          :source source
          :timestamp (str (java.time.Instant/now))}))

(defn ^{:stratum 1} record-answer!
  "Record one answer_peg call (Codex SPEC §7.7.2). Appended verbatim:
   whether the peg id and answer string match a presented peg is the
   telemetry reader's judgment, not the recorder's — a mis-keyed answer
   is itself data about the channel."
  [peg-id answer basis]
  (swap! cache-state update :answers conj
         (cond-> {:peg-id peg-id
                  :answer answer
                  :timestamp (str (java.time.Instant/now))}
           (some? basis) (assoc :basis basis))))

(defn ^{:stratum 1} cache-get
  "Get the content cached under `key` (`cache-key`), or nil if not cached."
  [key]
  (get-in @cache-state [:files key]))

(defn ^{:stratum 1} cached-files
  "Return the current files map from the cache."
  []
  (:files @cache-state))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write-root
  "Root for context_write and context_edit: the worktree (`:workdir`) when set,
   else source-root."
  []
  (or (:workdir @cache-state) (source-root)))

(defn ^{:stratum 2} resolve-source-path
  "Resolve a read path against source-root, or nil when it would land
   outside it (an absolute path elsewhere, `..`, a symlink out). Reads are
   served to the LLM provider and cached to disk, so they stay inside the
   repository the agent works on."
  [path]
  (confined-path (source-root) path))

(defn ^{:stratum 2} source-key
  "The cache's name for a path the agent reads, or nil when the path would
   land outside source-root (`resolve-source-path`)."
  [path]
  (let [root (source-root)]
    (when (confined-path root path)
      (cache-key root path))))

(defn ^{:stratum 2} record-name!
  "Remember `path`, as named from `root`, when it reaches its file through a
   symlink: the file's `cache-key` is another name, and a glob can match either.
   `.`, `..` and an absolute path are taken out, so they make no name of their
   own."
  [root path]
  (let [lexical #(.normalize (.toAbsolutePath (.toPath ^java.io.File %)))
        name    (str/join "/" (.relativize (lexical (io/file root)) (lexical (from-root root path))))]
    (when-not (or (= name (cache-key root path)) (str/starts-with? name "../"))
      (swap! cache-state update :names conj name))))

(defn ^{:stratum 2} save-cache!
  "Persist the accumulated in-memory cache (pre-populated + read-through
   additions, with mtimes and names) to the worktree-resident cross-phase cache file so
   the NEXT phase's server loads it. No-ops without a source-root, through
   a link (`persistent-cache-path`) or when nothing is cached. Best-effort:
   a write failure is logged, not thrown."
  []
  (let [{:keys [source-root files mtimes names]} @cache-state]
    (when-let [path (and (seq files) (persistent-cache-path source-root))]
      (try
        (write-edn-atomically! path {:files files :mtimes mtimes :names names})
        (binding [*out* *err*]
          (println (msg/t :cache/saved {:count (count files) :path path})))
        (catch Exception e
          (binding [*out* *err*]
            (println (msg/t :cache/save-failed {:error (ex-message e)}))))))))
