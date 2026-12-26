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
(ns ai.miniforge.pr-lifecycle.branch-rebase.checkout-config
  "What a rebase takes from the config of the checkout it runs in. The
   repository's own config is git's local and worktree scopes, the files
   they include counted. It may say who commits, whether a commit is
   signed and with which key. A program comes from the operator's config
   alone, global or system: a rebase is refused while the repository's own
   names one that its git commands could run."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} repository-scopes
  "The scopes git gives the settings of the repository's own config."
  #{"local" "worktree"})

(def ^{:private true :stratum 0} program-key
  "Matches the keys, as `git config --list` gives them, that name a program
   which a rebase's git commands could run: to reach origin, to ask for a
   credential, to list or keep objects, to filter a file, or to sign. The
   name in the middle of a key can be empty."
  (re-pattern
   (str "(?is)"
        (str/join "|" ["core\\.(sshcommand|askpass|gitproxy|alternaterefscommand)"
                       ;; A remote's name that starts with - is an option to git.
                       "remote\\.(-.*|.*\\.(uploadpack|receivepack|vcs))"
                       "credential\\.(.*\\.)?helper"
                       "gc\\.recentobjectshook"
                       "filter\\..*\\.(clean|smudge|process)"
                       ;; Git LFS, the operator's filter, reads its keys in any case and runs args in a shell.
                       "lfs\\.extension\\..*\\.(clean|smudge)"
                       "lfs\\.customtransfer\\..*\\.(path|args)"
                       "gpg\\.(.*\\.)?program"
                       "gpg\\.ssh\\.defaultkeycommand"
                       ;; With this one, a server can add remotes.
                       "promisor\\.acceptfromserverurl"]))))

(def ^{:private true :stratum 0} signature-keys
  "The keys of the settings that say who commits, and whether and with
   which program and key a commit is signed: all that a replay takes from
   the checkout's config."
  ;; Whole keys: git's -c ends a key at its first `=`, which the middle of a file's key can hold.
  #{"user.name" "user.email" "user.signingkey" "committer.name" "committer.email" "commit.gpgsign"
    "gpg.format" "gpg.program" "gpg.openpgp.program" "gpg.x509.program" "gpg.ssh.program" "gpg.ssh.defaultkeycommand"})

(defn ^{:stratum 0} own-objects-env
  "The environment of a git command that reads only the objects a
   repository has: in a partial clone git asks no remote for one it lacks."
  []
  (assoc (release/local-git-env) "GIT_NO_LAZY_FETCH" "1"))

(defn- ^{:stratum 0} settings
  "The settings in `listed`, the output of `git config --null --show-scope
   --list`: each its :scope, its :k, and its :v, nil for one with no value."
  [listed]
  (for [[scope setting] (partition 2 (str/split listed #"\u0000"))
        :let [[k v] (str/split setting #"\n" 2)]]
    {:scope scope :k k :v v}))

(defn- ^{:stratum 0} without-userinfo
  "Config key `k` without the user and password that the address in one
   like credential.<url>.helper can hold."
  [k]
  (str/replace k #"://[^/]*@" "://"))

(defn- ^{:stratum 0} option
  "A setting as git's -c takes it: one with no value has no `=`, and is
   true. Git looks for a key from the top of the checkout, so one that is a
   file there gets its full path."
  [worktree-path {:keys [k v]}]
  (let [file  (when (and v (= "user.signingkey" k)) (fs/absolutize (fs/path worktree-path v)))
        value (if (and file (fs/regular-file? file)) (str file) v)]
    (cond-> k value (str "=" value))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repository-program?
  "Whether a setting is the repository's own and names a program. Only an
   empty credential.helper names none: it clears git's list of them."
  [{:keys [scope k v]}]
  ;; Another key left empty can still run one: remote.<name>.vcs runs git-remote-.
  (and (repository-scopes scope)
       (or (re-matches program-key k) (and (= "extensions.partialclone" k) (str/starts-with? (str v) "-")))
       (not (and (= "" v) (str/starts-with? k "credential.")))))

(defn ^{:stratum 1} branch-includes
  "The keys of the settings `found` by which the repository's own config
   includes a file on some branches alone. `found` holds what such a file
   says only while one of those branches is checked out."
  [found]
  (filter #(re-matches #"(?s)includeif\.onbranch:.*\.path" %)
          (map :k (filter (comp repository-scopes :scope) found))))

(defn ^{:stratum 1} operator-value
  "The value of key `k`, when the operator's config sets it and the
   repository's own, which git reads last, does not. Else nil."
  [found k]
  (let [{:keys [scope v]} (last (filter (comp #{k} :k) found))]
    (when-not (repository-scopes scope) v)))

(defn ^{:stratum 1} signature-args
  "The global git options that give a replay the settings of `checked` that
   say who commits and how a commit is signed."
  [worktree-path found]
  (mapcat (fn [setting] ["-c" (option worktree-path setting)])
          (filter (comp signature-keys :k) found)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checked
  "dag/ok of the settings of the checkout `worktree-path` while its
   repository's own config defines no hook (`fix-stage/check-hooks`) and
   names no program, else dag/err. A process at work there can change that
   config, so a caller checks right before each git command it runs."
  [worktree-path]
  (dag/when-let-ok [_no-hooks (fix-stage/check-hooks worktree-path)
                    {listed :data} (fix-stage/git-result worktree-path (release/local-git-env) nil
                                                         "config" "--null" "--show-scope" "--list")]
    (let [found (settings listed)]
      (if-let [programs (seq (distinct (map :k (filter repository-program? found))))]
        (dag/err :rebase-failed (messages/system-t :rebase/repository-programs
                                                   {:path worktree-path
                                                    :keys (str/join ", " (map without-userinfo programs))}))
        (dag/ok found)))))

;------------------------------------------------------------------------------ Rich Comment
(comment (checked "/path/to/worktree"))
