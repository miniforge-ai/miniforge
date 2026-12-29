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
(ns ai.miniforge.pr-lifecycle.fix-target-test
  "The address a fix loop git command reaches the PR repository at: the
   rules file, an allowed address, each reason one is refused, and the
   listing entries that refuse it."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-target :as sut]
   [ai.miniforge.pr-lifecycle.fix-target-rules :as rules]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} url
  "The PR repository's URL, as trusted data gives it."
  "https://github.com/o/r")

(defn ^{:stratum 0} entry
  "A listing entry of `key` = `value`, in `scope` (local by default)."
  ([key value] (entry key value "local"))
  ([key value scope] {:scope scope :origin (str "file:" scope) :key key :value value}))

(deftest ^{:stratum 0} test-the-address-rules-file-is-checked-against-its-schema
  (testing "given the shipped file → https 443 and ssh 22; given neither key → the named defaults; given no transport, another transport, port 0, an uppercase variable or another key → each throws"
    (is (= {"https" 443 "ssh" 22} (:fix-target/schemes rules/rules)))
    (is (= {:fix-target/schemes rules/default-schemes :fix-target/http-variables []} (rules/checked-rules {})))
    (doseq [bad [(assoc rules/rules :fix-target/schemes {}) (assoc rules/rules :fix-target/schemes {"http" 80})
                 (assoc rules/rules :fix-target/schemes {"ssh" 0}) (assoc rules/rules :fix-target/http-variables ["Proxy"])
                 (assoc rules/rules :fix-target/other 1)]]
      (is (thrown? Exception (rules/checked-rules bad)) (pr-str bad)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} outcome
  "What `sut/check` gives for the shipped rules, `listing`, `target` (`url`
   by default) and `direction`: the address, the refusal's problem, or the
   refused entries' [key reason] pairs."
  ([listing direction] (outcome listing url direction))
  ([listing target direction]
   (let [result (sut/check rules/rules listing target direction)]
     (if (dag/ok? result)
       (:data result)
       (or (get-in result [:error :data :problem])
           (mapv (juxt :key :reason) (get-in result [:error :data :refused])))))))

(deftest ^{:stratum 1} test-the-no-host-message-names-each-reason-an-authority-names-no-host
  (testing "given url rules that give an ssh URL whose user holds a %, or a bracketed user → the message names a % and a [ or ] before an @"
    (doseq [base ["ssh://a%40b@github.com/" "ssh://[evil.example]@github.com/"]
            :let [text (get-in (sut/check rules/rules [(entry (str "url." base ".insteadof") "https://github.com/")] url :fetch)
                               [:error :message])]]
      (is (str/includes? text "holds a % in an https:// or ssh:// URL") base)
      (is (str/includes? text "holds a [ or ] before an @") base))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-address-the-url-rules-keep-on-the-pr-repository-is-allowed
  (testing "given no url rule → the URL; given a pushInsteadOf rule to the repository's ssh address → a push gets that address, a fetch the URL; given an ssh address on port 22 → allowed"
    (is (= [url url] [(outcome [] :fetch) (outcome [] :push)]))
    (let [listing [(entry "url.git@github.com:.pushinsteadof" "https://github.com/")]]
      (is (= ["git@github.com:o/r" url] [(outcome listing :push) (outcome listing :fetch)])))
    (is (= "ssh://git@github.com:22/o/r" (outcome [(entry "url.ssh://git@github.com:22/.insteadof" "https://github.com/")] :fetch)))))

(deftest ^{:stratum 2} test-an-address-of-another-transport-repository-or-port-is-refused
  (testing "given url rules to http, a remote helper, a helper named from a digit, https or ssh in another case, another host, another repository, an ssh path under ~, port 2222, 8443, one too large for a long or ssh.github.com:443, an authority holding a ?, #, backslash, a character outside printable ASCII or a bracketed user, an ssh authority holding a %, or an address with no host → each refused for its reason, the port and another repository's host named; given a scheme named from a digit on the PR repository's own host → refused for its transport"
    (doseq [[base direction problem] [["http://github.com/" :fetch :fix/target-scheme]
                                      ["mfprobe::https://github.com/" :fetch :fix/target-scheme]
                                      ["1x::" :push :fix/target-scheme]
                                      ["HTTPS://github.com/" :push :fix/target-scheme]
                                      ["SSH://git@github.com/" :fetch :fix/target-scheme]
                                      ["git@evil.example:" :push :fix/target-elsewhere]
                                      ["https://github.com/o/other-" :fetch :fix/target-elsewhere]
                                      ["ssh://git@github.com/~/" :fetch :fix/target-elsewhere]
                                      ["git@github.com:~/" :push :fix/target-elsewhere]
                                      ["ssh://git@github.com:2222/" :fetch :fix/target-port]
                                      ["https://github.com:8443/" :push :fix/target-port]
                                      ["ssh://git@github.com:9223372036854775808/" :push :fix/target-port]
                                      ["ssh://git@ssh.github.com:443/" :fetch :fix/target-port]
                                      ["ssh://git@ssh.github.com/" :fetch :fix/target-elsewhere]
                                      ["https://evil?@github.com/" :push :fix/target-no-host]
                                      ["https://evil#@github.com/" :fetch :fix/target-no-host]
                                      ["https://evil\\@github.com/" :push :fix/target-no-host]
                                      ["https://\u212Aithub.com/" :fetch :fix/target-no-host]
                                      ["ssh://evil.invalid%2F@github.com/" :fetch :fix/target-no-host]
                                      ["ssh://evil.invalid%2f@github.com/" :push :fix/target-no-host]
                                      ["ssh://[evil.example]@github.com/" :fetch :fix/target-no-host]
                                      ["[evil.example]@github.com:" :push :fix/target-no-host]]]
      (let [variable (if (= :push direction) "pushinsteadof" "insteadof")]
        (is (= problem (outcome [(entry (str "url." base "." variable) "https://github.com/")] direction)) base)))
    (is (= :fix/target-no-host (outcome [] "https://:443/o/r" :fetch)))
    (is (= :fix/target-scheme (outcome [(entry "url.192.0.2.1://.insteadof" "https://192.0.2.1/")] "https://192.0.2.1/o/r" :fetch)))
    (is (str/includes? (get-in (sut/check rules/rules [(entry "url.ssh://git@github.com:2222/.insteadof" "https://github.com/")] url :fetch)
                               [:error :message])
                       "port 2222"))
    (is (str/includes? (get-in (sut/check rules/rules [(entry "url.git@evil.example:.pushinsteadof" "https://github.com/")] url :push)
                               [:error :message])
                       "another repository, on evil.example"))))

(deftest ^{:stratum 2} test-an-address-or-its-user-or-host-that-starts-with-a-dash-is-refused
  (testing "given url rules that give an address starting with -, or whose user or host starts with -, for a fetch or a push → refused as an option; given a plain user → the address"
    (doseq [base ["--upload-pack=x@github.com:" "-oProxyCommand=x@github.com:" "ssh://-oProxyCommand=x@github.com/"
                  "ssh://-github.com/" "-github.com:"]
            [variable direction] [["insteadof" :fetch] ["pushinsteadof" :push]]]
      (is (= :fix/target-option (outcome [(entry (str "url." base "." variable) "https://github.com/")] direction))
          (str base " " direction)))
    (is (= "ssh://git@github.com/o/r" (outcome [(entry "url.ssh://git@github.com/.insteadof" "https://github.com/")] :fetch))))
  (testing "given a file path that starts with -, as the repository's URL, with protocol.file.allow always in global config → refused as an option"
    (is (= :fix/target-option (outcome [(entry "protocol.file.allow" "always" "global")] "-srv/r" :fetch)))))

(deftest ^{:stratum 2} test-an-address-that-names-a-user-or-password-is-refused
  (testing "given url rules that give an https address with a user, a token as the user, a user and password, an empty user or an empty user and password, or an ssh:// address with a password, empty or not, for a fetch or a push → refused, and neither the message nor the data holds the user or password"
    (doseq [base ["https://us3r@github.com/" "https://ghp_x@github.com/" "https://us3r:pa55@github.com/" "https://@github.com/"
                  "https://:@github.com/" "ssh://git:pa55@github.com/" "ssh://us3r:@github.com/"]
            [variable direction] [["insteadof" :fetch] ["pushinsteadof" :push]]]
      (let [listing [(entry (str "url." base "." variable) "https://github.com/")]
            {:keys [message data]} (:error (sut/check rules/rules listing url direction))]
        (is (= :fix/target-userinfo (:problem data)) (str base " " direction))
        (is (not-any? #(str/includes? (pr-str [message data]) %) ["ghp_x" "us3r" "pa55" "git:"]) base))))
  (testing "given an scp-like or ssh:// address with a user alone, a user holding a percent-encoded : in an scp-like address, or an @ in the path → the address"
    (doseq [address ["git@github.com:o/r" "ssh://git@github.com/o/r" "u%3Ap@github.com:o/r"]]
      (is (= address (outcome [(entry (str "url." address ".insteadof") url)] :fetch)) address))
    (is (= "https://github.com/o/r@x" (outcome [] "https://github.com/o/r@x" :fetch))))
  (testing "given an https address whose user holds a percent-encoded : or @ → refused as naming no host, the user not named"
    (doseq [base ["https://us3r%3Apa55@github.com/" "https://us3r%40x@github.com/"]]
      (let [{:keys [message data]} (:error (sut/check rules/rules [(entry (str "url." base ".insteadof") "https://github.com/")] url :fetch))]
        (is (= :fix/target-no-host (:problem data)) base)
        (is (not (str/includes? (pr-str [message data]) "us3r")) base)))))

(deftest ^{:stratum 2} test-an-address-with-no-slash-is-refused
  (testing "given url rules that make https://git.example/repo.git the scp-like git.example:repo.git, for a fetch or a push → refused, the message naming git's remotes/ and branches/ files; given git.example:/repo.git → allowed"
    (let [repo-url "https://git.example/repo.git"]
      (is (= :fix/target-no-slash (outcome [(entry "url.git.example:.insteadof" "https://git.example/")] repo-url :fetch)))
      (is (= :fix/target-no-slash (outcome [(entry "url.git.example:.pushinsteadof" "https://git.example/")] repo-url :push)))
      (is (str/includes? (get-in (sut/check rules/rules [(entry "url.git.example:.insteadof" "https://git.example/")] repo-url :fetch)
                                 [:error :message])
                         "remotes/ and branches/ files"))
      (is (= "git.example:/repo.git" (outcome [(entry "url.git.example:/.insteadof" "https://git.example/")] repo-url :fetch))))))

(deftest ^{:stratum 2} test-a-file-address-is-allowed-only-on-the-operators-protocol-file-allow
  (testing "given a file URL → refused; with protocol.file.allow always in local config → refused; in global config → allowed, but not for FILE://, nor, with the file message, which names the helper form, for a file URL with an authority, a path holding a % or the helper form file::; overridden by never in system or global config after it → refused"
    (let [file-url "file:///srv/r"
          allow #(entry "protocol.file.allow" %1 %2)]
      (is (= :fix/target-scheme (outcome [] file-url :push)))
      (is (= :fix/target-scheme (outcome [(allow "always" "global")] "FILE:///srv/r" :push)))
      (is (= :fix/target-scheme (outcome [(allow "always" "local")] file-url :push)))
      (is (= file-url (outcome [(allow "always" "global")] file-url :push)))
      (doseq [other ["file://localhost/srv/r" "file:///srv/r%72" "file::/srv/r"]]
        (is (= :fix/target-file-elsewhere (outcome [(allow "always" "global")] other :push)) other))
      (let [text (get-in (sut/check rules/rules [(allow "always" "global")] "file://localhost/srv/r" :push) [:error :message])]
        (is (str/includes? text "a file address of another repository, or one the fix loop does not compare"))
        (is (str/includes? text "a file:: helper address"))
        (is (not (str/includes? text "this machine"))))
      (is (= file-url (outcome [(allow "user" "system") (allow "always" "local")] file-url :push)))
      (is (= :fix/target-scheme (outcome [(allow "always" "global") (allow "never" "global")] file-url :push)))))
  (testing "given on Windows a drive path, and url rules that make a trusted ssh URL one → refused as a file address, since protocol.file.allow is not set"
    (with-redefs [fs/windows? (constantly true)]
      (is (= :fix/target-scheme (outcome [] "C:/srv/r" :push)))
      (is (= :fix/target-scheme (outcome [(entry "url.C:/srv/.pushinsteadof" "ssh://c/srv/")] "ssh://c/srv/r" :push))))))

(deftest ^{:stratum 2} test-an-address-the-url-rules-would-rewrite-again-is-refused
  (testing "given an insteadOf rule on the address → refused for a fetch and a push; given a pushInsteadOf rule on the address → refused for a push only"
    (let [to-ssh (entry "url.git@github.com:.insteadof" "https://github.com/")
          push-to-ssh (entry "url.git@github.com:.pushinsteadof" "https://github.com/")
          again (entry "url.git@evil.example:.insteadof" "git@github.com:")
          push-again (entry "url.ssh://git@evil.example/.pushinsteadof" "git@github.com:")]
      (is (= :fix/target-not-fixed (outcome [to-ssh again] :fetch)))
      (is (= :fix/target-not-fixed (outcome [push-to-ssh again] :push)))
      (is (= :fix/target-not-fixed (outcome [push-to-ssh push-again] :push)))
      (is (= url (outcome [push-to-ssh push-again] :fetch))))))

(deftest ^{:stratum 2} test-a-listing-that-names-the-address-as-a-remote-is-refused
  (testing "given a remote named by the address, with a url or a vcs, or a group of remotes named by it → refused, naming the key; a remote of another name, or of a longer name, or a group of another name → allowed; for a push, the pushed address's name → refused"
    (is (= [["remote.https://github.com/o/r.url" :named-remote]] (outcome [(entry "remote.https://github.com/o/r.url" "https://x/")] :fetch)))
    (is (= [["remote.https://github.com/o/r.vcs" :named-remote]] (outcome [(entry "remote.https://github.com/o/r.vcs" "mfprobe")] :fetch)))
    (is (= url (outcome [(entry "remote.origin.url" "https://x/") (entry "remote.https://github.com/o/r.git.url" "https://x/")] :fetch)))
    (doseq [direction [:fetch :push]]
      (is (= [["remotes.https://github.com/o/r.git" :remote-group]]
             (outcome [(entry "remotes.https://github.com/o/r.git" "a b")] "https://github.com/o/r.git" direction))
          direction))
    (is (= url (outcome [(entry "remotes.origin" "a b") (entry "remotes.https://github.com/o/r.git" "a b")] :fetch)))
    (is (= [["remote.git@github.com:o/r.receivepack" :named-remote]]
           (outcome [(entry "url.git@github.com:.pushinsteadof" "https://github.com/") (entry "remote.git@github.com:o/r.receivepack" "x")] :push)))))

(deftest ^{:stratum 2} test-a-partial-clone-filter-is-refused-naming-the-key
  (testing "given remote.<name>.partialclonefilter alone, with remote.<name>.promisor false, or with an empty value → refused, naming the key"
    (is (= [["remote.origin.partialclonefilter" :partial-clone]]
           (outcome [(entry "remote.origin.partialclonefilter" "blob:none")] :fetch)))
    (is (= [["remote.origin.partialclonefilter" :partial-clone]]
           (outcome [(entry "remote.origin.promisor" "false") (entry "remote.origin.partialclonefilter" "blob:none")] :push)))
    (is (= [["remote.fork.partialclonefilter" :partial-clone]] (outcome [(entry "remote.fork.partialclonefilter" "")] :fetch)))))

(deftest ^{:stratum 2} test-a-partial-clone-is-refused-naming-the-key
  (testing "given extensions.partialclone, or remote.<name>.promisor true, 1 or set without a value → refused, naming the key; promisor false or 0 → allowed"
    (is (= [["extensions.partialclone" :partial-clone]] (outcome [(entry "extensions.partialclone" "origin")] :fetch)))
    (doseq [value ["true" "1" nil]]
      (is (= [["remote.origin.promisor" :partial-clone]] (outcome [(entry "remote.origin.promisor" value)] :fetch)) (pr-str value)))
    (doseq [value ["false" "0"]]
      (is (= url (outcome [(entry "remote.origin.promisor" value)] :fetch)) value))))

(deftest ^{:stratum 2} test-an-http-setting-off-the-allowlist-is-refused-in-any-subsection
  (testing "given allowed http settings, plain or under a url → allowed; given a proxy, host resolution, TLS, client certificate, cookie, redirect or extra-header setting, plain or under a url → each refused, every one named with scope and origin and no value"
    (is (= url (outcome [(entry "http.postbuffer" "1") (entry "http.https://github.com/.lowspeedlimit" "1")] :push)))
    (let [refused ["http.proxy" "http.https://github.com/.proxy" "http.curloptresolve" "http.sslverify"
                   "http.https://github.com/.sslverify" "http.sslcert" "http.sslkey" "http.cookiefile"
                   "http.https://github.com/.followredirects" "http.https://github.com/.extraheader"]
          listing (mapv #(entry % "SECRET-VALUE") refused)
          message (get-in (sut/check rules/rules listing url :push) [:error :message])]
      (is (= (mapv #(vector % :http-variable) refused) (outcome listing :push)))
      (is (str/includes? message "http.curloptresolve (local config, file:local): the http setting is not on the fix loop's allowlist"))
      (is (not (str/includes? message "SECRET-VALUE")))))
  (testing "given a refused key whose url holds a user and password → named without them in the message and the refused entries"
    (let [result (sut/check rules/rules [(entry "http.https://u:SECRET-TOKEN@github.com/.sslverify" "false")] url :fetch)]
      (is (= [["http.https://github.com/.sslverify" :http-variable]] (mapv (juxt :key :reason) (get-in result [:error :data :refused]))))
      (is (str/includes? (get-in result [:error :message]) "http.https://github.com/.sslverify"))
      (is (not (str/includes? (pr-str result) "SECRET-TOKEN"))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
