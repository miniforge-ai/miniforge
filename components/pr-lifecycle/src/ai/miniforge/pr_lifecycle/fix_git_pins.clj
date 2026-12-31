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
(ns ai.miniforge.pr-lifecycle.fix-git-pins
  "The global options and environment a fix loop git command runs with
   once its gate passes (`fix-gate`). Each pin overrides a setting the
   config or the environment could give, so the git subcommands the fix
   loop runs start no program the helper check did not judge and reach
   only the transport of the checked address."
  (:require
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pinned-args
  "`fix-stage/fix-git-args`, then: no pager, whatever core.pager and
   pager.<cmd> say; no submodule recursion for any subcommand, push or
   fetch; no automatic gc or maintenance after a write; and no signed
   push, whatever push.gpgSign says, so a push starts no signing program.
   A --signed or --signed=if-asked option on the command line wins over
   push.gpgSign=false, so the caller of the gate's triple adds no signing
   option to its push."
  (into fix-stage/fix-git-args
        ["--no-pager" "-c" "submodule.recurse=false" "-c" "push.recurseSubmodules=no"
         "-c" "fetch.recurseSubmodules=false" "-c" "gc.auto=0" "-c" "maintenance.auto=false"
         "-c" "push.gpgSign=false"]))

(def ^{:stratum 0} program-env
  "The variables that replace a program core.askPass, core.editor,
   sequence.editor or the pager settings name, each of which git reads
   before that config: no askpass program, `:` as both editors and cat as
   the pager. No lazy fetch of an object a partial clone lacks, and no
   terminal prompt."
  {"GIT_ASKPASS" "" "GIT_EDITOR" ":" "GIT_SEQUENCE_EDITOR" ":" "GIT_PAGER" "cat"
   "GIT_NO_LAZY_FETCH" "1" "GIT_TERMINAL_PROMPT" "0"})

(defn ^{:stratum 0} shell-word
  "`s` as one word for the shell that runs GIT_SSH_COMMAND."
  [s]
  (str "'" (str/replace s "'" "'\\''") "'"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pinned-env
  "The pinned variables for a command whose address uses transport
   `scheme` (\"https\", \"ssh\" or \"file\"), or reaches no repository
   when `scheme` is nil: `release/pinned-object-env`, `program-env`, and
   GIT_ALLOW_PROTOCOL set to `scheme` alone, or to nothing, which git
   reads as every transport refused, config's protocol.*.allow included.
   For ssh, also GIT_SSH_COMMAND, the program `ssh-path` with no ssh
   config file and no prompt, and GIT_SSH_VARIANT=ssh, which git reads
   before ssh.variant."
  [scheme ssh-path]
  (cond-> (merge release/pinned-object-env program-env {"GIT_ALLOW_PROTOCOL" (str scheme)})
    (= "ssh" scheme) (assoc "GIT_SSH_COMMAND" (str (shell-word ssh-path) " -F /dev/null -o BatchMode=yes")
                            "GIT_SSH_VARIANT" "ssh")))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (pinned-env "ssh" "/usr/bin/ssh")
  :leave-this-here)
