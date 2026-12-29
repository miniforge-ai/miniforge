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
(ns ai.miniforge.pr-lifecycle.fix-target-url
  "The address git uses for a URL on its command line, by the config's url
   rules (url.<base>.insteadOf, url.<base>.pushInsteadOf), and the parts of
   an address the fix loop compares. git applies one rule: the one whose
   value is the longest prefix of the URL, and on a tie that of the base
   whose first value of that variable came first in the config. A push
   takes its pushInsteadOf rule when one applies, else the insteadOf one."
  (:require
   [ai.miniforge.pr-lifecycle.branch-rebase.remote-address :as remote-address]
   [clojure.string :as str])
  (:import
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} url-parts
  "{:scheme :host :port :path} of `address`, as git reads it. An https://
   or ssh:// URL, or the scp-like [user@]host:path that git reaches by ssh,
   has a lowercase :host and a numeric :port, or nil when it names none:
   every digit counts, so a port too large for a long is still a port.
   With a host, the part of the authority before its @, when it has one,
   is the userinfo: in a :// URL, the :user up to its first :, and what
   follows that : the :password, empty or not; in an scp-like address,
   which takes no :, the :user, as written.
   An authority, which runs to the first / (to the : for scp-like), names
   no host when it holds a ?, #, backslash or a character outside
   printable ASCII, or a [ or ] before an @, nor a :// one with two @ or
   a %. No address needs a ?, #, backslash, second @, bracketed user or
   character outside printable ASCII (a host outside ASCII is written in
   punycode), and git, curl and ssh do not read them alike (curl ends an
   authority at a ? or #; git's ssh transport reads an authority that
   starts with [ as a bracketed host, and drops what follows the ]). No
   authority is percent-decoded: an scp-like one holding a % is read as
   written. The host is lowercased as ASCII, whatever the default locale.
   A scheme or helper name is kept as written: git takes https, ssh and
   file only in lowercase, and runs the remote helper git-remote-<name>
   for one in another case. A path has scheme \"file\" and itself as :path,
   as does on Windows a drive path such as C:/srv/r, which git reads as a
   path there and as scp-like elsewhere (`remote-address/local-transport`).
   A file:// URL has scheme \"file\", and a :path, what follows file://,
   only when its authority is empty. Any other address has only the :scheme it
   names: a remote helper's name before ::, or the scheme before ://.
   Either name is a letter or digit, then letters, digits, +, - or .,
   as git reads them, so 192.0.2.1://o/r runs a helper, not ssh."
  [address]
  (if-let [[_ helper] (re-matches #"(?s)([A-Za-z0-9][A-Za-z0-9+.-]*)::.*" address)]
    {:scheme helper}
    (if-let [[_ scheme rest] (re-matches #"(?s)([A-Za-z0-9][A-Za-z0-9+.-]*)://(.*)" address)]
      (let [[_ authority path] (re-matches #"(?s)([^/]*)(/.*)?" rest)
            [_ user host port] (when-not (re-find #"[?#\\%]|[^\x21-\x7E]|[\[\]].*@" authority)
                                 (re-matches #"(?s)(?:([^@]*)@)?(\[[^\]]*\]|[^@:\[\]]+)(?::(\d*))?" authority))]
        (case scheme
          ("https" "ssh") (cond-> {:scheme scheme}
                            host (assoc :host (.toLowerCase ^String host Locale/ROOT) :port (some-> (not-empty port) bigint)
                                        :path (or path ""))
                            (and host user) (merge (let [[name password] (str/split user #":" 2)]
                                                     (cond-> {:user name} password (assoc :password password)))))
          "file" (cond-> {:scheme "file"} (str/starts-with? rest "/") (assoc :path rest))
          {:scheme scheme}))
      (if-let [[_ authority user host path] (when-not (remote-address/local-transport address)
                                              (re-matches #"(?s)((?:([^@/:]*)@)?(\[[^\]/]*\]|[^@/:\[\]]+)):(.*)" address))]
        (let [named? (not (re-find #"[?#\\]|[^\x21-\x7E]|[\[\]].*@" authority))]
          (cond-> {:scheme "ssh"}
            named? (assoc :host (.toLowerCase ^String host Locale/ROOT) :port nil :path path)
            (and named? user) (assoc :user user)))
        {:scheme "file" :path address}))))

(defn ^{:stratum 0} repository
  "What two addresses' `url-parts` share when they are of one repository:
   a file address's path without trailing slashes, when it has a path
   and the path holds no %; else the host, with a port other than `ports`
   gives its transport ({scheme port}), and the path without leading or
   trailing slashes or a trailing .git. Nil when the parts have neither,
   and for a file address with no path or with a % in its path.
   The comparison is for a GitHub host, the PR repository's: there an ssh
   path with a leading / and one without it (ssh://git@host/o/r,
   git@host:/o/r, git@host:o/r) name one repository, as the https path
   does. A path that starts with ~ keeps it, so ssh://git@host/~/o/r is
   not of the repository at o/r."
  [{:keys [scheme host port path]} ports]
  (cond
    (= "file" scheme) (when (and path (not (str/includes? path "%")))
                        [:file (str/replace path #"(?<=.)/+\z" "")])
    host [(cond-> host (and port (not= port (get ports scheme))) (str ":" port))
          (-> path (str/replace #"\A/+|/+\z" "") (str/replace #"\.git\z" ""))]))

(defn ^{:stratum 0} rewrite-rules
  "The url rules of `listing` (`fix-helpers/parse-listing`) for `variable`,
   \"insteadof\" or \"pushinsteadof\", as git groups them: [base prefixes]
   pairs, one per base, in the order of each base's first value. A key set
   without a value is left out; git refuses to run with one."
  [listing variable]
  (let [pattern (re-pattern (str "(?s)url\\.(.*)\\." variable))
        pairs (for [{:keys [key value]} listing
                    :let [[_ base] (re-matches pattern key)]
                    :when (and base value)]
                [base value])
        by-base (group-by first pairs)]
    (mapv (fn [base] [base (mapv second (by-base base))]) (distinct (map first pairs)))))

(defn ^{:stratum 0} rewrite
  "`url` with the longest of the `rules` prefixes it starts with replaced
   by that prefix's base, the first such prefix on a tie (`rewrite-rules`),
   or nil when it starts with none."
  [rules url]
  (when-let [[base prefix] (reduce (fn [best [_ prefix :as rule]]
                                     (if (and (str/starts-with? url prefix)
                                              (or (nil? best) (< (count (second best)) (count prefix))))
                                       rule
                                       best))
                                   nil
                                   (for [[base prefixes] rules, prefix prefixes] [base prefix]))]
    (str base (subs url (count prefix)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fetch-url
  "The address git fetches from for `url` under `listing`'s insteadOf rules."
  [listing url]
  (or (rewrite (rewrite-rules listing "insteadof") url) url))

(defn ^{:stratum 1} pushinsteadof-url
  "The address a pushInsteadOf rule of `listing` makes of `url`, or nil
   when none applies."
  [listing url]
  (rewrite (rewrite-rules listing "pushinsteadof") url))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push-url
  "The address git pushes to for `url` under `listing`'s url rules: the
   pushInsteadOf rule's when one applies, else `fetch-url`'s."
  [listing url]
  (or (pushinsteadof-url listing url) (fetch-url listing url)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (push-url [{:key "url.git@github.com:.pushinsteadof" :value "https://github.com/"}] "https://github.com/o/r")
  :leave-this-here)
