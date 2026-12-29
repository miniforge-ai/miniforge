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
(ns ai.miniforge.pr-lifecycle.fix-target-url-test
  "The address git uses for a URL under the config's url rules, and the
   parts of an address the fix loop compares."
  (:require
   [ai.miniforge.pr-lifecycle.fix-target-url :as sut]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} entry
  "A local-scope listing entry of `key` = `value`."
  [key value]
  {:scope "local" :origin "file:.git/config" :key key :value value})

(def ^{:stratum 0} ports
  "The port of each transport, as the fix-target rules' defaults give them."
  {"https" 443 "ssh" 22})

(deftest ^{:stratum 0} test-a-drive-path-is-a-path-only-on-windows
  (testing "given a drive path, on Windows → a file path; elsewhere → an scp-like address of the one-letter host"
    (is (= [{:scheme "file" :path "C:/srv/r"} {:scheme "ssh" :host "c" :port nil :path "/srv/r"}]
           (for [windows? [true false]]
             (with-redefs [fs/windows? (constantly windows?)]
               (sut/url-parts "C:/srv/r")))))))

(deftest ^{:stratum 0} test-an-address-is-read-as-git-reads-it
  (testing "given https, ssh, scp-like, file, path, remote helper and other addresses, and a helper or scheme name that starts with a digit → their transport, a scheme in another case kept as written, and for https, ssh and scp-like a lowercase host, the port (one too large for a long included) and the path; an scp-like address on an IPv4 host stays ssh; a bracketed host after a user keeps its host; with a host, the part before an @ as the user, and in a :// URL what follows its first : as the password, empty or not; an @ in the path is not a user"
    (doseq [[address parts] [["https://github.com/o/r" {:scheme "https" :host "github.com" :port nil :path "/o/r"}]
                             ["https://u:t@GitHub.com:443/o/r.git" {:scheme "https" :host "github.com" :port 443 :path "/o/r.git" :user "u" :password "t"}]
                             ["https://@github.com/o/r" {:scheme "https" :host "github.com" :port nil :path "/o/r" :user ""}]
                             ["https://:@github.com/o/r" {:scheme "https" :host "github.com" :port nil :path "/o/r" :user "" :password ""}]
                             ["ssh://u:@github.com/o/r" {:scheme "ssh" :host "github.com" :port nil :path "/o/r" :user "u" :password ""}]
                             ["ssh://u:p:q@github.com/o/r" {:scheme "ssh" :host "github.com" :port nil :path "/o/r" :user "u" :password "p:q"}]
                             ["https://github.com/o/r@x" {:scheme "https" :host "github.com" :port nil :path "/o/r@x"}]
                             ["HTTPS://github.com/o/r" {:scheme "HTTPS"}]
                             ["Ssh://git@github.com/o/r" {:scheme "Ssh"}]
                             ["ssh://git@github.com:2222/o/r" {:scheme "ssh" :host "github.com" :port 2222 :path "/o/r" :user "git"}]
                             ["ssh://git@github.com:9223372036854775808/o/r" {:scheme "ssh" :host "github.com" :port 9223372036854775808N :path "/o/r" :user "git"}]
                             ["git@GitHub.com:o/r.git" {:scheme "ssh" :host "github.com" :port nil :path "o/r.git" :user "git"}]
                             ["[::1]:o/r" {:scheme "ssh" :host "[::1]" :port nil :path "o/r"}]
                             ["git@[::1]:o/r" {:scheme "ssh" :host "[::1]" :port nil :path "o/r" :user "git"}]
                             ["ssh://git@[::1]:22/o/r" {:scheme "ssh" :host "[::1]" :port 22 :path "/o/r" :user "git"}]
                             ["file:///srv/r.git" {:scheme "file" :path "/srv/r.git"}]
                             ["file://localhost/srv/r.git" {:scheme "file"}]
                             ["file://" {:scheme "file"}]
                             ["/srv/r" {:scheme "file" :path "/srv/r"}]
                             ["./a:b" {:scheme "file" :path "./a:b"}]
                             ["ext::sh -c true" {:scheme "ext"}]
                             ["1x::o/r" {:scheme "1x"}]
                             ["192.0.2.1://o/r" {:scheme "192.0.2.1"}]
                             ["10.0.0.1:o/r" {:scheme "ssh" :host "10.0.0.1" :port nil :path "o/r"}]
                             ["http://github.com/o/r" {:scheme "http"}]
                             ["git+ssh://github.com/o/r" {:scheme "git+ssh"}]]]
      (is (= parts (sut/url-parts address)) address))))

(deftest ^{:stratum 0} test-an-authority-git-and-curl-read-apart-names-no-host
  (testing "given an https, ssh or scp-like authority holding a ?, #, backslash, a character outside printable ASCII or a [ or ] before an @, or a :// one with two @ or a % → its transport and no host"
    (doseq [address ["https://evil?@github.com/o/r" "https://evil#@github.com/o/r" "https://evil\\@github.com/o/r"
                     "https://ev il@github.com/o/r" "https://evil\u0001@github.com/o/r" "https://a@b@github.com/o/r"
                     "https://github.com?/o/r" "ssh://evil?@github.com/o/r" "evil?@github.com:o/r" "evil#x@github.com:o/r"
                     "https://bitbuc\u212Aet.org/o/r" "https://g\u0130thub.com/o/r" "https://github\u00A0.com/o/r"
                     "https://user\u00A0@github.com/o/r" "ssh://git@g\u0130thub.com/o/r" "git@bitbuc\u212Aet.org:o/r"
                     "git@github\u00A0.com:o/r" "git\u00A0@github.com:o/r" "ssh://evil.invalid%2F@github.com/o/r"
                     "ssh://evil.invalid%2f@github.com/o/r" "ssh://a%40evil.invalid@github.com/o/r"
                     "ssh://git@evil.invalid%40github.com/o/r" "ssh://a%3A1@github.com/o/r" "ssh://git@github.com%3A2222/o/r"
                     "ssh://a%5B::1%5D@github.com/o/r" "ssh://git@%5B::1%5D/o/r" "https://evil%3F@github.com/o/r"
                     "https://evil.invalid%2F@github.com/o/r" "ssh://[evil.example]@github.com/o/r"
                     "https://[evil.example]@github.com/o/r" "ssh://[a]b@github.com/o/r" "ssh://a]@github.com/o/r"
                     "[evil.example]@github.com:o/r" "x[evil.example]@github.com:o/r" "a]@github.com:o/r"]]
      (is (= {:scheme (if (str/starts-with? address "https") "https" "ssh")} (sut/url-parts address)) address)))
  (testing "given an scp-like authority holding a % → read as written, the host after the @"
    (is (= {:scheme "ssh" :host "github.com" :port nil :path "o/r" :user "evil.invalid%2F"} (sut/url-parts "evil.invalid%2F@github.com:o/r")))))

(deftest ^{:stratum 0} test-uppercase-ascii-parses-alike-in-every-default-locale
  (testing "given a tr-TR default locale, whose lowercase I is a dotless i → an uppercase host lowercased as ASCII; an uppercase scheme or helper name kept as written"
    ;; clojure.test runs one test at a time; the default locale is restored before this test returns.
    (let [before (Locale/getDefault)]
      (try
        (Locale/setDefault (Locale/forLanguageTag "tr-TR"))
        (is (= {:scheme "https" :host "github.com" :port nil :path "/o/r"} (sut/url-parts "https://GITHUB.COM/o/r")))
        (is (= "github.com" (:host (sut/url-parts "git@GITHUB.COM:o/r"))))
        (is (= {:scheme "FILE"} (sut/url-parts "FILE:///tmp/x")))
        (is (= {:scheme "GITX"} (sut/url-parts "GITX::/tmp/x")))
        (finally (Locale/setDefault before))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-two-addresses-are-of-one-repository-when-host-and-path-match
  (testing "given https, ssh and scp-like addresses of one host and path, with or without leading or trailing slashes and .git → one repository; another host or path, or a path holding a percent-encoded slash → another; file addresses compare paths; a file address with an authority, no path or a path holding a %, and a helper's → nil"
    (let [repo #(sut/repository (sut/url-parts %) ports)]
      (is (= (repo "https://github.com/o/r") (repo "git@github.com:o/r.git") (repo "git@github.com:/o/r") (repo "ssh://git@GITHUB.com/o/r/")))
      (is (not= (repo "https://github.com/o/r") (repo "https://github.com/o/r2")))
      (is (not= (repo "https://github.com/o/r") (repo "https://gitlab.com/o/r")))
      (is (not= (repo "https://github.com/o/r") (repo "ssh://git@github.com/o%2Fr")))
      (is (= (repo "file:///srv/r") (repo "/srv/r/")))
      (is (not= (repo "/srv/r.git") (repo "/srv/r")))
      (doseq [address ["file://localhost/srv/r" "file://h/srv/r" "file://" "file:///srv/r%2Fx" "/srv/r%41" "file::/srv/r"
                       "ext::sh -c true"]]
        (is (nil? (repo address)) address))
      (is (nil? (sut/repository {:scheme "file"} ports)))))
  (testing "given the transport's own port named → the same repository; another port → another"
    (let [repo #(sut/repository (sut/url-parts %) ports)]
      (is (= (repo "https://github.com/o/r") (repo "https://github.com:443/o/r") (repo "ssh://git@github.com:22/o/r")))
      (is (not= (repo "https://github.com/o/r") (repo "https://github.com:8443/o/r")))
      (is (not= (repo "https://github.com/o/r") (repo "ssh://git@github.com:2222/o/r"))))))

(deftest ^{:stratum 1} test-the-longest-prefix-rule-applies-and-the-first-base-wins-a-tie
  (testing "given insteadOf rules → the longest prefix's base; on a tie, the base whose first value came first; a dotted base; no prefix → the URL unchanged; a key without a value → ignored"
    (let [listing [(entry "url.A.insteadof" "x") (entry "url.AB.insteadof" "xy") (entry "url.N.insteadof" nil)]]
      (is (= ["ABz" "Aq" "q"] (mapv #(sut/fetch-url listing %) ["xyz" "xq" "q"]))))
    (let [listing [(entry "url.B.insteadof" "y") (entry "url.A.insteadof" "x") (entry "url.B.insteadof" "x")]]
      (is (= [["B" ["y" "x"]] ["A" ["x"]]] (sut/rewrite-rules listing "insteadof")))
      (is (= "Bfoo" (sut/fetch-url listing "xfoo"))))
    (is (= "git@github.com:o/r" (sut/fetch-url [(entry "url.git@github.com:.insteadof" "gh:")] "gh:o/r")))
    (is (nil? (sut/rewrite [] "x")))))

(deftest ^{:stratum 1} test-a-push-takes-its-pushinsteadof-rule-before-the-insteadof-one
  (testing "given a pushInsteadOf rule → a push uses it and a fetch the insteadOf one; given none → a push uses the insteadOf one; a pushInsteadOf result → not rewritten again"
    (let [listing [(entry "url.git@github.com:.pushinsteadof" "https://github.com/")
                   (entry "url.X/.insteadof" "https://github.com/")]]
      (is (= "git@github.com:o/r" (sut/push-url listing "https://github.com/o/r")))
      (is (= "X/o/r" (sut/fetch-url listing "https://github.com/o/r")))
      (is (= "X/o/r" (sut/push-url (rest listing) "https://github.com/o/r"))))
    (is (= "Pfoo" (sut/push-url [(entry "url.P.pushinsteadof" "x") (entry "url.Q.insteadof" "P")] "xfoo")))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
