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
(ns ai.miniforge.pr-lifecycle.fix-target
  "The address a fix loop git command that reaches the PR repository runs
   against, from the URL trusted data gives for that repository and the
   listing the helper check judged (`fix-helpers/parse-listing`). The
   command is given the address, which must be a fixed point of the
   config's url rules: git rewrites a URL on its command line, and a
   push's negotiation fetch rewrites the push address again. The listing
   is refused when it configures a remote or a group of remotes named by
   the address, which git reads in place of it; marks the repository a
   partial clone, whose missing objects git fetches from a remote it
   names; or sets an http setting `fix-target-rules` does not allow."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase.checkout-config :as checkout-config]
   [ai.miniforge.pr-lifecycle.fix-target-url :as target-url]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reason-messages
  "The message that says why a listing entry is refused, by reason
   (`listed-refusal`)."
  {:named-remote  :fix/target-named-remote
   :remote-group  :fix/target-remote-group
   :partial-clone :fix/target-partial-clone
   :http-variable :fix/target-http-variable})

(defn ^{:stratum 0} git-true?
  "Whether git reads config `value` as true, or as an error, which git
   refuses to run with: anything but a false word, an empty value or 0. A
   key set without a value is true."
  [value]
  (not (or (contains? #{"false" "no" "off" ""} (some-> value str/trim str/lower-case))
           (= 0 (some-> value str/trim parse-long)))))

(defn ^{:stratum 0} file-allowed?
  "Whether the operator's config, global or system, ends with a
   protocol.file.allow value with which git uses the file transport."
  [listing]
  (contains? #{"always" "user"}
             (some-> (last (filter #(and (= "protocol.file.allow" (:key %)) (#{"global" "system"} (:scope %))) listing))
                     :value str/lower-case)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} listed-refusal
  "Why `rules` refuse the listing entry `key` = `value` for git commands
   against `address`, or nil: :named-remote for a key of the remote named
   `address`, :remote-group for remotes.`address`, the group of remotes
   named `address`, :partial-clone for extensions.partialclone, a true
   remote.<name>.promisor or a remote.<name>.partialclonefilter of any
   value (git 2.54 treats a remote with that key as a partial-clone
   remote), :http-variable for an http setting, in any url
   subsection, whose variable `rules` do not allow."
  [rules address {:keys [key value]}]
  (let [remote-prefix (str "remote." address ".")]
    (cond
      (and (str/starts-with? key remote-prefix) (not (str/includes? (subs key (count remote-prefix)) ".")))
      :named-remote
      (= (str "remotes." address) key)
      :remote-group
      (or (= "extensions.partialclone" key)
          (and (re-matches #"(?s)remote\..*\.promisor" key) (git-true? value))
          (re-matches #"(?s)remote\..*\.partialclonefilter" key))
      :partial-clone
      (and (str/starts-with? key "http.")
           (not (contains? (set (:fix-target/http-variables rules)) (subs key (inc (str/last-index-of key "."))))))
      :http-variable)))

(defn ^{:stratum 1} address-problem
  "The message key and params that say why `rules` refuse `address`,
   which `listing`'s url rules make of the PR repository's `url` for
   `direction` :fetch or :push, or nil: an address, or a user or host of
   it (`fix-target-url/url-parts`), that starts with -, a user in an https
   address or a password in any, empty or not (https credentials come from
   a credential helper on the allowlist), a transport other
   than the rules' (or file, on the operator's protocol.file.allow), a port other than the
   one the rules give the transport, no host (`fix-target-url/url-parts`),
   an address with no /, another repository or none it can name, or an
   address the url rules would rewrite again, for a push by either rule.
   git looks up an address with no / as the name of a remote in the git
   directory's remotes/ and branches/ files, and reads a remote it finds
   there in place of the address; no config entry names it."
  [rules listing url address direction]
  (let [{:keys [scheme user host port] :as parts} (target-url/url-parts address)
        schemes (:fix-target/schemes rules)
        repository (target-url/repository parts schemes)]
    (cond
      (some #(some-> ^String % (str/starts-with? "-")) [address user host])
      [:fix/target-option {}]
      (or (and (= "https" scheme) (contains? parts :user)) (contains? parts :password))
      [:fix/target-userinfo {}]
      (not (or (contains? schemes scheme) (and (= "file" scheme) (file-allowed? listing))))
      [:fix/target-scheme {:scheme scheme}]
      (and port (not= port (get schemes scheme)))
      [:fix/target-port {:port port :scheme scheme :default (get schemes scheme)}]
      (and (not= "file" scheme) (nil? host))
      [:fix/target-no-host {}]
      (not (str/includes? address "/"))
      [:fix/target-no-slash {}]
      (or (nil? repository) (not= repository (target-url/repository (target-url/url-parts url) schemes)))
      (if (= "file" scheme) [:fix/target-file-elsewhere {}] [:fix/target-elsewhere {:host host}])
      (or (not= address (target-url/fetch-url listing address))
          (and (= :push direction) (not= address (target-url/push-url listing address))))
      [:fix/target-not-fixed {}])))

(defn ^{:stratum 1} refusal-line
  "The text naming the refused listing entry `refused` by key, scope and
   origin, with why (`reason-messages`)."
  [{:keys [key scope origin reason]}]
  (messages/system-t :fix/helper-refusal {:key key :scope scope :origin origin
                                          :reason (messages/system-t (get reason-messages reason))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check
  "dag/ok of the address to give a git command that reaches the PR
   repository at `url`, a URL from trusted data: the one `listing`'s url
   rules make of it for `direction` :fetch (ls-remote, fetch) or :push.
   Give the command that address, not `url`. dag/err :git-target-refused
   when `address-problem` refuses the address, or when `listed-refusal`
   refuses listing entries, each named by key, scope and origin, values
   left out, and a key without the user and password a URL in it can hold
   (`checkout-config/without-userinfo`)."
  [rules listing url direction]
  (let [address ((if (= :push direction) target-url/push-url target-url/fetch-url) listing url)
        [problem params] (address-problem rules listing url address direction)
        refused (vec (for [entry listing
                           :let [reason (listed-refusal rules address entry)]
                           :when reason]
                       (assoc (select-keys entry [:scope :origin])
                              :key (checkout-config/without-userinfo (:key entry)) :reason reason)))]
    (cond
      problem
      (dag/err :git-target-refused (messages/system-t :fix/target-refused {:reason (messages/system-t problem params)})
               {:problem problem})
      (seq refused)
      (dag/err :git-target-refused (messages/system-t :fix/target-refused {:reason (str/join "; " (map refusal-line refused))})
               {:refused refused})
      :else
      (dag/ok address))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check {:fix-target/schemes {"https" 443} :fix-target/http-variables []} [] "https://github.com/o/r" :push)
  :leave-this-here)
