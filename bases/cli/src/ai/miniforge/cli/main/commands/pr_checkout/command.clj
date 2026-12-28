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
  "Runs git, with hooks off, and gh for `pr-checkout`, prints their error
   when they fail, and tells whether git's config is safe. Both start without the variables that bind git to
   one repository, which a git hook exports, so they act on the directory
   they are given. Git reads the commit an id names, whatever the
   repository's replace refs and grafts put in its place."
  (:require
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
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

(def ^{:stratum 0} ^:private max-links
  "The most links that Linux follows to open one path; macOS follows fewer."
  40)

(defn- ^{:stratum 0} work-tree
  "The closest directory that has a `.git`, `dir` or one above it. Git looks
   for the repository there too, but its config can move the work tree."
  [dir]
  (first (filter #(fs/exists? (fs/path % ".git"))
                 (take-while some? (iterate fs/parent (fs/canonicalize dir))))))

(defn- ^{:stratum 0} config-files
  "The files in `listed`, which `git config --list --show-origin -z` printed
   in the work tree `top`. Includes count, even when git does not read them."
  [top listed]
  (mapcat (fn [[origin entry]]
            (let [file     (fs/path top (subs origin (count "file:")))
                  included (second (re-matches #"(?s)include(?:if\..*)?\.path\n(.*)" entry))]
              (cond-> [file]
                included (conj (fs/path (fs/parent file) (fs/expand-home included))))))
          (filter #(str/starts-with? (first %) "file:")
                  (partition 2 (str/split listed #"\u0000")))))

(defn- ^{:stratum 0} safe-programs?
  "Whether the repository's own config at `dir` gives git no program to run,
   a hook counted, and has no file for some branches alone, whose settings
   show only when git has written a branch's files. Prints what it found."
  [dir]
  (let [{:keys [data error] :as checked} (pr-lifecycle/checked-git-config (str dir))
        by-branch (pr-lifecycle/branch-includes data)]
    (cond
      (dag/err? checked) (display/print-error (messages/t :pr/checkout-config-programs {:error (:message error)}))
      (seq by-branch)    (display/print-error (messages/t :pr/checkout-config-branch {:keys (str/join ", " by-branch)}))
      :else              true)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} in-work-tree
  "The path in the work tree `top` that opening `path` goes through, or nil.
   Follows one name after another, as a link on the way can lead into the
   work tree and out again."
  [top path]
  (loop [dir (fs/root path), names (map str (fs/components path)), links 0]
    (let [[name & more] names
          place         (fs/path dir (str name))]
      (cond
        (nil? name)                          nil
        (#{"." ".."} name)                   (recur (fs/canonicalize place) more links)
        ;; Git lets no commit have a file under `.git`.
        (and (= top dir) (not= ".git" name)) (apply fs/path dir names)
        (fs/sym-link? place)                 (when (< links max-links)
                                               (let [target (fs/read-link place)]
                                                 (recur (if (fs/absolute? target) (fs/root target) dir)
                                                        (concat (map str (fs/components target)) more)
                                                        (inc links))))
        :else                                (recur (fs/canonicalize place) more links)))))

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

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} safe-config?
  "Whether the config at `dir` has no program but the operator's, no file
   that git opens through the work tree, and no other directory for the
   work tree. Prints what it found."
  [dir]
  (when (safe-programs? dir)
    (let [run    #(run-or-report dir (apply git %&))
          top    (some-> (run "rev-parse" "--show-toplevel") str/trim-newline fs/canonicalize)
          listed (when top (run "config" "--list" "--show-origin" "-z"))
          file   (when listed (some #(in-work-tree top %) (config-files top listed)))]
      (cond
        (nil? listed)               nil
        (not= top (work-tree dir))  (display/print-error (messages/t :pr/checkout-config-work-tree {:path top}))
        file                        (display/print-error (messages/t :pr/checkout-config-file {:file file}))
        :else                       true))))
