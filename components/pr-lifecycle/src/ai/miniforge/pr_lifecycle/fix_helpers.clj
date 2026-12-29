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
(ns ai.miniforge.pr-lifecycle.fix-helpers
  "Whether the git config a worktree's git commands read names only
   helpers the allowlist approves. Every value of a key in the host git
   guard's registry (`dag/command-config-keys`), in every scope git lists
   with includes expanded, must be a value `fix-helper-match/verdict`
   allows, unless the key is exempt (`fix-helper-match/judged?`)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.fix-helper-match :as match]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reason-messages
  "The message that says why a value was refused, by reason
   (`fix-helper-match/verdict`)."
  {:not-allowed              :fix/helper-not-allowed
   :program-unresolved       :fix/helper-program-unresolved
   :program-path-not-literal :fix/helper-program-path-not-literal
   :git-not-in-exec-path     :fix/helper-git-not-in-exec-path})

(defn ^{:stratum 0} parse-listing
  "The entries of `git config --show-scope --show-origin --list -z`
   output `out`, each {:scope :origin :key :value}: a scope, an origin, and
   a key with, after a newline, its value, each ended by a NUL. :value is
   nil for a key set without `=`. Nil when the fields do not come in
   threes or the last is not ended."
  [out]
  (let [fields (str/split out #"\x00" -1)]
    (when (and (= "" (peek fields)) (zero? (mod (dec (count fields)) 3)))
      (mapv (fn [[scope origin entry]]
              (let [[k v] (str/split entry #"\n" 2)]
                {:scope scope :origin origin :key k :value v}))
            (partition 3 (pop fields))))))

(defn ^{:stratum 0} git-out
  "Stdout of `git args` in `worktree-path` from `git-env` under the fix
   path's deadline (`bounded-git/run`), or nil when git fails, runs past
   it or throws. git starts from `git-env` alone: an :extra-env bound in
   `babashka.process/*defaults*` adds nothing (:ignore-defaults-env?). An interrupt, as a result, the thread's flag or thrown,
   is rethrown with the flag set, and an Error is rethrown
   (`cleanup/propagate!`): a cancelled fix loop is not an unreadable config."
  [worktree-path git-env args]
  (try+
    (let [{:keys [exit out interrupted?]} (bounded-git/run worktree-path git-env args {:ignore-defaults-env? true})]
      (when (or interrupted? (.isInterrupted (Thread/currentThread)))
        (cleanup/propagate! (InterruptedException.)))
      (when (= 0 exit)
        out))
    (catch Object _
      (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cleanup/propagate! fatal))
      nil)))

(defn ^{:stratum 0} refusals
  "Each entry of `listing` (`parse-listing`) whose key `registry` and
   `rules` judge (`match/judged?`) and whose value they do not allow in
   `ctx` (`match/verdict`), as {:key :scope :origin :reason}, and :path
   for a program found at a path the check does not accept. A key that
   more than one registry regex matches (`match/several-readings?`) is
   refused whatever its value. Values are left out, and :key is the key without the user and password a URL in
   it can hold (`checkout-config/without-userinfo`)."
  [ctx rules registry listing]
  (vec (for [{:keys [key value] :as e} listing
             :when (match/judged? rules registry key)
             :let [reason (if (match/several-readings? registry key)
                            {:reason :not-allowed}
                            (match/verdict ctx rules key value))]
             :when reason]
         (merge (select-keys e [:scope :origin]) {:key (checkout-config/without-userinfo key)} reason))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refused-error
  "dag/err :fix-helper-refused for the worktree at `path`, naming each of
   `refused` (`refusals`) by key, scope and origin with why its value is
   refused, and the path a reason names; `exec-path` is git's exec path."
  [path exec-path refused]
  (let [line (fn [{:keys [key scope origin reason] program-path :path}]
               (messages/system-t :fix/helper-refusal
                                  {:key key :scope scope :origin origin
                                   :reason (messages/system-t (get reason-messages reason)
                                                              {:exec-path exec-path :program-path program-path})}))]
    (dag/err :fix-helper-refused
             (messages/system-t :fix/helper-refused {:path path :refusals (str/join "; " (map line refused))})
             {:refused refused})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check
  "dag/ok {:listing :context :exec-path} when the git config the git
   commands in the worktree at `worktree-path` read, from `git-env`, names
   only helpers the allowlist approves for a command of `direction`
   (`fix-helper-rules/for-direction`, `refusals`): the listing judged
   (`parse-listing`), the path context it was judged in
   (`fix-helper-paths/context`) and git's exec path, for the gate to build
   the command from (`fix-gate`). Else dag/err :fix-helper-refused
   (`refused-error`), or :fix-helper-unreadable when git's exec path, the
   worktree's top level and git dirs, or the listing cannot be read. An
   interrupt throws InterruptedException, the thread's flag set (`git-out`).
   The exec path is git's output less the newline it ends with, each of
   the three roots is a line of git's output split on newlines only, so a
   path ending in a carriage return keeps it, and a relative
   `worktree-path` is taken from the directory this process runs in. Runs
   `git --exec-path`, `git rev-parse` and `git config --list` under the
   fix path's deadline. The listing takes includeIf conditions (onbranch:,
   gitdir:, hasconfig:remote.*.url:) as the checkout meets them now, so
   run this on the HEAD, branch and remotes the git command it guards
   runs on, right before that command."
  [worktree-path git-env direction]
  (let [worktree-path (.getAbsolutePath (io/file worktree-path))
        out (partial git-out worktree-path git-env)
        exec-path (some-> (out ["--exec-path"]) (str/replace #"\n\z" ""))
        roots (some-> (out ["rev-parse" "--path-format=absolute" "--show-toplevel" "--git-dir" "--git-common-dir"])
                      (str/split #"\n"))
        listing (some-> (out ["config" "--show-origin" "--show-scope" "--includes" "--list" "-z"]) parse-listing)]
    (if-not (and exec-path (= 3 (count roots)) listing)
      (dag/err :fix-helper-unreadable (messages/system-t :fix/helper-config-unreadable {:path worktree-path}))
      (let [ctx (helper-paths/context worktree-path roots git-env exec-path (:fix-helpers/max-links rules/rules))
            refused (refusals ctx (rules/for-direction rules/rules direction) dag/command-config-keys listing)]
        (if (seq refused)
          (refused-error worktree-path exec-path refused)
          (dag/ok {:listing listing :context ctx :exec-path exec-path}))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check "." (into {} (System/getenv)) :fetch)
  :leave-this-here)
