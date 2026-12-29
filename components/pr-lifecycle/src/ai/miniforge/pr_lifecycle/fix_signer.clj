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
(ns ai.miniforge.pr-lifecycle.fix-signer
  "The signing program a :local fix loop git command runs. With no
   program key set for the signing format, git runs the format's program
   by its bare name, found on git's exec path and then PATH. `pins` finds
   that file as git does (`fix-helper-paths/program-path`) and gives the
   options that make git run it and no other. Reads the file system and
   runs no program."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} formats
  "Each signing format git knows: the config keys that name its program,
   and the program git runs by name when none is set."
  {"openpgp" {:keys #{"gpg.program" "gpg.openpgp.program"} :program "gpg"}
   "x509"    {:keys #{"gpg.x509.program"} :program "gpgsm"}
   "ssh"     {:keys #{"gpg.ssh.program"} :program "ssh-keygen"}})

(defn ^{:stratum 0} signing-format
  "The last gpg.format value of `listing` (`fix-helpers/parse-listing`),
   as git reads it, or openpgp when none is set."
  [listing]
  (or (:value (last (filter #(= "gpg.format" (:key %)) listing))) "openpgp"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pins
  "dag/ok of the global options for a :local command whose config is
   `listing`, judged in path context `ctx` (`fix-helper-paths/context`):
   gpg.format as the listing gives it and, when no key naming the
   format's program is set, that program's key set to the file
   `program-path` finds, or no program option when no file of that name
   exists on the exec path or PATH. A command-line -c is read after every
   config file, so later config, an included or worktree file included,
   changes neither. A value gpg.format does not take runs no signer and
   is passed on as it is. Else dag/err :git-signer-refused, when PATH or
   the exec path is unsafe (:unsafe-path?, :unsafe-exec-path?), or a file
   of that name the worktree or a git dir can change is found."
  [listing ctx]
  (let [fmt (signing-format listing)
        {:keys [keys program]} (get formats fmt)
        format-pin ["-c" (str "gpg.format=" fmt)]]
    (cond
      (or (nil? program) (some (comp keys :key) listing))
      (dag/ok format-pin)

      (or (:unsafe-path? ctx) (:unsafe-exec-path? ctx)
          (and (seq (helper-paths/path-candidates (cons (:exec-path ctx) (:path ctx)) program))
               (nil? (helper-paths/program-path ctx program))))
      (dag/err :git-signer-refused (messages/system-t :fix/signer-unsafe {:program program})
               {:problem :fix/signer-unsafe :program program})

      :else
      (dag/ok (into format-pin (when-let [{:program/keys [path]} (helper-paths/program-path ctx program)]
                                 ["-c" (str "gpg." fmt ".program=" path)]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (pins [] {:path ["/usr/bin"] :exec-path "/usr/libexec/git-core" :roots ["/tmp/w"] :max-links 40})
  :leave-this-here)
