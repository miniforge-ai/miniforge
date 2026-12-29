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
(ns ai.miniforge.pr-lifecycle.branch-rebase.remote-address
  "What git runs to reach a remote's address."
  (:require
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} git-transports
  "The schemes that git reaches with programs of its own."
  #{"file" "git" "git+ssh" "http" "https" "ssh" "ssh+git"})

(defn ^{:stratum 0} local-transport
  "\"file\", as git calls the transport, when `address` is of a repository on
   this machine, else nil: a file:// one, or a path, which has no colon
   before its first slash, or on Windows only that of a drive."
  [address]
  (when (re-find (if (fs/windows?) #"^(file://|[^/:]*(/|$)|[A-Za-z]:(?!:|//))" #"^(file://|[^/:]*(/|$))") address)
    "file"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} helper
  "The <name> of the installed program git-remote-<name> that git runs to
   reach an `address` like <name>::x, where the name can be empty, or
   <name>://x, or nil when it uses its own."
  [address]
  (let [[_ transport separator] (re-find #"^((?:[A-Za-z0-9][A-Za-z0-9+.-]*)?):(:|//)" address)]
    (when-not (and (= "//" separator) (git-transports transport))
      transport)))

;------------------------------------------------------------------------------ Rich Comment
(comment (helper "ext::sh -c true"))
