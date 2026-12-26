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
(ns ai.miniforge.pr-lifecycle.origin-config
  "Whether the checkout's config lets git run there. An address in
   the repository's own config can pick a program, as a setting that names
   one does: an installed one that reaches it, or a hook of the repository
   a push goes to. Only the operator's config, global or system, can allow
   it. Any remote's address counts: a git command that lacks an object can
   ask each that the config calls a promisor."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.remote-address :as remote-address]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} allowing
  "The values of protocol.<name>.allow, which git reads in any case, with
   which it uses that transport."
  #{"always" "user"})

(defn- ^{:stratum 0} git
  "`fix-stage/git-result` of `args` in the checkout `worktree-path`."
  [worktree-path & args]
  (apply fix-stage/git-result worktree-path (release/local-git-env) nil args))

(defn- ^{:stratum 0} remote-name
  "The remote that a setting is of, or names as the promisor, or nil."
  [{:keys [k v]}]
  (if (= "extensions.partialclone" k)
    (not-empty v)
    (second (re-matches #"(?s)remote\.(.+)\.[^.]*" k))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fetch-addresses
  "dag/ok of the addresses that git fetches from when told to fetch from
   each of `remotes`, a name or an address: the config's url rewrites are
   applied to both."
  [worktree-path remotes]
  ;; Asked by the remote's name: an address can come from a file of its own, which no list shows.
  (reduce (fn [{addresses :data} remote]
            (let [{address :data :as asked} (git worktree-path "ls-remote" "--get-url" "--" remote)]
              (if (dag/ok? asked) (dag/ok (conj addresses address)) (reduced asked))))
          (dag/ok [])
          (distinct remotes)))

(defn- ^{:stratum 1} push-addresses
  "dag/ok of the addresses that a push to origin goes to now. Git is asked
   by origin's name: one that has a file of its own is in no list."
  [worktree-path]
  (git worktree-path "remote" "get-url" "--push" "--all" "origin"))

(defn- ^{:stratum 1} approved
  "dag/ok of the settings `found` while the operator's allow each of
   `transports`, else dag/err: `refusal`, naming the first not allowed."
  [worktree-path found refusal transports]
  (let [allowed? #(some-> (checkout-config/operator-value found (str "protocol." % ".allow")) str/lower-case allowing)]
    (if-let [refused (first (remove allowed? transports))]
      (dag/err :git-program-refused (messages/system-t refusal {:path worktree-path :transport refused}))
      (dag/ok found))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checked
  "`checkout-config/checked` of `worktree-path`, once the operator's config
   allows each transport helper that a fetch from its remotes needs, else
   dag/err."
  [worktree-path]
  (dag/when-let-ok [{found :data} (checkout-config/checked worktree-path)
                    {named :data} (fetch-addresses worktree-path (cons "origin" (keep remote-name found)))]
    (approved worktree-path found :checkout-config/transport (keep remote-address/helper named))))

(defn ^{:stratum 2} push-approved
  "dag/ok of the settings `found` while the operator's allow what a push to
   origin needs, else dag/err: a transport helper, or the file transport
   for a repository on this machine, whose hooks git runs here. No group of
   remotes may have origin's name: newer git pushes to the group instead."
  [worktree-path found]
  (dag/when-let-ok [_no-group (if (some (comp #{"remotes.origin"} :k) found)
                                (dag/err :git-program-refused (messages/system-t :checkout-config/origin-group {:path worktree-path}))
                                (dag/ok found))
                    {listed :data} (push-addresses worktree-path)
                    _helpers (approved worktree-path found :checkout-config/transport
                                       (keep remote-address/helper (str/split-lines listed)))]
    (approved worktree-path found :checkout-config/local-destination
              (keep remote-address/local-transport (str/split-lines listed)))))

(defn ^{:stratum 2} negotiation-approved
  "dag/ok of the settings `found` while the operator's allow each transport
   helper that a push to origin with push.negotiate needs to ask which
   commits origin has, else dag/err."
  [worktree-path found]
  ;; Git asks with a fetch from the address the push goes to, and rewrites that address once more.
  (dag/when-let-ok [{listed :data} (push-addresses worktree-path)
                    {asked :data} (fetch-addresses worktree-path (str/split-lines listed))]
    (approved worktree-path found :checkout-config/transport (keep remote-address/helper asked))))

;------------------------------------------------------------------------------ Rich Comment
(comment (checked "/path/to/worktree"))
