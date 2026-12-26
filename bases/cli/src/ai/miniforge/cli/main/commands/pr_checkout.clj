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
(ns ai.miniforge.cli.main.commands.pr-checkout
  "Checks out a PR in the operator's checkout, and pushes from it, with git
   hooks off. A PR can add a hook file, and with a relative
   `core.hooksPath` git would run it during `gh pr checkout` or a plain
   `git push`. gh is used only to look things up."
  (:require
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [babashka.process :as process]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` with hooks unconditionally disabled via
   `pr-lifecycle/hooks-disabled-git-args`. Returns {:exit :out :err}.
   This is the single call site for hooks-disabled args; callers pass
   only the git sub-command and its arguments."
  [dir & args]
  (apply process/sh {:dir (str dir)}
         "git" (concat pr-lifecycle/hooks-disabled-git-args args)))

(defn- ^{:stratum 0} git
  "The command line that runs git with `args` and hooks off."
  [& args]
  (into ["git"] cat [pr-lifecycle/hooks-disabled-git-args args]))

(defn- ^{:stratum 0} run-command
  "Run `command`, a vector, in `dir` and return its `:exit`, `:out` and
   `:err`. When it cannot start, `:exit` is nil and `:err` says why."
  [dir command]
  (try+
   (apply process/sh {:dir (str dir)} command)
   (catch java.io.IOException e
     {:exit nil :out "" :err (ex-message e)})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checkout-pr!
  "Fetch `refs/pull/<pr-number>/head` from origin, resolve the head branch
   name via `gh-head-ref-name-fn`, then:

   - If the branch does not exist locally: create it at FETCH_HEAD.
   - If the branch exists and is an ancestor of FETCH_HEAD: fast-forward it.
   - If the branch exists but is NOT an ancestor (diverged): return nil.

   After placing the branch at FETCH_HEAD, checks it out and sets its
   upstream to `origin/<head-branch>` via direct git config writes.
   A remote tracking ref `refs/remotes/origin/<head-branch>` is written
   from the fetched SHA before the upstream is set, so that
   `git rev-parse @{upstream}` and `git push` both work without an
   additional fetch.

   Returns the branch name on success, nil on any failure.

   `gh-head-ref-name-fn` is `(fn [pr-number] branch-or-nil)` so callers
   can stub gh in tests."
  [dir pr-number gh-head-ref-name-fn]
  (try+
   (let [fetch-ref (str "refs/pull/" pr-number "/head")
         fetch-r   (git! dir "fetch" "origin" fetch-ref)]
     (if-not (zero? (:exit fetch-r))
       (do (display/print-error
            (messages/t :pr/checkout-fetch-failed {:n pr-number}))
           nil)
       (if-let [head-branch (gh-head-ref-name-fn pr-number)]
         (let [;; Resolve FETCH_HEAD to its SHA explicitly so update-ref does
               ;; not need to do symbolic FETCH_HEAD resolution itself.
               sha-r      (git! dir "rev-parse" "FETCH_HEAD")
               fetch-sha  (when (zero? (:exit sha-r))
                            (str/trim (str (:out sha-r ""))))
               ;; Materialise refs/remotes/origin/<branch> so that
               ;; @{upstream} can be resolved by git rev-parse.
               _          (when (and fetch-sha (not (str/blank? fetch-sha)))
                            (git! dir "update-ref"
                                  (str "refs/remotes/origin/" head-branch)
                                  fetch-sha))
               ;; set-up! uses direct git config writes rather than
               ;; --set-upstream-to, which requires the remote tracking ref
               ;; to already exist and be resolvable.
               set-up!    (fn []
                            (let [rc (git! dir "config"
                                           (str "branch." head-branch ".remote")
                                           "origin")
                                  rm (when (zero? (:exit rc))
                                       (git! dir "config"
                                             (str "branch." head-branch ".merge")
                                             (str "refs/heads/" head-branch)))]
                              (and rm (zero? (:exit rm)))))
               branch-at? (fn [n] (zero? (:exit (git! dir "rev-parse" "--verify"
                                                       (str "refs/heads/" n)))))
               ancestor?  (fn [r] (zero? (:exit (git! dir "merge-base"
                                                       "--is-ancestor" r "FETCH_HEAD"))))
               exists?    (branch-at? head-branch)]
           (cond
             (and exists? (ancestor? (str "refs/heads/" head-branch)))
             (let [ff (git! dir "update-ref"
                            (str "refs/heads/" head-branch) "FETCH_HEAD")
                   co (when (zero? (:exit ff)) (git! dir "checkout" head-branch))]
               (if (and co (zero? (:exit co)) (set-up!))
                 head-branch
                 (do (display/print-error
                      (messages/t :pr/checkout-failed {:n pr-number}))
                     nil)))

             exists?
             (do (display/print-error
                  (messages/t :pr/checkout-diverged {:branch head-branch}))
                 nil)

             :else
             (let [br (git! dir "branch" head-branch "FETCH_HEAD")
                   co (when (zero? (:exit br)) (git! dir "checkout" head-branch))]
               (if (and co (zero? (:exit co)) (set-up!))
                 head-branch
                 (do (display/print-error
                      (messages/t :pr/checkout-failed {:n pr-number}))
                     nil)))))
         (do (display/print-error
              (messages/t :pr/checkout-no-head-ref {:n pr-number}))
             nil))))
   (catch Object _
     (display/print-error (messages/t :pr/checkout-failed {:n pr-number}))
     nil)))

(defn- ^{:stratum 1} run-or-report
  "What `command` prints in `dir` when it exits 0. Otherwise prints its
   error and returns nil."
  [dir command]
  (let [{:keys [exit out err]} (run-command dir command)]
    (if (= 0 exit)
      out
      (do (display/print-error
           (messages/t :pr/command-failed {:program (first command)
                                           :error   (str/trim (str err out))}))
          nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} gh-pr-cross-repository
  "Whether the head branch of PR `pr-number` of the repository at `dir` is
   in another repository (a fork's PR), as gh tells it: true, false, or nil
   when gh fails or answers neither."
  [dir pr-number]
  (when-let [answer (run-or-report dir ["gh" "pr" "view" (str pr-number)
                                        "--json" "isCrossRepository"
                                        "--jq" ".isCrossRepository"])]
    (get {"true" true "false" false} (str/trim answer))))

(defn ^{:stratum 2} push!
  "Run `git push` in `dir` with hooks off. Returns whether git pushed,
   after printing its error when it did not."
  [dir]
  (some? (run-or-report dir (git "push"))))
