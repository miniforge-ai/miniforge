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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config
  "The workspace git config check for a command with a credential in an
   OCI capsule. Untrusted code in the capsule writes the workspace's
   .git/config, and git reads it while the credential is in its
   environment. Before such a command, the executor lists that config
   (`listing-argv`, run with `listing-opts`), and the config of the
   directory the command runs in when that is elsewhere. It refuses the
   command when a scope the capsule can write sets a key outside the
   allowlist, or origin is not the URL the workspace was cloned from
   (`workspace-config-failure`); a directory that git and its listing
   both show to be in no repository passes (`outside-repository?`). A command whose env would make git read
   another repository or system config than the listing does is refused
   before it (`selector-env-failure`), and so is one in a capsule whose
   git is older than 2.31 or whose version cannot be read
   (`git-version-failure`, from `version-argv`). The command then runs
   with `locked-env`. The allowlist and the locks are data, in
   capsule-git-config.edn (`capsule-config-rules`)."
  (:require
   [ai.miniforge.dag-executor.host-git-guard :refer [redact-credentials]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config-rules :refer [rules]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials
    :refer [combine-git-env git-config-env git-trace-off-env]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-version :as git-version]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} listing-argv
  "Lists every config entry git reads in the workspace with its scope.
   With -z each entry is scope NUL key, then LF value when it has one,
   then NUL."
  ["git" "config" "--list" "--show-scope" "-z"])

(defn ^{:stratum 0} parse-listing
  "The entries in OUT, `listing-argv`'s output, as [{:scope :key :value}],
   :value nil for a key set with no value. nil when OUT is not in that
   form: an odd number of fields, a blank scope or key, or no final NUL."
  [out]
  (let [fields (str/split (str out) #"\u0000" -1)
        body   (butlast fields)]
    (when (and (= "" (last fields)) (even? (count body)))
      (let [entries (mapv (fn [[scope entry]]
                            (let [[k v] (str/split entry #"\n" 2)]
                              {:scope scope :key k :value v}))
                          (partition 2 body))]
        (when (every? #(and (seq (:scope %)) (seq (:key %))) entries)
          entries)))))

(defn ^{:stratum 0} writable
  "The entries of ENTRIES, a parsed listing, in a scope the capsule can
   write: any but RULES' :trusted-scopes."
  [{:keys [trusted-scopes]} entries]
  (remove #(contains? trusted-scopes (:scope %)) entries))

(defn ^{:stratum 0} allowed-key?
  "True when key K may be set in a scope the capsule can write: one of
   :keys in RULES, or branch.<name>.<item> with <item> one of
   :branch-items."
  [{:keys [branch-items] :as rules} k]
  (or (contains? (:keys rules) k)
      (contains? branch-items (second (re-matches #"branch\..+\.([^.]+)" k)))))

(defn ^{:stratum 0} url-protocol
  "The name git's protocol.<name>.allow gives URL's transport: the helper
   of a remote-helper address, `<helper>::<address>`, as written; else
   its scheme (git+ssh and ssh+git are ssh), ssh for an scp-like
   host:path, and file for a local path."
  [url]
  (let [helper (second (re-find #"^([A-Za-z][A-Za-z0-9+.-]*)::" (str url)))
        scheme (some-> (second (re-find #"^([A-Za-z][A-Za-z0-9+.-]*)://" (str url))) str/lower-case)]
    (cond
      helper                          helper
      (#{"git+ssh" "ssh+git"} scheme) "ssh"
      scheme                          scheme
      (re-find #"^[^/]*:" (str url))  "ssh"
      :else                           "file")))

(defn- ^{:stratum 0} refusal
  "The :workspace-config-refused error for REASON, with catalog text K
   and PARAMS, and DATA."
  ([reason k] (refusal reason k {} {}))
  ([reason k params data]
   (result/err :workspace-config-refused (messages/t k params) (assoc data :reason reason))))

(def ^{:stratum 0} ^:private stop-texts
  "The catalog key for each step run before a command with a credential,
   by what stopped it: the call's deadline (:timed-out) or an
   interrupt (:interrupted)."
  {:version-read {:timed-out   :oci/git-version-read-timed-out
                  :interrupted :oci/git-version-read-interrupted}
   :listing      {:timed-out   :oci/workspace-config-listing-timed-out
                  :interrupted :oci/workspace-config-listing-interrupted}})

(def ^{:stratum 0} version-argv
  "Prints the capsule's git version, run with `listing-opts` before a
   command with a credential."
  ["git" "--version"])

(defn ^{:stratum 0} listing-opts
  "execute! opts for `listing-argv` before a command with OPTS: WORKDIR,
   the directory to list the config of (the capsule's workspace, or where
   the command runs), OPTS' :timeout-ms, and the config file's :env. Not
   the command's own :env, which may hold the credential."
  [opts workdir]
  (assoc (select-keys opts [:timeout-ms]) :workdir workdir :env (:env @rules)))

(def ^{:stratum 0} probe-argv
  "Prints the repository git finds from the directory it runs in, and
   fails saying the directory is not a git repository when there is none."
  ["git" "rev-parse" "--git-dir"])

(defn ^{:stratum 0} not-a-repository?
  "True when PROBED, `probe-argv`'s execute! result, is ok, git exited
   non-zero with neither the code of a call stopped by its deadline nor
   that of an interrupt, and its stderr begins with git's message that
   the directory is not a git repository. A success, a stop, or any
   other failure is false, also one whose message quotes that phrase,
   as a path in a dubious-ownership refusal can."
  [probed]
  (let [{:keys [exit-code stderr]} (:data probed)]
    (boolean (and (result/ok? probed)
                  (int? exit-code)
                  (not (#{0 runtime-process/timeout-exit-code runtime-process/interrupted-exit-code} exit-code))
                  (str/starts-with? (str stderr) "fatal: not a git repository")))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} probe-opts
  "execute! opts for `probe-argv` in WORKDIR before a command with OPTS:
   `listing-opts`, with LC_ALL=C so git's message is the one
   `not-a-repository?` reads."
  [opts workdir]
  (assoc-in (listing-opts opts workdir) [:env "LC_ALL"] "C"))

(defn ^{:stratum 1} findings
  "The entries of ENTRIES, a parsed listing, that refuse a command with a
   credential, each {:scope :key}, no value, and the key with the userinfo
   of a URL in it replaced (`redact-credentials`): a key outside the allowlist
   (`allowed-key?`) in a scope other than RULES' :trusted-scopes; each
   remote.origin.url unless it is set once, to CLONE-URL ({:key
   \"remote.origin.url\"} when none is set); and a branch.<name>.remote
   other than :branch-remote."
  [{:keys [branch-remote] :as rules} entries clone-url]
  (let [named   #(update (select-keys % [:scope :key]) :key redact-credentials)
        origins (filter #(= "remote.origin.url" (:key %)) entries)]
    (distinct
     (concat (map named (remove #(allowed-key? rules (:key %)) (writable rules entries)))
             (cond
               (= [clone-url] (map :value origins)) []
               (seq origins)                        (map named origins)
               :else                                [{:key "remote.origin.url"}])
             (map named (filter #(and (re-matches #"branch\..+\.remote" (:key %))
                                      (not= branch-remote (:value %)))
                                entries))))))

(defn ^{:stratum 1} outside-repository?
  "True when the directory LISTED and PROBE! run in is in no repository.
   LISTED, `listing-argv`'s execute! result there, exited 0 and lists
   nothing in a scope the capsule can write (`writable`), and PROBE!, a
   thunk giving `probe-argv`'s execute! result there, says it is not a
   repository (`not-a-repository?`). git reads a remote from
   .git/remotes and .git/branches files, which a listing does not show,
   so a listing with nothing writable is not enough alone. PROBE! runs
   only after such a listing."
  [listed probe!]
  (let [{:keys [exit-code stdout]} (:data listed)
        entries (when (= 0 exit-code) (parse-listing stdout))]
    (boolean (and entries (empty? (writable @rules entries)) (not-a-repository? (probe!))))))

(defn ^{:stratum 1} lock-entries
  "The [key value] git config entries a command with a credential runs
   with after its own: :locks, then protocol.<name>.allow for each of
   :protocols and for CLONE-URL's own (`url-protocol`), always for that
   one and :allowed-protocols, never for the rest. protocol.allow is
   never, so a protocol with no entry is not allowed."
  [clone-url]
  (let [{:keys [locks protocols allowed-protocols]} @rules
        own     (url-protocol clone-url)
        allowed (conj allowed-protocols own)]
    (into locks
          (map (fn [p] [(str "protocol." p ".allow") (if (allowed p) "always" "never")]))
          (distinct (conj protocols own)))))

(defn- ^{:stratum 1} stopped-step
  "When the call's deadline or an interrupt stopped RAN, the execute!
   result of STEP (:version-read or :listing), the stop to return as for
   any command: its exit code, no stdout, the step's catalog text for
   that stop (`stop-texts`) as its stderr, so a caller that reports
   stderr, as persist and restore do, says which step stopped and that
   the command did not run, and `:timed-out? true` when the deadline
   stopped it. nil when neither did. The step's output can hold config
   values, so its stdout, stderr and :captured are not kept."
  [step ran]
  (let [exit-code (get-in ran [:data :exit-code])
        stopped   #(result/ok {:exit-code exit-code
                               :stdout    ""
                               :stderr    (messages/t (get-in stop-texts [step %]))})]
    (cond
      (:timed-out? ran)
      (assoc (stopped :timed-out) :timed-out? true)

      (= runtime-process/interrupted-exit-code exit-code)
      (stopped :interrupted)

      :else nil)))

(defn ^{:stratum 1} selector-env-failure
  "nil, or the :workspace-config-refused error whose :reason is
   :selector-env when ENV, a command's string→string env, sets one of
   :selector-env: a variable that would make git read another repository
   or system config than the listing checks. The error names the
   variables, not their values."
  [env]
  (when-let [names (seq (sort (filter (:selector-env @rules) (keys env))))]
    (refusal :selector-env :oci/workspace-env-refused
             {:names (str/join ", " names)} {:names (vec names)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} git-version-failure
  "nil when VERSIONED, `version-argv`'s execute! result, exited 0 naming
   git 2.31 or newer (`git-version/floors` :credentials); else what to
   return in place of the command with a credential. A read that the
   call's deadline or an interrupt stopped returns that stop with no
   output and the version read's text (`stopped-step`), and an error
   VERSIONED itself. An older git is the :git-too-old error, and any
   other answer, a nonzero exit or output that names no version, the
   :git-version-unreadable error."
  [versioned]
  (let [exit-code (get-in versioned [:data :exit-code])
        stopped   (stopped-step :version-read versioned)
        floor     (:credentials git-version/floors)
        exited-0? (= 0 exit-code)]
    (cond
      stopped                                                stopped
      (result/err? versioned)                                versioned
      (and exited-0? (git-version/at-least? versioned floor)) nil
      (and exited-0? (git-version/below? versioned floor))
      (result/err :git-too-old (messages/t :oci/git-too-old {:version (git-version/version-text versioned)}))
      :else
      (result/err :git-version-unreadable (messages/t :oci/git-version-unreadable {:exit exit-code})
                  {:exit-code exit-code}))))

(defn ^{:stratum 2} locked-env
  "ENV, a command's string→string env as `with-git-credentials` gives it,
   with `lock-entries` for CLONE-URL numbered after its GIT_CONFIG_COUNT,
   so they apply last. With no count in ENV, the container's own
   entries, CONTAINER-COUNT (a delay), come first. Then the config file's
   :env and `git-trace-off-env`."
  [env clone-url container-count]
  (let [base (cond-> (or env {})
               (not (contains? env "GIT_CONFIG_COUNT")) (assoc "GIT_CONFIG_COUNT" (str @container-count)))]
    (merge (combine-git-env base (git-config-env (lock-entries clone-url)))
           (:env @rules)
           git-trace-off-env)))

(defn ^{:stratum 2} workspace-config-failure
  "nil when LISTED, `listing-argv`'s execute! result in the workspace,
   shows a config a command with a credential may run with, its origin
   CLONE-URL; else what to return in place of the command. When the
   call's deadline or an interrupt stopped the listing, that stop with no
   output and the listing's text (`stopped-step`), so the caller sees it
   as for any command.
   LISTED itself when it is an error. Otherwise the
   :workspace-config-refused error, whose :reason is :no-remote (no
   CLONE-URL was recorded), :unreadable (the listing did not exit 0),
   :malformed (`parse-listing` read nothing) or :entries (`findings`,
   each {:scope :key}). Neither the error's text nor its data holds a
   config value or the listing's output."
  [listed clone-url]
  (let [{:keys [exit-code stdout]} (:data listed)
        stopped (stopped-step :listing listed)
        entries (when (= 0 exit-code) (parse-listing stdout))
        found   (when entries (seq (findings @rules entries clone-url)))
        text    #(str/join " " (keep % [:scope :key]))]
    (cond
      stopped              stopped
      (nil? clone-url)     (refusal :no-remote :oci/workspace-no-remote)
      (result/err? listed) listed
      (not= 0 exit-code)   (refusal :unreadable :oci/workspace-config-unreadable
                                    {:exit exit-code} {:exit-code exit-code})
      (nil? entries)       (refusal :malformed :oci/workspace-config-malformed)
      found                (refusal :entries :oci/workspace-config-refused
                                    {:entries (str/join ", " (map text found))} {:findings (vec found)})
      :else                nil)))

(comment ::capsule-config)
