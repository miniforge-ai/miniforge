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

(defn- ^{:stratum 0} matches-disk?
  "True when a persisted `[path content]` entry is the file on disk: the
   path resolves under source-root to a readable file whose bytes are
   `content` in UTF-8. Reads at most one byte more than `content`, so a
   large file costs the load no more than its cached body."
  [[path content]]
  (boolean
   (when-let [resolved (and (string? content) (state/resolve-source-path path))]
     (let [f    (io/file resolved)
           body (.getBytes ^String content "UTF-8")]
       (and (.isFile f) (.canRead f)
            (java.util.Arrays/equals
             body
             ^bytes (with-open [^java.io.InputStream in (io/input-stream f)]
                      (.readNBytes in (int (inc (alength body)))))))))))

(defn ^{:stratum 0} within-write-root?
  "True when the resolved target canonicalizes to a path inside write-root.
   Blocks absolute paths and `..` traversal that would let an MCP client
   overwrite files outside the worktree."
  [target]
  ;; `target` is already resolved; make it absolute so it is not joined to
  ;; write-root a second time.
  (some? (state/confined-path (state/write-root) (.getAbsolutePath (io/file target)))))

(defn ^{:stratum 0} hard-linked?
  "True when the file `target` has other hard links. A write changes the file
   under those names too: one can lie outside the worktree, and one inside keeps
   its old text in the cache. False where the file system does not count links."
  [target]
  (let [path (.toPath (io/file target))]
    (and (.isFile (io/file target))
         (contains? (set (.supportedFileAttributeViews (.getFileSystem path))) "unix")
         (< 1 (java.nio.file.Files/getAttribute path "unix:nlink" (make-array java.nio.file.LinkOption 0))))))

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

(defn ^{:stratum 1} write-through!
  "Write `content` to `target`, the file `path` names in the worktree, and
   cache it under `path` and under every cached name that leads to that file
   there: another spelling, or a symlink, would otherwise keep the old text.
   The entries carry the new file's mtime, so `cache-stale?` trusts them over
   an older or absent source-root copy."
  [path target content]
  (io/make-parents target)
  (spit target content)
  (let [canonical #(.getCanonicalPath (io/file %))
        written?  #(= (canonical target) (canonical (resolve-write-path %)))
        names     (cons path (filter written? (keys (state/cached-files))))
        mtime     (.lastModified (io/file target))]
    (swap! state/cache-state #(-> %
                                  (update :files into (map vector names (repeat content)))
                                  (update :mtimes into (map vector names (repeat mtime)))))))

(defn ^{:stratum 1} load-cache!
  "Load the context cache from two sources (freshest wins):

   1. the cross-phase PERSISTENT cache at <source-root>/.miniforge/
      context-cache.edn — reads accumulated by earlier phases. An entry is
      kept only when it matches the file on disk at load (`matches-disk?`),
      so a body an earlier phase cut short, a file changed since, and a
      path with no file are read from disk instead.
   2. this phase's PRE-POPULATED cache at <artifact-dir>/context-cache.edn —
      the orchestrator's curated, just-read file set. Merged ON TOP (wins).

   An inherited entry keeps the mtime its file had before the check read
   it, and a seeded entry the mtime its file has at load. A change on disk
   after that is newer, so it is detected as stale and re-read on access.

   Entries whose path lands outside source-root are dropped: a cache
   persisted before reads were confined can still hold them, and a fresh
   cached entry is served without touching the disk."
  ([artifact-dir] (load-cache! artifact-dir nil))
  ([artifact-dir source-root]
   (swap! state/cache-state assoc :source-root source-root :artifact-dir artifact-dir)
   (try
     (let [persistent (state/read-cache-edn (state/persistent-cache-path source-root))
           prepop     (state/read-cache-edn (str artifact-dir "/context-cache.edn"))
           checked    (into {}
                            (keep (fn [[path :as entry]]
                                    (let [mtime (file-mtime path)]
                                      (when (and mtime (matches-disk? entry))
                                        [path mtime]))))
                            (get persistent :files {}))
           inherited  (select-keys (get persistent :files {}) (keys checked))
           seeded     (get prepop :files {})
           files      (into {}
                            (filter (comp some? state/resolve-source-path key))
                            (merge inherited seeded))
           mtimes     (reduce-kv (fn [m p _]
                                   (assoc m p (if (contains? seeded p) (file-mtime p) (get checked p))))
                                 {} files)]
       (swap! state/cache-state assoc :files files :mtimes mtimes)
       (when (seq files)
         (binding [*out* *err*]
           (println (msg/t :cache/loaded {:count (count files)})))))
     (catch Exception e
       (binding [*out* *err*]
         (println (msg/t :cache/load-failed {:error (ex-message e)})))))))

(defn ^{:stratum 1} cache-put!
  "Store content in the cache for a path, stamping the file's current mtime so
   `cache-stale?` can later detect on-disk changes (write-invalidation)."
  [path content]
  (swap! state/cache-state #(-> %
                                (assoc-in [:files path] content)
                                (assoc-in [:mtimes path] (file-mtime path)))))

(defn- ^{:stratum 1} cache-stale?
  "True only when the cached entry can be PROVEN out of date: we recorded an
   mtime for it, the file still exists, and it was modified after we cached.
   When there's no recorded mtime or no on-disk file, staleness cannot be
   proven, so the cached content is trusted (preserves orchestrator-seeded /
   pre-pop entries and virtual paths). Every entry cached via `cache-put!`
   carries an mtime, so read-after-write — an agent writing a file it earlier
   read through the cache — is correctly detected and re-read."
  [path]
  (let [cached (get-in @state/cache-state [:mtimes path])
        disk   (file-mtime path)]
    (boolean (and cached disk (> disk cached)))))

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
  (when-let [source-path (state/resolve-source-path path)]
    (let [cached (state/cache-get path)]
      (if (and cached (not (cache-stale? path)))
        (do (state/record-read! path :cache)
            cached)
        (try
          (let [content (slurp source-path)]
            (cache-put! path content)
            (when (nil? cached)
              (state/record-miss! "context_read" {:path path} (text/estimate-tokens content)))
            (state/record-read! path (if cached :refresh :filesystem))
            content)
          (catch Exception _
            (state/record-read! path :absent)
            nil))))))
