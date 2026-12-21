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
(ns ai.miniforge.lsp-mcp-bridge.config-io
  "A client config file's text, read and replaced through its symlink chain:
   the read and the atomic write resolve the same target."
  (:require
   [ai.miniforge.lsp-mcp-bridge.messages :as messages]
   [babashka.fs :as fs])
  (:import
   (java.nio.file CopyOption Files StandardCopyOption)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private max-symlink-hops
  "Bound on following a chain of config symlinks, so a link cycle fails
   instead of looping."
  40)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish-target
  "The file a write to path replaces: path itself, or, when it is a symlink,
   the file the link chain points to. A dangling link resolves to its
   missing target so the link is kept and the target gets created."
  [path]
  (loop [current (fs/absolutize path)
         hops    0]
    (cond
      (not (fs/sym-link? current))
      current

      (>= hops max-symlink-hops)
      (throw (ex-info (messages/t :config/symlink-loop {:path (str path)})
                      {:path (str path)}))

      :else
      (recur (fs/absolutize (fs/path (fs/parent current) (fs/read-link current)))
             (inc hops)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-config-text
  "The text of a config file, following symlinks exactly as
   write-file-atomically! does. nil only when the file does not exist; any
   other failure (a symlink loop included) throws, so a caller that merges
   into the config never rewrites one it could not read."
  [path]
  (try (Files/readString (publish-target path))
       (catch java.nio.file.NoSuchFileException _ nil)
       (catch Exception e
         (throw (ex-info (messages/t :config/unreadable {:path (str path)})
                         {:path (str path)} e)))))

(defn ^{:stratum 2} write-file-atomically!
  "Write content to path via a unique sibling temp file and an atomic move, so
   a crash mid-write cannot truncate a user config and concurrent setup runs
   never share a temp file. A symlinked config is written through to its
   target (the link survives), and an existing config keeps its permissions:
   the temp file is owner-only on creation and takes the target's mode
   before any content lands in it."
  [path content]
  (let [target (publish-target path)
        _      (fs/create-dirs (fs/parent target))
        tmp    (fs/create-temp-file {:dir (fs/parent target) :prefix ".mf-config-" :suffix ".tmp"})]
    (try
      (when (and (fs/exists? target) (not (fs/windows?)))
        (fs/set-posix-file-permissions tmp (fs/posix-file-permissions target)))
      (spit (str tmp) content)
      (Files/move tmp target
                  (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE
                                          StandardCopyOption/REPLACE_EXISTING]))
      (finally
        (fs/delete-if-exists tmp)))))
