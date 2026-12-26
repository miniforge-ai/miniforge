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
(ns ai.miniforge.git-repo-fixtures
  "Real git repositories for the project tests of the release executor's
   push and the fix loop's git: a worktree on the PR branch, pushed to a
   bare remote, and a script that leaves a marker when it runs."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} branch
  "The PR branch: `pushed-repo!` pushes it, and the tests pass it as the
   branch the code under test pushes to, commits for or reads the remote
   tip of."
  "fix/x")

(def ^{:stratum 0} sha1-format
  "The object format of a repository whose ids are SHA-1's, git's
   default."
  "sha1")

(def ^{:stratum 0} sha256-format
  "The object format of a repository whose ids are SHA-256's."
  "sha256")

(defn ^{:stratum 0} git!
  "Run git in `dir` with the hooks directory off (`core.hooksPath=/dev/null`)
   and the environment the fix path's git starts from
   (`release/local-git-env`, without the variables a git hook exports);
   returns trimmed stdout."
  [dir & args]
  (let [opts {:dir (str dir) :env (release/local-git-env)}]
    (str/trim (str (:out (apply process/sh opts "git" "-c" "core.hooksPath=/dev/null" args))))))

(defn ^{:stratum 0} own-store
  "The store `release/push-commit!` takes for a push that reads the own
   object directory of the repository whose worktree is `worktree`."
  [worktree]
  {:objects (str (fs/path worktree ".git" "objects"))})

(defn ^{:stratum 0} marker-script!
  "Write an executable script at `path` that creates `marker` and exits 1:
   a hook, signer, fsmonitor or `ext::` command whose run the marker shows."
  [path marker]
  (spit (str path) (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
  (fs/set-posix-file-permissions path "rwx------"))

(defn ^{:stratum 0} legacy-remote!
  "Give the remote `named` its `address` in `worktree` where git kept
   remotes before its config had them."
  [worktree named address]
  (fs/create-dirs (fs/path worktree ".git" "remotes"))
  (spit (str (fs/path worktree ".git" "remotes" named)) (str "URL: " address "\n")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repo!
  "A repository at `dir` in `object-format` (`sha1-format` unless given)
   with `files` (path to content) in one commit whose message is init,
   and commit and tag signing off. Returns `dir` as a string."
  ([dir files] (repo! dir files sha1-format))
  ([dir files object-format]
   (fs/create-dirs dir)
   (git! dir "init" "-q" (str "--object-format=" object-format))
   (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                  "commit.gpgsign" "false" "tag.gpgsign" "false"}]
     (git! dir "config" k v))
   (doseq [[file content] files]
     (fs/create-dirs (fs/parent (fs/path dir file)))
     (spit (str (fs/path dir file)) content))
   (apply git! dir "add" (keys files))
   (git! dir "commit" "-q" "-m" "init")
   (str dir)))

(defn ^{:stratum 1} commit-text!
  "Write `text` to a.txt in `worktree`, commit it, and return the commit."
  [worktree text]
  (spit (str (fs/path worktree "a.txt")) text)
  (git! worktree "commit" "-q" "-am" text)
  (git! worktree "rev-parse" "HEAD"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pushed-repo!
  "A temp dir named with `prefix` holding a worktree on `branch`, with
   a.txt committed, and the bare remote origin it is pushed to. Returns
   {:base :worktree :remote}; the caller deletes base."
  [prefix]
  (let [base     (str (fs/create-temp-dir {:prefix prefix}))
        worktree (repo! (fs/path base "worktree") {"a.txt" "init\n"})
        remote   (str (fs/path base "remote.git"))]
    (git! base "init" "-q" "--bare" remote)
    (git! worktree "remote" "add" "origin" remote)
    (git! worktree "checkout" "-q" "-b" branch)
    (git! worktree "push" "-q" "origin" branch)
    {:base base :worktree worktree :remote remote}))
