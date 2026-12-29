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
(ns ai.miniforge.pr-lifecycle.fix-gpg-home
  "Whether the worktree or a git dir can change the gpg configuration a
   signing git command reads. To sign, git runs gpg or gpgsm, which read
   their options from the gpg home, and an option there can name a
   program they start, such as keyboxd-program in common.conf. `home`
   finds that home as gpg does from the command's environment; `check`
   judges it and the configuration files in it with
   `fix-helper-paths/inside?`, as they are at the time of the check.
   Reads the file system and runs no program."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} conf-file
  "The name of a configuration file a GnuPG program reads from the gpg
   home: common.conf, read by each of them, and the files of gpg, gpgsm,
   gpg-agent, dirmngr, scdaemon, keyboxd and tpm2daemon, each also in a
   <name>-<version> form, which gpg reads before the plain name."
  #"(common|gpg|gpgsm|gpg-agent|dirmngr|scdaemon|keyboxd|tpm2daemon)\.conf(-.*)?")

(defn ^{:stratum 0} home
  "The gpg home for environment `env`, as gpg finds it: GNUPGHOME when it
   is set and not empty, else .gnupg in the home directory, which is HOME
   when it is set and not empty, else this user's. A leading ~/ stands
   for the home directory. A relative home stays relative: gpg takes it
   from the directory it runs in."
  [env]
  (let [user-home (let [h (get env "HOME")] (if (seq h) h (System/getProperty "user.home")))
        g (get env "GNUPGHOME")
        dir (if (seq g) g "~/.gnupg")]
    (if (str/starts-with? dir "~/") (str user-home (subs dir 1)) dir)))

(defn ^{:stratum 0} worktree-relative
  "Path `p` relative to the worktree at `worktree-path`; a relative `p`
   as given."
  [worktree-path p]
  (if (str/starts-with? p "/")
    (str (.relativize (.toPath (.getAbsoluteFile (io/file worktree-path))) (.normalize (.toPath (io/file p)))))
    p))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} conf-paths
  "The paths of the entries of directory `dir` whose name is a
   `conf-file`; none when `dir` is not a directory."
  [dir]
  (sort (keep #(when (re-matches conf-file (.getName ^java.io.File %)) (str %))
              (.listFiles (io/file dir)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check
  "dag/ok nil when neither the gpg home of `env` (`home`) nor a
   configuration file in it (`conf-paths`) is `inside?` the worktree at
   `worktree-path` or a git dir, as `ctx` (`fix-helper-paths/context`)
   gives them: a home that does not exist outside them passes. Else
   dag/err :fix-gpg-home-refused naming the first such path relative to
   the worktree, and none of its content. Judges the paths as they are
   now, so run it right before the command it guards."
  [ctx worktree-path env]
  (let [dir (home env)]
    (if-let [p (first (filter #(helper-paths/inside? ctx %) (cons dir (conf-paths dir))))]
      (let [path (worktree-relative worktree-path p)]
        (dag/err :fix-gpg-home-refused (messages/system-t :fix/gpg-home-inside {:path path}) {:path path}))
      (dag/ok nil))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (home {"HOME" "/h"})
  :leave-this-here)
