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
(ns ai.miniforge.cli.main.commands.pr-checkout-fixture
  "Local repositories for the PR checkout tests: a bare origin that holds a
   PR's head, and a clone of it with a relative `core.hooksPath`. The clone's
   origin has a github.com URL, which the ssh command of a global config serves
   from the bare one. No other global or system config is read."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} head-branch
  "The PR's head branch."
  "feature/hooks")

(def ^{:stratum 0} pr-7
  "The PR, as `parse-pr-url` gives it."
  {:owner "o" :repo "r" :number 7})

(defn ^{:stratum 0} git
  "What git prints for `args` in `dir`, with hooks off. Throws when git
   fails."
  [dir & args]
  (str/trim (:out (apply process/shell {:dir dir :env (release/local-git-env) :out :string :err :string}
                         "git" "-c" "core.hooksPath=/dev/null" "-c" "user.name=t" "-c" "user.email=t@example.com" args))))

(defn- ^{:stratum 0} write-script!
  "Write an executable shell script at `path` that runs `line`."
  [path line]
  (fs/create-dirs (fs/parent path))
  (spit (str path) (str "#!/bin/sh\n" line "\n"))
  (fs/set-posix-file-permissions path "rwxr-xr-x"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-hook!
  "Write a git hook `name` in `dir` that creates `marker`."
  [dir name marker]
  (write-script! (fs/path dir ".githooks" name) (str "touch '" marker "'")))

(defn ^{:stratum 1} commit!
  "Write `text` to `dir`'s notes.txt, commit everything, and return the commit."
  [dir text]
  (spit (str (fs/path dir "notes.txt")) text)
  (git dir "add" "-A")
  (git dir "-c" "commit.gpgsign=false" "commit" "-q" "-m" text)
  (git dir "rev-parse" "HEAD"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-pr
  "Call `f` with an origin whose main is at `:base`, and whose PR 7 is one
   commit ahead at `:head`; and a `:clone` of it from before the PR. Main has
   a hook for each move of a ref, and the PR adds more. Each creates `:marker`.
   `:global` is the file of the global config."
  [f]
  (let [root   (str (fs/create-temp-dir {:prefix "pr-checkout"}))
        path   #(str (fs/path root %))
        origin (path "o/r.git") author (path "author") clone (path "clone") marker (path "hook-ran")
        ssh    (path "ssh") global (path "global")
        env    (assoc (shell/parent-env) "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" global)]
    (with-redefs [shell/parent-env (constantly env)]
     (try
      (git root "init" "-q" "--bare" "-b" "main" origin)
      (git root "init" "-q" "-b" "main" author)
      (git author "remote" "add" "origin" origin)
      (write-hook! author "reference-transaction" marker)
      (let [base (commit! author "base")
            _    (git author "push" "-q" "origin" "main")
            _    (write-script! ssh (str "cd '" root "' && eval \"git ${2#git-}\""))
            _    (git root "config" "--file" global "core.sshCommand" (str "'" ssh "'"))
            _    (git root "config" "--file" global "ssh.variant" "simple")
            _    (git root "clone" "-q" "git@github.com:o/r.git" clone)
            _    (run! #(write-hook! author % marker) ["post-checkout" "post-merge" "pre-push"])
            head (commit! author "head")]
        (git author "push" "-q" "origin" (str "HEAD:refs/heads/" head-branch))
        (git clone "config" "core.hooksPath" ".githooks")
        (f {:origin origin :clone clone :marker marker :global global :base base :head head}))
      (finally (fs/delete-tree root))))))
