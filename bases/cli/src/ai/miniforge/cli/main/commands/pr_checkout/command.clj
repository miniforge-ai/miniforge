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
(ns ai.miniforge.cli.main.commands.pr-checkout.command
  "Runs git, with hooks off, and gh for `pr-checkout`, and prints their
   error when they fail. Both start without the variables that bind git to
   one repository, which a git hook exports, so they act on the directory
   they are given. Git reads the commit an id names, whatever the
   repository's replace refs and grafts put in its place."
  (:require
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.process :as process]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git
  "The command line that runs git with `args` and hooks off."
  [& args]
  (into ["git"] cat [release/pinned-object-args pr-lifecycle/hooks-disabled-git-args args]))

(defn- ^{:stratum 0} run-command
  "Run `command`, a vector, in `dir` and return its `:exit`, `:out` and
   `:err`. When it cannot start, `:exit` is nil and `:err` says why."
  [dir command]
  (try+
   (apply process/sh {:dir (str dir) :env (release/local-git-env)
                      ;; Also keeps out the variables in `process/*defaults*`.
                      :extra-env release/pinned-object-env}
          command)
   (catch java.io.IOException e
     {:exit nil :out "" :err (ex-message e)})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} exits-zero?
  "Whether `command` exits 0 in `dir`, for a git command that answers a
   question with its exit code."
  [dir command]
  (= 0 (:exit (run-command dir command))))

(defn ^{:stratum 1} run-or-report
  "What `command` prints in `dir` when it exits 0. Otherwise prints its
   error and returns nil."
  [dir command]
  (let [{:keys [exit out err]} (run-command dir command)]
    (if (= 0 exit)
      out
      (display/print-error
       (messages/t :pr/command-failed {:program (first command)
                                       :error   (str/trim (str err out))})))))
