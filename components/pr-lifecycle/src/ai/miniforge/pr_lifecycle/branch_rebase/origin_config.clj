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
  "Read, before each git command that a rebase runs in the checkout,
   whether the checkout's config lets it run. Git reaches an address like
   foo::x or foo://x with an installed program, git-remote-foo, so an
   address in the repository's own config picks a program, as a setting
   that names one does. Only the operator's config, global or system, can
   allow it. Any remote's address counts: a git command that lacks an
   object can ask each that the config calls a promisor."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} git-transports
  "The schemes that git reaches with programs of its own."
  #{"file" "git" "git+ssh" "http" "https" "ssh" "ssh+git"})

(def ^{:private true :stratum 0} allowing
  "The values of protocol.<name>.allow with which git uses that transport."
  #{"always" "user"})

(defn- ^{:stratum 0} remote-name
  "The remote that a setting is of, or names as the promisor, or nil."
  [{:keys [k v]}]
  (if (= "extensions.partialclone" k)
    (not-empty v)
    (second (re-matches #"(?s)remote\.(.+)\.[^.]*" k))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} helper
  "The <name> of the program git-remote-<name> that git runs to reach
   `address`, or nil when it uses its own."
  [address]
  (let [[_ transport separator] (re-find #"^([A-Za-z0-9][A-Za-z0-9+.-]*):(:|//)" address)]
    (when-not (and (= "//" separator) (git-transports transport))
      transport)))

(defn- ^{:stratum 1} addresses
  "dag/ok of the addresses that git can fetch from and push to, with the
   config's url rewrites applied: origin's and those of each remote that
   the settings `found` name. Git is asked for each by the remote's name:
   an address can come from a file of its own, which no list shows."
  [worktree-path found]
  (let [git     (partial fix-stage/git-result worktree-path (release/local-git-env) nil)
        fetched (mapv (partial git "ls-remote" "--get-url" "--")
                      (distinct (cons "origin" (keep remote-name found))))]
    (or (first (remove dag/ok? fetched))
        (dag/when-let-ok [{listed :data} (git "remote" "--verbose")]
          (dag/ok (into (mapv :data fetched) (map #(str/replace-first % #"^[^\t]*\t" "")) (str/split-lines listed)))))))

(defn- ^{:stratum 1} allowed?
  "Whether the operator's config allows git to use `transport`."
  [found transport]
  (contains? allowing (checkout-config/operator-value found (str "protocol." transport ".allow"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checked
  "`checkout-config/checked` of `worktree-path`, once the operator's config
   allows each transport helper that the remotes' addresses need, else
   dag/err."
  [worktree-path]
  (dag/when-let-ok [{found :data} (checkout-config/checked worktree-path)
                    {named :data} (addresses worktree-path found)]
    (if-let [refused (first (remove (partial allowed? found) (keep helper named)))]
      (dag/err :rebase-failed (messages/system-t :rebase/repository-transport {:path worktree-path :helper refused}))
      (dag/ok found))))

;------------------------------------------------------------------------------ Rich Comment
(comment (checked "/path/to/worktree"))
