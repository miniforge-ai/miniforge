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
(ns ai.miniforge.dag-executor.capsule-paths
  "Fixed paths inside every task capsule, the same for each executor.

   The session mount holds the files that configure an agent CLI's session
   (its MCP config, its hook settings). The executor writes them; in the
   capsule the mount is read-only, so the agent cannot change its own
   policy. HOME is a writable scratch directory, as /tmp is: the capsule's
   root filesystem is read-only.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} session-mount
  "Where the session files are mounted, read-only, in a capsule."
  "/run/miniforge-session")

(def ^{:stratum 0} home
  "The capsule user's HOME: writable scratch space."
  "/home/agent")

(def ^{:stratum 0} session-id-pattern
  "A session id: the name of its directory under `session-mount`."
  #"[A-Za-z0-9][A-Za-z0-9-]{0,63}")

(def ^{:stratum 0} file-name-pattern
  "A session file's name: a plain name in its session's directory."
  #"[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invalid-names
  "The session id and file names in `files` that are not plain names, or
   nil when there are none."
  [session-id files]
  (seq (concat (when-not (and (string? session-id) (re-matches session-id-pattern session-id))
                 [session-id])
               (remove #(and (string? %) (re-matches file-name-pattern %)) (keys files)))))

(defn ^{:stratum 1} session-dir
  "The capsule path of `session-id`'s directory."
  [session-id]
  (str session-mount "/" session-id))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (invalid-names "s-1" {"mcp-config.json" "{}" "../x" ""})
  :leave-this-here)
