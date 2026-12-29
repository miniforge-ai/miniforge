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
(ns ai.miniforge.release-executor.push-auth
  "Whether the host-mode push fallback may send the GitHub token, and the
   per-command environment that sends it.

   The retry runs only in the plain case: origin has exactly one push URL,
   no insteadOf / pushInsteadOf rule matches it (not even one rewriting it
   to itself), it is on github.com, the host the pipeline's GH_TOKEN
   belongs to (nothing in miniforge configures a GitHub Enterprise host),
   and the environment carries no git config of its own. Mirrors,
   rewritten URLs and other hosts get no retry, so the token never goes
   anywhere the repository's own config redirects it.

   The settings travel as GIT_CONFIG_COUNT / GIT_CONFIG_KEY_n /
   GIT_CONFIG_VALUE_n (git 2.31+): nothing is written to .git/config and
   the token never appears in argv.

   It also reads the hosts of a checkout's remote URLs, and builds the
   environment every command carrying the token runs with (`token-env`),
   and the one every host-mode gh and git call runs with
   (`cleared-repo-env`, and `host-token-env` for the token).

   Before a push to origin, or the ls-remote that stands in for one, it
   reads where `git push origin` goes (`push-target-refusal`): the
   release refuses to push when origin has no configured URL, git config
   sets a remote group named origin, or a URL the push goes to holds a
   `%`, on the host and in the sandbox, with or without a token."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} withheld
  "What the release passes as a host command's GitHub token when the
   scope step withheld its token, because origin is not on github.com or
   a remote's URL is not: the command runs as `host-token-env` gives for
   it, with GH_TOKEN and GITHUB_TOKEN blank."
  ::withheld)

(def ^{:stratum 0} trusted-host
  "The only host the token is sent to."
  "github.com")

(def ^{:stratum 0} no-submodules-arg
  "The push option that leaves submodules alone: with
   push.recurseSubmodules=only git pushes the submodules and not the
   branch, yet exits 0, and with on-demand it pushes them to their own
   remotes. Every push of the release passes it."
  "--recurse-submodules=no")

(def ^{:stratum 0} cleared-repo-env
  "GH_REPO set empty, which gh reads as unset, so an ambient GH_REPO
   cannot point gh, or a token, at another repository or host."
  {"GH_REPO" ""})

(defn ^{:stratum 0} usable-token?
  "True when TOKEN is a GitHub token the release can set in a process
   environment: a string, not blank, with no NUL, CR or LF. The one rule
   for a token, in the release phase and in this executor."
  [token]
  (boolean (and (string? token) (not (str/blank? token)) (not (re-find #"[\x00\r\n]" token)))))

(defn ^{:stratum 0} percent-encoded?
  "True when URL, a remote's address, holds a `%` anywhere: in its
   userinfo, its host or its path. The release names one repository from
   an address as it is written, so it refuses such an address
   (`url-host` and `url-repository` read none from it, and the release's
   origin check fails on it)."
  [url]
  (str/includes? (str url) "%"))

(defn ^{:stratum 0} ssh-address?
  "True when URL is one of the SSH addresses `url-host` reads a host
   from: an ssh:// URL, or an scp-like [user@]host:path, with no scheme,
   whose host has two or more characters (one letter is a Windows
   drive)."
  [url]
  (boolean (re-find #"(?i)^ssh://|^[^/:]{2,}:(?!//)" (str url))))

(defn ^{:stratum 0} https-url
  "HTTPS form of a push URL — scp-style SSH (user@host:path),
   ssh://[user@]host[:port]/path, or https://[user@]host[:443]/path — as
   [host url] with the host lowercased, or nil for anything else (a local
   path, file://, HTTPS on another port)."
  [url]
  (when-let [[_ host path]
             (or (re-matches #"[^@/:]+@([^:/]+):/?(.+)" (str url))
                 (re-matches #"ssh://(?:[^@/]+@)?([^:/]+)(?::\d+)?/(.+)" (str url))
                 (re-matches #"https://(?:[^@/]+@)?([^:/]+)(?::443)?/(.+)" (str url)))]
    ;; Locale/ROOT: under tr-TR the default locale folds I to dotless ı.
    (let [host (.toLowerCase ^String host java.util.Locale/ROOT)]
      [host (str "https://" host "/" path)])))

(defn ^{:stratum 0} authority-host
  "The lowercased host of URL, a URL with a scheme, as RFC 3986 reads it:
   its authority ends at the first /, ? or #, and at a \\, as WHATWG URL
   parsing reads one, and its host follows the authority's last @, up to
   a :port. nil for a URL with no scheme."
  [url]
  (when-let [[_ authority] (re-find #"^[A-Za-z][A-Za-z0-9+.-]*://([^/?#\\]*)" (str url))]
    (let [host (subs authority (inc (or (str/last-index-of authority "@") -1)))]
      (.toLowerCase ^String (str/replace host #":\d*$" "") java.util.Locale/ROOT))))

(defn ^{:stratum 0} inherited-env-config?
  "True when `env`, the environment the retry would start from, already
   carries git config (GIT_CONFIG_COUNT or GIT_CONFIG_PARAMETERS). The
   retry's own GIT_CONFIG_COUNT would replace the first and be followed by
   the second, so the retry would not run under the config the probes saw."
  [env]
  (boolean (or (get env "GIT_CONFIG_COUNT")
               (get env "GIT_CONFIG_PARAMETERS"))))

(defn ^{:stratum 0} rewrite-prefixes
  "Values of the url.<base>.insteadOf / pushInsteadOf rules in `git config
   --list` output lines."
  [config-lines]
  (keep #(nth (re-matches #"url\..*\.(?:push)?insteadof=(.*)" %) 1 nil) config-lines))

(defn ^{:stratum 0} basic-auth-header
  "HTTP header carrying `token` as Basic x-access-token:<token>, the form
   GitHub accepts for app and personal tokens."
  [token]
  (str "Authorization: Basic "
       (.encodeToString (java.util.Base64/getEncoder)
                        (.getBytes (str "x-access-token:" token) "UTF-8"))))

(defn ^{:stratum 0} remote-urls
  "The URLs in OUTPUT, `git remote -v` output: a line per URL, the
   remote's name, a tab, the URL after insteadOf and pushInsteadOf, and
   (fetch) or (push). nil when a line has another form, a name or URL
   with whitespace included: gh splits each line on whitespace, so it
   could read another URL from that line."
  [output]
  (let [urls (map #(second (re-matches #"\S+\t(\S+) \((?:fetch|push)\)" %))
                  (remove str/blank? (str/split-lines (str output))))]
    (when (every? some? urls) urls)))

(defn ^{:stratum 0} carried-token
  "The token string a host command's GITHUB-TOKEN argument carries: the
   argument when it is a string, else nil, for `withheld` as for nil."
  [github-token]
  (when (string? github-token) github-token))

(def ^{:stratum 0} origin-target-argv
  "The read of the keys that decide whether `git push origin` goes to
   origin's URL: `remote.origin.url`, and `remotes.origin`, a remote
   group named origin, which a push by name can go to in place of the
   URL, by git version (`git remote get-url` and `git ls-remote` still
   read the URL). git prints each
   match as its key, lowercased apart from a subsection, a space and its
   value, and exits 1 with nothing on stderr when neither key is set."
  ["git" "config" "--get-regexp" "^(remotes\\.origin|remote\\.origin\\.url)$"])

(def ^{:stratum 0} push-url-argv
  "git command printing every URL a push to origin goes to, one per line,
   after any insteadOf or pushInsteadOf rewrite."
  ["git" "remote" "get-url" "--push" "--all" "origin"])

(defn ^{:stratum 0} origin-target-refusal
  "Nil when R, the `exec!`-shaped result of `origin-target-argv`, shows
   a configured URL for origin and no remote group named origin. Else
   the refusal's message key: :push/origin-group when a line sets
   `remotes.origin`, whatever its value; :push/origin-unconfigured when
   neither key is set, or the last `remote.origin.url` is empty, which
   clears the URLs before it; :push/origin-config-unread when the read
   failed with an error or was stopped. A value holding a newline prints
   as a line of its own; only the two keys print and the last line is
   the last value's, so such a line can only add a refusal."
  [r]
  (let [lines      (str/split-lines (str (:output r)))
        [k v]      (str/split (str (last lines)) #" " 2)
        key-of     #(first (str/split % #" " 2))]
    (cond
      (or (:timed-out? r) (:interrupted? r))           :push/origin-config-unread
      (not (result/succeeded? r))                      (if (str/blank? (:error r))
                                                         :push/origin-unconfigured
                                                         :push/origin-config-unread)
      (some #(= "remotes.origin" (key-of %)) lines)    :push/origin-group
      (or (not= "remote.origin.url" k) (str/blank? v)) :push/origin-unconfigured)))

(defn ^{:stratum 0} origin-refusal
  "The failure of a command refused by `push-target-refusal`'s [K R],
   with :refusal naming the failure type: :origin-group,
   :origin-unconfigured, :origin-config-unread or
   :origin-percent-encoded. When R, the read refused on, was stopped at
   its deadline or interrupted, its :timed-out?, :interrupted? and
   :anomaly are kept."
  [[k r]]
  (result/shell-failure (msg/t k) (merge {:refusal (keyword (name k))}
                                         (select-keys r [:timed-out? :interrupted? :anomaly]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} push-url-refusal
  "Nil when R, the `exec!`-shaped result of `push-url-argv`, lists
   origin's push URLs and none holds a `%` (`percent-encoded?`). Else
   the refusal's message key: :push/origin-percent-encoded when one
   does, :push/origin-config-unread when the read failed or was stopped."
  [r]
  (cond
    (or (:timed-out? r) (:interrupted? r) (not (result/succeeded? r))) :push/origin-config-unread
    (some percent-encoded? (str/split-lines (str (:output r))))          :push/origin-percent-encoded))

(def ^{:stratum 1} withheld-token-env
  "GH_TOKEN and GITHUB_TOKEN set empty, which gh reads as unset, with
   GH_REPO cleared (`cleared-repo-env`): the environment of a command
   whose token the check before it withheld, so neither the pipeline's
   token nor one the environment holds goes with it."
  (assoc cleared-repo-env "GH_TOKEN" "" "GITHUB_TOKEN" ""))

(defn ^{:stratum 1} token-env
  "Environment for a command carrying TOKEN, or nil with none: GH_TOKEN,
   with GH_REPO cleared (`cleared-repo-env`)."
  [token]
  (when token (assoc cleared-repo-env "GH_TOKEN" token)))

(defn ^{:stratum 1} login-host
  "The host gh keeps the login for URL, whose host is HOST, under:
   github.com for ssh.github.com, GitHub's SSH endpoint on port 443, as
   gh's own remote parsing maps it; else HOST. nil for an SSH address
   (`ssh-address?`) on a host other than github.com: gh reads that host
   through the user's ssh config, where it can be a Host alias for
   another host, so no one host names its login. For gh's login check
   only: the token's host stays HOST."
  [url host]
  (let [host (get {"ssh.github.com" trusted-host} host host)]
    (when (or (= trusted-host host) (not (ssh-address? url))) host)))

(defn ^{:stratum 1} url-host
  "The lowercased host of URL, for a form `https-url` reads and for an
   scp-like `host:path` with no user and a host of two or more characters
   (one letter is a Windows drive), or nil: for any other form, for a host
   with characters a DNS name does not have, since gh is given it as an
   argument, and for a URL with a scheme whose host `https-url` and
   `authority-host` read differently, as when a ?, # or \\ comes before an
   @, for a remote-helper address, `<transport>::<address>`, which git
   hands to `git-remote-<transport>` and which names no host here, and for
   an address that holds a `%` (`percent-encoded?`)."
  [url]
  (let [[https-host] (https-url url)
        authority    (authority-host url)
        host (cond
               authority  (when (= https-host authority) https-host)
               https-host https-host
               :else (when-let [[_ scp-host] (re-matches #"([^@/:\\]{2,}):(?!//).+" (str url))]
                       (.toLowerCase ^String scp-host java.util.Locale/ROOT)))]
    (when (and host
               (not (percent-encoded? url))
               (re-matches #"[a-z0-9][a-z0-9.-]*" host)
               (not (re-find #"^[A-Za-z0-9][A-Za-z0-9+.-]*::" (str url))))
      host)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} host-token-env
  "The environment a host gh or git call starts from for its
   GITHUB-TOKEN argument: `withheld-token-env` for `withheld`, so gh uses
   its stored login for the host and neither GH_TOKEN nor GITHUB_TOKEN
   from the process environment goes; `token-env` for a token; nil for
   nil, which leaves the process environment as it is."
  [github-token]
  (if (= withheld github-token)
    withheld-token-env
    (token-env (carried-token github-token))))

(defn ^{:stratum 2} push-target-refusal
  "[message key, read] of the first refusal from the reads of where `git push
   origin` goes, each made with RUN, a fn of an argv returning an
   `exec!`-shaped result, else nil: `origin-target-argv`, judged by
   `origin-target-refusal`, then, only when that allows the push,
   `push-url-argv`, judged by `push-url-refusal`."
  [run]
  (let [keys-r (run origin-target-argv)]
    (if-let [k (origin-target-refusal keys-r)]
      [k keys-r]
      (let [urls-r (run push-url-argv)]
        (some-> (push-url-refusal urls-r) (vector urls-r))))))

(defn ^{:stratum 2} retry-plan
  "Decide whether origin may get the token, for the push retry and, read
   again right before it, for each command that would carry it
   (`git/origin-token-plan`). `configured` are origin's push targets
   as written (remote.origin.pushurl values when `pushurl?`, else
   remote.origin.url values); `effective` is what git pushes to
   (`git remote get-url --push --all origin`); `config` is `git config
   --list` output (nil when it could not be read); `env-config?` is
   `inherited-env-config?`.

   Returns {:env <environment>} for the plain case, else {:skip <message
   key>} naming why no credential is sent. The plain case has one target,
   on github.com as both `https-url` and `url-host` read it: the first push
   goes to the URL as written, so a host they read differently, as in
   https://a.example?@github.com/o/r, gets nothing. The env clears inherited
   http.<url>.extraHeader values for the exact push URL, adds the token
   header there, and for an SSH URL adds a rule sending that one configured
   URL over HTTPS (pushInsteadOf for a url, insteadOf for a pushurl, which
   pushInsteadOf does not reach). No existing rule matches the URL, so
   that rule cannot tie."
  [{:keys [configured effective pushurl? config env-config?]} token]
  (let [target      (first effective)
        [host https] (https-url target)]
    (cond
      env-config?                                   {:skip :push/token-retry-env-config}
      (not= 1 (count configured) (count effective)) {:skip :push/token-retry-not-single-target}
      (or (nil? config)
          (not= target (first configured))
          (some #(str/starts-with? target %) (rewrite-prefixes config)))
      {:skip :push/token-retry-rewritten}
      (not= trusted-host host (url-host target))    {:skip :push/token-retry-untrusted-host}
      :else
      (let [entries (cond-> [[(str "http." https ".extraHeader") ""]
                             [(str "http." https ".extraHeader") (basic-auth-header token)]]
                      (not= https target)
                      (conj [(str "url." https (if pushurl? ".insteadOf" ".pushInsteadOf")) target]))]
        {:env (reduce-kv (fn [env i [k v]]
                           (assoc env (str "GIT_CONFIG_KEY_" i) k (str "GIT_CONFIG_VALUE_" i) v))
                         {"GIT_CONFIG_COUNT" (str (count entries))}
                         entries)}))))

(defn ^{:stratum 2} url-repository
  "The repository URL names, in gh's `<host>/<owner>/<repo>` form, or nil.
   The host is `url-host`'s as `login-host` maps it: ssh.github.com is
   github.com, and an SSH address on another host gives nil. The path is
   the one `https-url` reads, or an scp-like `host:path`'s, and must be
   `<owner>/<repo>` with an optional .git and /: the owner letters,
   digits, - and _ (a managed user's login holds one), starting with a
   letter or digit; the repository letters,
   digits and . _ -, and not . or .., which name no repository."
  [url]
  (let [host (some->> (url-host url) (login-host url))
        path (if-let [[_ https] (https-url url)]
               (second (re-matches #"https://[^/]+/(.*)" https))
               (second (re-matches #"[^@/:\\]{2,}:(?!//)/?(.*)" (str url))))]
    (when-let [[_ owner repo] (and host (re-matches #"([A-Za-z0-9][A-Za-z0-9_-]*)/([A-Za-z0-9._-]+?)(?:\.git)?/?"
                                                    (str path)))]
      (when-not (#{"." ".."} repo)
        (str host "/" owner "/" repo)))))
