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
   that file as git does (`fix-helper-paths/program-path`), or takes the
   program the helper check judged, and gives the options that make git
   run it and no other. Reads the file system and
   runs no program."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [clojure.string :as str]))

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

(defn ^{:stratum 0} program-pin
  "dag/ok of the program option for format `fmt` whose program git looks
   up by `n`, a bare name, in `ctx`: `-c gpg.<fmt>.program=` the file
   `program-path` finds, or empty, which git cannot run, when no file of
   that name is on the exec path or PATH. dag/err :git-signer-refused when
   PATH or the exec path is unsafe (:unsafe-path?, :unsafe-exec-path?), or
   when a file of that name is there and `program-path` finds none: one
   the worktree or a git dir can change."
  [ctx fmt n]
  (let [found (when-not (or (:unsafe-path? ctx) (:unsafe-exec-path? ctx)) (helper-paths/program-path ctx n))]
    (cond
      found (dag/ok ["-c" (str "gpg." fmt ".program=" (:program/path found))])
      (or (:unsafe-path? ctx) (:unsafe-exec-path? ctx)
          (seq (helper-paths/path-candidates (cons (:exec-path ctx) (:path ctx)) n)))
      (dag/err :git-signer-refused (messages/system-t :fix/signer-unsafe {:program n})
               {:problem :fix/signer-unsafe :program n})
      :else (dag/ok ["-c" (str "gpg." fmt ".program=")]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pins
  "dag/ok of the global options for a :local command whose config is
   `listing`, judged in path context `ctx` (`fix-helper-paths/context`):
   gpg.format as the listing gives it, gpg.ssh.defaultKeyCommand empty,
   which git cannot run (the helper check refuses the key for :local, so
   it is unset), and, for a format git knows, its program
   (`program-pin`): the last value the listing gives one of the format's
   program keys, which the helper check judged, as written when it is a
   path, else the format's program; git takes the last of gpg.program and
   gpg.openpgp.program it reads. A command-line -c is read after every
   config file, so config written after the check, an included or
   worktree file included, changes none of them. A value gpg.format does
   not take runs no signer. Else `program-pin`'s dag/err."
  [listing ctx]
  (let [fmt (signing-format listing)
        {:keys [keys program]} (get formats fmt)
        configured (:value (last (filter (comp keys :key) (when keys listing))))
        base ["-c" (str "gpg.format=" fmt) "-c" "gpg.ssh.defaultKeyCommand="]]
    (cond
      (nil? program) (dag/ok base)
      (some-> configured (str/includes? "/")) (dag/ok (into base ["-c" (str "gpg." fmt ".program=" configured)]))
      :else (dag/when-let-ok [{pin :data} (program-pin ctx fmt (or configured program))]
              (dag/ok (into base pin))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (pins [] {:path ["/usr/bin"] :exec-path "/usr/libexec/git-core" :roots ["/tmp/w"] :max-links 40})
  :leave-this-here)
