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
(ns ai.miniforge.pr-lifecycle.fix-loop-fixtures
  "Git, a checkout with a bare origin, with or without its git
   configuration approved, one fix-loop run, a temp miniforge home, and
   the git commands a step starts, for the fix-loop tests that set up
   real repositories."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git!
  "Trimmed stdout of `git args` in `dir`, without the repository
   variables a git hook exports, with hooks and signing off."
  [dir & args]
  (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                              "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
                              "-c" "user.email=t@example.com" "-c" "user.name=t" args)))))

(defn ^{:stratum 0} git-commands
  "[(f) the git commands started while it ran], counting those started
   through babashka.process and through clojure.java.shell."
  [f]
  (let [seen (atom [])
        record #(when (= "git" (first %)) (swap! seen conj (vec %)))
        process* process/process*
        sh shell/sh]
    (with-redefs [process/process* (fn [args] (record (:cmd args)) (process* args))
                  shell/sh (fn [& args] (record args) (apply sh args))]
      [(f) @seen])))

(defn ^{:stratum 0} with-temp-home
  "clojure.test fixture: the miniforge home is a fresh temp dir during
   the test, so the state the fix loop keeps (approved configurations,
   quarantines) is never written under the real one."
  [f]
  (let [home (str (fs/create-temp-dir {:prefix "fix-loop-home-"}))]
    (try
      (with-redefs [mf-config/miniforge-home (constantly home)]
        (f))
      (finally (fs/delete-tree home)))))

(defn ^{:stratum 0} run-fix!
  "One review fix for branch fix/x through the fix loop in `dir`: the
   session runs `(session)`, then writes fix.txt as its fix. `redefs`
   (var to value) replace fix-loop steps. Returns the fix loop's result."
  [dir session redefs]
  (with-redefs-fn (merge {#'fix/generate-fix
                          (fn [& _]
                            (session)
                            (spit (io/file dir "fix.txt") "fixed\n")
                            {:success true :metrics {}
                             :artifact {:code/files [{:path "fix.txt" :content "fixed\n" :action :create}]}})}
                         redefs)
    #(fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                       {:type :review-changes} (fn [& _]) {}
                       :worktree-path dir :max-attempts 1)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unapproved-checkout!
  "A temp dir holding a checkout of branch fix/x, with README committed,
   and a bare origin it is pushed to; no git configuration is approved
   for it. Returns {:base :dir :remote :head :marker}; :marker is a path
   nothing creates but a filter under test."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-loop-"}))
        dir (str (fs/path base "work"))
        remote (str (fs/path base "origin.git"))]
    (git! base "init" "-q" "--bare" remote)
    (git! base "init" "-q" "-b" "fix/x" dir)
    (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                   "commit.gpgsign" "false" "core.excludesFile" "/dev/null"}]
      (git! dir "config" k v))
    (spit (io/file dir "README") "base\n")
    (git! dir "add" "README")
    (git! dir "commit" "-q" "-m" "base")
    (git! dir "remote" "add" "origin" remote)
    (git! dir "push" "-q" "origin" "fix/x")
    {:base base :dir dir :remote remote :head (git! dir "rev-parse" "HEAD")
     :marker (str (fs/path base "filter-ran"))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checkout!
  "An `unapproved-checkout!` whose git configuration is then approved, as
   a new PR monitor created on it approves it (`fix-trust/adopt!`). A test
   that changes the configuration before its first fix approves it again
   (`fix-trust/approve!`)."
  []
  (let [co (unapproved-checkout!)]
    (fix-trust/adopt! (:dir co))
    co))
