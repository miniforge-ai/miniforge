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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.capsule-clone-default-branch-test
  "A capsule's clone with no branch named: the remote's default, not a
   fixed \"main\"."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.repo-address :as repo-address]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repo-url "https://h/r.git")

(def ^{:stratum 0} ^:private shown-repo
  "`repo-url` as the error names it."
  "h/r.git")

(deftest ^{:stratum 0} test-the-lookup-reads-the-exact-checked-out-branch
  (testing "given the lookup's args → for-each-ref over refs/heads/, printing only HEAD's branch, without heads/"
    (is (= ["for-each-ref" "--format=%(if)%(HEAD)%(then)%(refname:lstrip=2)%(end)" "refs/heads/"]
           capsule-git/checked-out-branch-command))))

(deftest ^{:stratum 0} test-the-error-names-the-repository-by-host-and-path
  (testing "given a URL with userinfo, a query or a fragment → none of them reaches the error"
    (doseq [[url shown] [["https://h/o/r.git" "h/o/r.git"]
                         ["ssh://user:pass-4242@h/o/r.git" "h/o/r.git"]
                         ["https://h/o/r.git?access_token=tok-4242#frag" "h/o/r.git"]
                         ["git@h:o/r.git" "h:o/r.git"]
                         ["/tmp/work/origin" "/tmp/work/origin"]]]
      (let [r (capsule-git/cloned-base-branch nil (result/ok {:stdout ""}) url)]
        (is (= (messages/t :oci/default-branch-unresolved {:repo shown}) (get-in r [:error :message])) url)
        (is (= {:repo shown} (get-in r [:error :data])) url)
        (is (not (re-find #"4242|tok-|pass" (pr-str r))) url)))))

(deftest ^{:stratum 0} test-a-remote-helper-s-address-is-withheld
  (testing "given a helper wrapping a URL, or with an opaque address, which git
            passes to the helper as it is → the helper, and the address withheld"
    (doseq [[url transport] [["persistent-https::https://user:pw-4242@h/o/r.git?t=tok-4242" "persistent-https"]
                             ["foo::https://h/tok-4242/r.git" "foo"]
                             ["ext::ssh -i key-4242 h %S o/r.git" "ext"]]]
      (is (= (str transport "::" (messages/t :oci/address-withheld)) (repo-address/repo-name url)) url))))

(deftest ^{:stratum 0} test-a-url-of-another-scheme-shows-only-its-scheme
  (testing "given a scheme git hands to a remote helper, one starting with a
            digit included → the scheme, and the rest withheld"
    (doseq [[url named] [["foo://h/tok-4242/r.git" "foo"] ["1foo://user:pw-4242@h/o/r.git" "1foo"]]]
      (is (= (str named "://" (messages/t :oci/address-withheld)) (repo-address/repo-name url)) url)))
  (testing "given a scheme of git's own transports → the host and path"
    (doseq [url ["git+ssh://u:pw-4242@h/o/r.git" "ssh+git://u:pw-4242@h/o/r.git" "ftps://u:pw-4242@h/o/r.git"
                 "git://h/o/r.git"]]
      (is (= "h/o/r.git" (repo-address/repo-name url)) url)))
  (testing "given one of those schemes with a capital letter, which git does not
            match as its own and hands to a helper → the scheme, and the rest withheld"
    (doseq [[url named] [["SSH://u:pw-4242@h/o/r.git" "SSH"] ["HTTPS://h/tok-4242/r.git" "HTTPS"]
                         ["Ftps://u:pw-4242@h/o/r.git" "Ftps"] ["File:///srv/tok-4242/r.git" "File"]]]
      (is (= (str named "://" (messages/t :oci/address-withheld)) (repo-address/repo-name url)) url))))

(deftest ^{:stratum 0} test-local-and-scp-paths-keep-their-literal-characters
  (testing "given a local path with @, ? and # → the path as it is"
    (is (= "/srv/a@b/r?x#y" (repo-address/repo-name "/srv/a@b/r?x#y")))
    (is (= "a@b/r" (repo-address/repo-name "a@b/r"))))
  (testing "given an scp-like address with a user → no user, and the path
            as it is"
    (is (= "h:o/r@v2.git?x#y" (repo-address/repo-name "git@h:o/r@v2.git?x#y")))
    (is (= "h:repo@v2:archive.git" (repo-address/repo-name "git@h:repo@v2:archive.git")))))

(deftest ^{:stratum 0} test-an-scp-address-is-split-where-git-splits-it
  (testing "given no user → git's host, the part before the first `:`, and
            the path as it is"
    (is (= "h:o/r.git" (repo-address/repo-name "h:o/r.git")))
    (is (= "h:o/r@v2.git" (repo-address/repo-name "h:o/r@v2.git"))))
  (testing "given no user and an `@` before the path's first `/` → the
            address withheld, since it reads as user:password@host"
    (doseq [url ["h:repo@v2:archive.git" "user:pw-4242@h:o/r.git" "user:p@ss-4242@h:o/r.git"]]
      (is (= (messages/t :oci/address-withheld) (repo-address/repo-name url)) url)))
  (testing "given IPv6 brackets → the split at the `:` after `]`, with no
            user or password"
    (doseq [url ["[::1]:o/r.git" "git@[::1]:o/r.git" "u:pw-4242@[::1]:o/r.git"]]
      (is (= "[::1]:o/r.git" (repo-address/repo-name url)) url))))

(deftest ^{:stratum 0} test-an-address-with-a-line-separator-is-redacted-and-shown-on-one-line
  (testing "given addresses holding a newline, a carriage return, U+2028 or an
            escape → the same redaction as without one, each of those written
            as its \\uXXXX escape"
    (doseq [[url shown] [["https://user:pw-4242@h/o\n/r.git" "h/o\\u000A/r.git"]
                         ["ssh://user:pw-4242@h/o/r.git\r" "h/o/r.git\\u000D"]
                         ["https://user:pw-4242@h/o/r\u2028.git" "h/o/r\\u2028.git"]
                         ["/tmp/o\u001b[2Kr" "/tmp/o\\u001B[2Kr"]
                         ["ext::ssh -i key-4242\nh %S o/r.git"
                          (str "ext::" (messages/t :oci/address-withheld))]
                         ["user:pw-4242@h:o/r\n.git" (messages/t :oci/address-withheld)]
                         ["me-4242@h:o/r\n.git" "h:o/r\\u000A.git"]]]
      (is (= shown (repo-address/repo-name url)) (pr-str url))
      (is (not (re-find #"4242|[\n\r\u2028\u001b]" (repo-address/repo-name url))) (pr-str url)))))

(deftest ^{:stratum 0} test-a-third-slash-does-not-keep-the-userinfo
  (testing "given https:/// with userinfo, which git's HTTP transport reads as
            https:// → the host and path only"
    (doseq [url ["https:///user:pw-4242@h/o/r.git" "ssh:///user:pw-4242@h/o/r.git"]]
      (is (= "h/o/r.git" (repo-address/repo-name url)) url)))
  (testing "given file:/// with an @ in its path, in its first part or later → the path as it is"
    (doseq [path ["/srv/a@b/r.git" "/a@b/r.git"]]
      (is (= path (repo-address/repo-name (str "file://" path))) path))))

(deftest ^{:stratum 0} test-an-encoded-at-in-the-authority-withholds-the-address
  (testing "given %40 left in the authority, which git can read as the end of an
            ssh:// password → withheld"
    (doseq [url ["ssh://bob:pw-4242%40h/o/r.git" "ssh://bob%3Apw-4242%40h/o/r.git"
                 "https://pw-4242%40h/o/r.git"]]
      (is (= (messages/t :oci/address-withheld) (repo-address/repo-name url)) url)))
  (testing "given %40 before a literal @, or in the path → shown as before"
    (is (= "h/o/r.git" (repo-address/repo-name "https://bob:p%40ss-4242@h/o/r.git")))
    (is (= "h/o%40x/r.git" (repo-address/repo-name "ssh://h/o%40x/r.git"))))
  (testing "given %40 after a ? or # in the authority, with no literal @ → withheld,
            since git decodes it before it reads the user"
    (doseq [url ["ssh://bob:pw-4242#x%40h/o/r.git" "ssh://bob:pw-4242?x%40h/o/r.git"]]
      (is (= (messages/t :oci/address-withheld) (repo-address/repo-name url)) url)))
  (testing "given %40 in a query after the path's first / → shown as host and path"
    (is (= "h/o/r.git" (repo-address/repo-name "https://h/o/r.git?x=%40")))))

(deftest ^{:stratum 0} test-a-query-or-fragment-mark-before-the-userinfo-withholds-the-address
  (testing "given a ? or # in the authority before its last @, which git's ssh
            parser reads as part of the userinfo → withheld"
    (doseq [url ["ssh://bob:pw-4242#x@h/o/r.git" "https://bob:pw-4242?x@h/o/r.git"
                 "ssh:///bob:pw-4242#x@h/o/r.git"]]
      (is (= (messages/t :oci/address-withheld) (repo-address/repo-name url)) url)))
  (testing "given an @ in a query or fragment after the authority → the host and path"
    (doseq [url ["https://h/o/r.git?x=@y" "https://u:pw-4242@h/o/r.git#a@b"]]
      (is (= "h/o/r.git" (repo-address/repo-name url)) url))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unresolved?
  "True when R is the error for a clone of `repo-url` with no base branch."
  [r]
  (and (= :capsule-default-branch-unresolved (get-in r [:error :code]))
       (= (messages/t :oci/default-branch-unresolved {:repo shown-repo}) (get-in r [:error :message]))
       (= {:repo shown-repo} (get-in r [:error :data]))))

(defn- ^{:stratum 1} not-utf8?
  "True when R is the error for a clone of `repo-url` whose default
   branch name is not valid UTF-8."
  [r]
  (and (= :capsule-default-branch-not-utf8 (get-in r [:error :code]))
       (= (messages/t :oci/default-branch-not-utf8 {:repo shown-repo}) (get-in r [:error :message]))
       (= {:repo shown-repo} (get-in r [:error :data]))))

(deftest ^{:stratum 1} test-the-clone-names-a-branch-only-when-one-is-given
  (testing "given a branch → the clone checks it out"
    (is (= ["git" "clone" "--branch" "feature" "--" repo-url "/work"]
           (capsule-git/clone-command "feature" repo-url "/work"))))
  (testing "given no branch → no --branch, so the remote's HEAD decides"
    (is (= ["git" "clone" "--" repo-url "/work"]
           (capsule-git/clone-command nil repo-url "/work")))))

(deftest ^{:stratum 1} test-a-failed-branch-lookup-is-returned-as-it-is
  (testing "given a lookup that failed, such as a stopped container → its error, not a request to name a branch"
    (let [failed (result/err :container-command-failed "container c1 is not running")]
      (is (= failed (capsule-git/cloned-base-branch nil failed repo-url))))))

(deftest ^{:stratum 1} test-the-not-utf-8-refusal-gives-a-way-out-for-each-cause
  (testing "given the refusal's text → it names U+FFFD, and both ways out:
            name the branch, or rename it on the remote"
    (let [text (messages/t :oci/default-branch-not-utf8 {:repo shown-repo})]
      (is (str/includes? text "U+FFFD"))
      (is (str/includes? text "name that branch in the run"))
      (is (str/includes? text "rename the branch on the remote")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-base-branch-is-the-one-named-else-the-one-cloned
  (testing "given a named branch → it is the base, and the clone is not asked"
    (is (= (result/ok "feature") (capsule-git/cloned-base-branch "feature" nil repo-url))))
  (testing "given no name and a lookup that prints one branch → that branch"
    (is (= (result/ok "develop")
           (capsule-git/cloned-base-branch nil (result/ok {:stdout "\n\ndevelop\n\n"}) repo-url))))
  (testing "given no name and a branch ending in U+2003, which git allows →
            that exact name, not one trimmed to another branch's"
    (is (= (result/ok "release\u2003")
           (capsule-git/cloned-base-branch nil (result/ok {:stdout "\nrelease\u2003\n\n"}) repo-url))))
  (testing "given no name and a lookup that prints no branch → an error naming the repository, not \"main\""
    (is (unresolved? (capsule-git/cloned-base-branch nil (result/ok {:stdout "\n\n"}) repo-url)))))

(deftest ^{:stratum 2} test-a-default-branch-name-that-is-not-utf-8-is-refused
  (testing "given no name and a lookup printing `caf\\xe9` as a UTF-8 decode
            gives it, with U+FFFD for the byte → the not-UTF-8 error, naming
            the repository and no part of the name"
    (let [r (capsule-git/cloned-base-branch nil (result/ok {:stdout (str "caf" capsule-git/decode-replacement "\n")})
                                            repo-url)]
      (is (not-utf8? r) (pr-str r))
      (is (not (re-find #"caf" (pr-str r))))))
  (testing "given a named branch holding U+FFFD → it is the base, since it is not looked up"
    (is (= (result/ok (str "caf" capsule-git/decode-replacement))
           (capsule-git/cloned-base-branch (str "caf" capsule-git/decode-replacement) nil repo-url)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.capsule-clone-default-branch-test))
