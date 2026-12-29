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
(ns ai.miniforge.pr-lifecycle.branch-rebase.origin-config
  "Whether the checkout's config lets a rebase run git there. An address in
   the repository's own config can pick a program, as a setting that names
   one does: an installed one that reaches it, or a hook of the repository
   a push goes to. Only the operator's config, global or system, can allow
   it. Any remote's address counts: a git command that lacks an object can
   ask each that the config calls a promisor."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.branch-rebase.remote-address :as remote-address]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.redaction.interface :as redaction]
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

(defn- ^{:stratum 0} fetch-address
  "dag/ok of the address that git fetches `remote` from in the checkout
   `worktree-path`, with the config's url rewrites applied, else dag/err.
   Asked by the remote's name: an address can come from a file of its
   own, which no list shows. When git finds no address for a remote it
   answers with the name, which it would then use as the address, so that
   answer is refused, as is an empty one; a name that is itself an
   address is refused too. Only the line break that ends git's answer is
   taken off before they are compared. The refusal names the remote
   without the user and password an address can hold
   (`checkout-config/without-userinfo`), redacted."
  [worktree-path remote]
  (let [{:keys [exit out err]} (bounded-git/run worktree-path (fix-stage/git-env (release/local-git-env) nil)
                                                (concat fix-stage/fix-git-args ["ls-remote" "--get-url" "--" remote]))
        address (str/replace (str out) #"\n\z" "")]
    (cond
      (not= 0 exit)          (dag/err :git-failed (redaction/redact (str/trim (str err))))
      (#{"" remote} address) (dag/err :rebase-failed
                                      (messages/system-t :rebase/remote-unresolved
                                                         {:path   worktree-path
                                                          :remote (redaction/redact (checkout-config/without-userinfo remote))}))
      :else                  (dag/ok address))))

(defn- ^{:stratum 0} remote-name
  "The remote that a setting is of, or names as the promisor, or nil."
  [{:keys [k v]}]
  (if (= "extensions.partialclone" k)
    (not-empty v)
    (second (re-matches #"(?s)remote\.(.+)\.[^.]*" k))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fetch-addresses
  "dag/ok of the addresses that git can fetch from, with the config's url
   rewrites applied: origin's and those of each remote that the settings
   `found` name (`fetch-address`)."
  [worktree-path found]
  (reduce (fn [{addresses :data} remote]
            (let [{address :data :as asked} (fetch-address worktree-path remote)]
              (if (dag/ok? asked) (dag/ok (conj addresses address)) (reduced asked))))
          (dag/ok [])
          (distinct (cons "origin" (keep remote-name found)))))

(defn- ^{:stratum 1} approved
  "dag/ok of the settings `found` while the operator's allow each of
   `transports`, else dag/err: `refusal`, naming the first not allowed."
  [worktree-path found refusal transports]
  (let [allowed? #(some-> (checkout-config/operator-value found (str "protocol." % ".allow")) str/lower-case allowing)]
    (if-let [refused (first (remove allowed? transports))]
      (dag/err :rebase-failed (messages/system-t refusal {:path worktree-path :transport refused}))
      (dag/ok found))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checked
  "`checkout-config/checked` of `worktree-path`, once the operator's config
   allows each transport helper that a fetch from its remotes needs, else
   dag/err."
  [worktree-path]
  (dag/when-let-ok [{found :data} (checkout-config/checked worktree-path)
                    {named :data} (fetch-addresses worktree-path found)]
    (approved worktree-path found :rebase/repository-transport (keep remote-address/helper named))))

(defn ^{:stratum 2} push-approved
  "dag/ok of the settings `found` while the operator's allow what a push to
   origin needs, else dag/err: a transport helper, or the file transport
   for a repository on this machine, whose hooks git runs here. No group of
   remotes may have origin's name: newer git pushes to the group instead."
  [worktree-path found]
  (dag/when-let-ok [_no-group (if (some (comp #{"remotes.origin"} :k) found)
                                (dag/err :rebase-failed (messages/system-t :rebase/origin-group {:path worktree-path}))
                                (dag/ok found))
                    {listed :data} (git worktree-path "remote" "get-url" "--push" "--all" "origin")
                    _helpers (approved worktree-path found :rebase/repository-transport
                                       (keep remote-address/helper (str/split-lines listed)))]
    (approved worktree-path found :rebase/local-destination
              (keep remote-address/local-transport (str/split-lines listed)))))

;------------------------------------------------------------------------------ Rich Comment
(comment (checked "/path/to/worktree"))
