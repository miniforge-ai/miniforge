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
(ns ai.miniforge.mcp-context-server.context-cache.read-write
  "Reading and writing through the context cache: write paths and their
   confinement, file mtimes, the staleness check, read-through, and
   loading the cache at startup. `load-cache!` is here rather than in
   `state` because it stamps mtimes through `file-mtime`."
  (:require [ai.miniforge.mcp-context-server.context-cache.state :as state]
            [ai.miniforge.mcp-context-server.context-cache.text :as text]
            [ai.miniforge.mcp-context-server.messages :as msg]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resolve-write-path
  "Resolve a write path against write-root (the worktree)."
  [path]
  (let [f (io/file path)]
    (if (.isAbsolute f)
      (.getPath f)
      (.getPath (io/file (state/write-root) path)))))

(defn- ^{:stratum 0} file-mtime
  "Last-modified epoch-ms of the resolved source file, or nil if absent."
  [path]
  (when-let [resolved (state/resolve-source-path path)]
    (let [f (io/file resolved)]
      (when (.exists f)
        (.lastModified f)))))

(defn ^{:stratum 0} within-write-root?
  "True when the resolved target canonicalizes to a path inside write-root.
   Blocks absolute paths and `..` traversal that would let an MCP client
   overwrite files outside the worktree."
  [target]
  ;; `target` is already resolved; make it absolute so it is not joined to
  ;; write-root a second time.
  (some? (state/confined-path (state/write-root) (.getAbsolutePath (io/file target)))))

(defn ^{:stratum 0} write-through!
  "Write `content` to `target`, the file `path` resolves to in the worktree,
   and cache it under that file's `state/cache-key`. The entry carries the new
   file's mtime, so `cache-stale?` trusts it over an older or absent
   source-root copy."
  [path target content]
  (io/make-parents target)
  (spit target content)
  (let [root (state/write-root)
        key  (state/cache-key root path)]
    (state/record-name! root path)
    (swap! state/cache-state #(-> %
                                  (assoc-in [:files key] content)
                                  (assoc-in [:mtimes key] (.lastModified (io/file target)))))))

(defn ^{:stratum 0} record-names!
  "`state/record-name!` for `path` from both roots: either can have the link."
  [path]
  (run! #(state/record-name! % path) [(state/source-root) (state/write-root)]))

(defn- ^{:stratum 0} still-current
  "The `persisted` entries to keep beside the `preloaded` paths. Not one whose
   path is now a symlink, whose old text would pass for its target's, nor one
   that a preloaded path reaches in the worktree, which would hide newer text."
  [persisted preloaded]
  (let [reached (into #{} (map #(state/cache-key (state/write-root) %)) preloaded)]
    (into {}
          (filter (fn [[path _]] (and (= path (state/source-key path)) (not (reached path)))))
          persisted)))

(defn ^{:stratum 0} cached-key
  "The name to look for `path`'s content under in the cache, or nil for a path
   outside source-root. The worktree's symlinks come first: a file changed
   there is cached under the name they lead to, and source-root may lack the
   link."
  [path]
  (when-let [key (state/source-key path)]
    (let [in-worktree (state/cache-key (state/write-root) path)]
      (if (state/cache-get in-worktree) in-worktree key))))

(defn ^{:stratum 0} utf-8-content
  "The text of file `f`, or nil when its bytes are not UTF-8. Decoding those
   loses them, so text written back would change parts of the file nobody
   edited."
  [f]
  (let [raw     (java.nio.file.Files/readAllBytes (.toPath (io/file f)))
        decoded (String. ^bytes raw "UTF-8")]
    (when (java.util.Arrays/equals ^bytes raw (.getBytes decoded "UTF-8"))
      decoded)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-cache!
  "Load the context cache from two sources (freshest wins):

   1. the cross-phase PERSISTENT cache at <source-root>/.miniforge/
      context-cache.edn — reads accumulated by earlier phases. Its stored
      mtimes are restored, so any file changed since it was persisted is
      detected as stale and re-read on access (no stale cross-phase content).
   2. this phase's PRE-POPULATED cache at <artifact-dir>/context-cache.edn —
      the orchestrator's curated, just-read file set. Merged ON TOP (wins)
      and stamped with current disk mtimes.

   Entries go under their `state/cache-key`. Those whose path lands outside
   source-root are dropped: a cache persisted before reads were confined can
   still hold them, and a fresh cached entry is served without touching the
   disk. A path that is a symlink to its file stays one of the file's names
   (`record-names!`)."
  ([artifact-dir] (load-cache! artifact-dir nil))
  ([artifact-dir source-root]
   (swap! state/cache-state assoc :source-root source-root :artifact-dir artifact-dir)
   (try
     (let [persistent (state/read-cache-edn (state/persistent-cache-path source-root))
           prepop     (state/read-cache-edn (str artifact-dir "/context-cache.edn"))
           preloaded  (get prepop :files {})
           pre-files  (dissoc (update-keys preloaded state/source-key) nil)
           files      (merge (still-current (:files persistent) (keys preloaded)) pre-files)
           ;; persistent entries keep stored mtimes (stale ones re-read);
           ;; pre-pop entries were just read fresh → stamp current mtime.
           pre-mtimes (reduce-kv (fn [m p _] (assoc m p (file-mtime p))) {} pre-files)
           mtimes     (select-keys (merge (get persistent :mtimes {}) pre-mtimes)
                                   (keys files))]
       (swap! state/cache-state assoc :files files :mtimes mtimes :names (set (:names persistent)))
       (run! record-names! (mapcat (comp keys :files) [persistent prepop]))
       (when (seq files)
         (binding [*out* *err*]
           (println (msg/t :cache/loaded {:count (count files)})))))
     (catch Exception e
       (binding [*out* *err*]
         (println (msg/t :cache/load-failed {:error (ex-message e)})))))))

(defn ^{:stratum 1} cache-put!
  "Store content in the cache under `key` (`state/source-key`), stamping the
   file's current mtime so `cache-stale?` can later detect on-disk changes
   (write-invalidation)."
  [key content]
  (swap! state/cache-state #(-> %
                                (assoc-in [:files key] content)
                                (assoc-in [:mtimes key] (file-mtime key)))))

(defn- ^{:stratum 1} cache-stale?
  "True only when the cached entry can be PROVEN out of date: we recorded an
   mtime for it, the file still exists, and it was modified after we cached.
   When there's no recorded mtime or no on-disk file, staleness cannot be
   proven, so the cached content is trusted (preserves orchestrator-seeded /
   pre-pop entries and virtual paths). Every entry cached via `cache-put!`
   carries an mtime, so read-after-write — an agent writing a file it earlier
   read through the cache — is correctly detected and re-read."
  [key]
  (let [cached (get-in @state/cache-state [:mtimes key])
        disk   (file-mtime key)]
    (boolean (and cached disk (> disk cached)))))

(defn ^{:stratum 1} named-files
  "The cached files with their content, once under each name they were reached
   by (`record-names!`), for a glob to match."
  []
  (into (state/cached-files)
        (keep (fn [name]
                (when-let [content (some-> (cached-key name) state/cache-get)]
                  [name content])))
        (:names @state/cache-state)))

;------------------------------------------------------------------------------ Layer 2

;; Read-through cache: resolve content from cache or filesystem
(defn ^{:stratum 2} read-through
  "Resolve file content. Fresh cache hit returns instantly. A miss — or a
   cached entry whose file changed on disk since it was cached — reads from
   disk, re-caches (with the new mtime), and returns the current content.
   Records a miss only on a GENUINE miss (never cached), not on a
   staleness-driven refresh. Returns content string or nil, and nil
   without consulting the cache for a path outside source-root."
  [path]
  (when-let [key (cached-key path)]
    (let [cached (state/cache-get key)]
      (record-names! path)
      (if (and cached (not (cache-stale? key)))
        (do (state/record-read! path :cache)
            cached)
        (try
          (let [content (slurp (state/resolve-source-path key))]
            (cache-put! key content)
            (when (nil? cached)
              (state/record-miss! "context_read" {:path path} (text/estimate-tokens content)))
            (state/record-read! path (if cached :refresh :filesystem))
            content)
          (catch Exception _
            (state/record-read! path :absent)
            nil))))))
