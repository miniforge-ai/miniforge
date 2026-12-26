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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.repo-address
  "A repository address as text may show it, with no credential:
   `repo-name`, used by the capsule's errors."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scp-split
  "URL, a remote with no scheme, split as git splits an scp-like
   `[user@]host:path`: [host-part path], at the first `:` after the IPv6
   brackets git allows at the start of the host (the start of URL, or
   just after its first `@[`), else at its first `:`. nil when git reads
   URL as a local path: it has no `:`, or a `/` comes before the first."
  [url]
  (let [colon (str/index-of url ":")
        slash (str/index-of url "/")]
    (when (and colon (not (and slash (< slash colon))))
      (let [open  (if (str/starts-with? url "[") 0 (some-> (str/index-of url "@[") inc))
            close (when open (str/index-of url "]" open))
            sep   (str/index-of url ":" (or close 0))]
        (when sep [(subs url 0 sep) (subs url (inc sep))])))))

(defn- ^{:stratum 0} scp-name
  "An scp-like address split by `scp-split`, as text may show it: its host
   and path, with no user (all of the host part up to its last `@`), or
   withheld. A user has no `:` or `@`, so with one the path is shown as it
   is, `@` and `:` included. With none, an `@` before the path's first `/`
   is withheld with the rest: `h:pw@host:path` reads as a password-bearing
   `user:password@host:path`, though git's host there is `h`."
  [[host-part path]]
  (let [at (str/last-index-of host-part "@")]
    (if (and (nil? at) (str/includes? (first (str/split path #"/" 2)) "@"))
      (messages/t :oci/address-withheld)
      (str (if at (subs host-part (inc at)) host-part) ":" path))))

(defn ^{:stratum 0} url-name
  "The part after `<scheme>://` of a URL, REST, as text may show it: its
   host and path, with no userinfo, query or fragment. The authority is
   REST up to its first `/`, read before any query or fragment is cut,
   and its userinfo runs through its last `@`. A `?` or `#` before that
   `@` makes parsers disagree on where the userinfo ends (git's ssh
   parser reads neither as a mark), so the address is withheld. git's
   HTTP transport takes https:/// as https://, so for a scheme other than
   file a slash before the authority is dropped with the userinfo; a
   file:/// path keeps its own. An authority that still holds `%40` after
   its userinfo, before any query or fragment is cut, is withheld: git
   decodes percent escapes in an ssh:// URL before it reads the user, so
   the `%40` can end a password."
  [scheme rest]
  (let [[_ lead authority path] (re-matches (if (= "file" scheme)
                                              #"(?s)()([^/]*)(.*)"
                                              #"(?s)(/?)([^/]*)(.*)")
                                            rest)
        at   (str/last-index-of authority "@")
        mark (some->> [(str/index-of authority "?") (str/index-of authority "#")] (remove nil?) seq (apply min))
        host (if at (subs authority (inc at)) authority)]
    (if (or (and at mark (< mark at))
            (re-find #"(?i)%40" host))
      (messages/t :oci/address-withheld)
      (first (str/split (str (when-not at lead) host path) #"[?#]" 2)))))

(def ^{:stratum 0} url-schemes
  "The schemes of git's own transports, whose URLs carry a credential in
   the userinfo, query or fragment that `url-name` drops. git compares a
   URL's scheme with these as written, so `SSH://` or `HTTPS://` is not
   one of them, and it hands any other scheme's URL to a remote helper,
   which reads it in a form of its own."
  #{"http" "https" "ftp" "ftps" "ssh" "git+ssh" "ssh+git" "git" "file"})

(defn ^{:stratum 0} single-line
  "S with each control character and Unicode line or paragraph separator
   written as its \\uXXXX escape, so a name shown in an error stays on one
   line and cannot move the terminal's cursor."
  [s]
  (str/replace s #"[\p{Cc}\u2028\u2029]" (fn [m] (format "\\u%04X" (int (.charAt ^String m 0))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} shown-name
  "REPO-URL as text may show it, with no credential. A URL with a scheme
   in `url-schemes`, in the same case, shows its host and path, with no
   scheme, userinfo, query or fragment (`url-name`); with another scheme,
   which git, like this, lets start with a digit, it shows its scheme and
   the rest withheld. A remote-helper address, `<transport>::<address>`,
   shows its transport and the address withheld: git passes the address
   to the helper as it is, so any part of it can hold a credential. An
   scp-like `[user@]host:path` shows as `scp-name` gives it, and a local
   path as it is: `@`, `?` and `#` are literal in both. `git-remote`
   strips userinfo from http(s) URLs only; an ssh:// URL can still carry
   a password, and any URL a token in its query. Each pattern matches
   across line separators."
  [repo-url]
  (let [url    (str repo-url)
        helper (re-matches #"(?s)([A-Za-z0-9][A-Za-z0-9+.-]*)::(.*)" url)
        scheme (re-matches #"(?is)([a-z0-9][a-z0-9+.-]*)://(.*)" url)
        scp    (scp-split url)]
    (cond
      helper (str (nth helper 1) "::" (messages/t :oci/address-withheld))
      scheme (let [[_ named rest] scheme]
               (if (url-schemes named)
                 (url-name named rest)
                 (str named "://" (messages/t :oci/address-withheld))))
      scp    (scp-name scp)
      :else  url)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} repo-name
  "REPO-URL as an error may show it: `shown-name` on one line
   (`single-line`)."
  [repo-url]
  (single-line (shown-name repo-url)))
