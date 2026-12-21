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
(ns ai.miniforge.pr-lifecycle.pr-worktree-hooks-test
  "`with-pr-worktree` runs no git hook, on a real repository whose
   `core.hooksPath` is relative: a hook there can be PR content (#3059).
   The operator's checkout and the PR's head each hold a `post-checkout`
   that writes a marker; git runs without the GIT_* variables a launching
   hook may export, and the fixture repo's own config is the only one
   written."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pr-lifecycle.review-scheduler :as sched]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git `args` in `dir` with a test identity and no hook. Returns its
   trimmed output."
  [dir & args]
  (let [env (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))]
    (str/trim (:out (apply process/shell {:dir (str dir) :env env :out :string :err :string}
                           "git" "-c" "user.name=test" "-c" "user.email=test@example.invalid"
                           "-c" "commit.gpgsign=false" "-c" "core.hooksPath=/dev/null" args)))))

(defn- ^{:stratum 0} hook!
  "Write an executable `.githooks/post-checkout` under `dir` that appends
   to `marker`."
  [dir marker]
  (let [hook (fs/path dir ".githooks" "post-checkout")]
    (fs/create-dirs (fs/parent hook))
    (spit (str hook) (str "#!/bin/sh\necho ran >> '" marker "'\n"))
    (fs/set-posix-file-permissions hook "rwxr-xr-x")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} with-pr-worktree-runs-no-hook-test
  (let [dir    (fs/create-temp-dir {:prefix "pr-worktree-hooks-"})
        repo   (fs/path dir "repo")
        origin (str (fs/path dir "origin.git"))
        marker (str (fs/path dir "hook-ran"))]
    (try
      (fs/create-dirs repo)
      (git! repo "init" "-q")
      (git! repo "commit" "-q" "--allow-empty" "-m" "base")
      (git! repo "checkout" "-q" "-b" "pr")
      (hook! repo marker)
      (git! repo "add" ".githooks")
      (git! repo "commit" "-q" "-m" "hook")
      (let [sha (git! repo "rev-parse" "HEAD")]
        (git! dir "init" "-q" "--bare" origin)
        (git! repo "push" "-q" origin "pr:refs/pull/7/head")
        (git! repo "remote" "add" "origin" origin)
        (git! repo "checkout" "-q" "--detach" "HEAD~1")
        (hook! repo marker)
        (git! repo "config" "core.hooksPath" ".githooks")
        (testing "the PR's head is checked out, its hook and the operator's included, and neither runs"
          (let [r (sched/with-pr-worktree repo 7 sha #(slurp (str (:worktree-path %) "/.githooks/post-checkout")))]
            (is (dag/ok? r))
            (is (str/includes? (str (get-in r [:data :result])) marker))
            (is (not (fs/exists? marker))))))
      (finally (fs/delete-tree dir)))))
