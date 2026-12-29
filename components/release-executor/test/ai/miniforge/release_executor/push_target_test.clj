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
(ns ai.miniforge.release-executor.push-target-test
  "The reads of where `git push origin` goes, judged from git's replies:
   `push-auth/origin-target-refusal`, `push-auth/push-url-refusal` and
   `push-auth/push-target-refusal`, which runs them in order."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.result :as result]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-origin-target-refusal-reads-the-url-and-group-keys
  (doseq [[given r expected]
          [["a URL and no group" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git"}) nil]
           ["a group naming another remote" (result/shell-success {:output "remotes.origin other\nremote.origin.url https://github.com/o/r.git"}) :push/origin-group]
           ["a group that names only origin" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git\nremotes.origin origin"}) :push/origin-group]
           ["a group with an empty value" (result/shell-success {:output "remotes.origin\nremote.origin.url https://github.com/o/r.git"}) :push/origin-group]
           ["neither key (git exits 1, nothing on stderr)" (result/shell-failure "") :push/origin-unconfigured]
           ["a URL, then an empty URL, which clears it" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git\nremote.origin.url "}) :push/origin-unconfigured]
           ["a URL key with no value" (result/shell-success {:output "remote.origin.url"}) :push/origin-unconfigured]
           ["a URL value holding a newline that prints a group line" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git\nremotes.origin other"}) :push/origin-group]
           ["a URL value holding a newline and other text" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git\nmore"}) :push/origin-unconfigured]
           ["a read that failed with an error" (result/shell-failure "fatal: bad config line 3") :push/origin-config-unread]
           ["a read stopped at its deadline" (result/shell-failure "" {:timed-out? true}) :push/origin-config-unread]
           ["a read interrupted" (result/shell-failure "" {:interrupted? true}) :push/origin-config-unread]]]
    (testing (str "given " given " → " (or expected "no refusal"))
      (is (= expected (push-auth/origin-target-refusal r))))))

(deftest ^{:stratum 0} test-push-url-refusal-refuses-a-percent-or-an-unread-url
  (doseq [[given r expected]
          [["one https URL" (result/shell-success {:output "https://github.com/o/r.git"}) nil]
           ["two URLs, neither with a %" (result/shell-success {:output "git@github.com:o/r.git\nhttps://github.com/o/r.git"}) nil]
           ["a URL with a % in its path" (result/shell-success {:output "https://github.com/o/r%2Fx.git"}) :push/origin-percent-encoded]
           ["a second URL with a % in its userinfo" (result/shell-success {:output "https://github.com/o/r.git\nhttps://u%40x@github.com/o/r.git"}) :push/origin-percent-encoded]
           ["a read that failed" (result/shell-failure "error: No such remote 'origin'") :push/origin-config-unread]
           ["a read stopped at its deadline" (result/shell-failure "" {:timed-out? true}) :push/origin-config-unread]]]
    (testing (str "given " given " → " (or expected "no refusal"))
      (is (= expected (push-auth/push-url-refusal r))))))

(deftest ^{:stratum 0} test-push-target-refusal-reads-the-push-urls-only-after-the-keys-allow-the-push
  (doseq [[given keys-r urls-r expected reads]
          [["a group" (result/shell-success {:output "remotes.origin other"}) nil
            :push/origin-group [push-auth/origin-target-argv]]
           ["a URL and plain push URLs" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git"})
            (result/shell-success {:output "https://github.com/o/r.git"})
            nil [push-auth/origin-target-argv push-auth/push-url-argv]]
           ["a URL and a push URL with a %" (result/shell-success {:output "remote.origin.url https://github.com/o/r.git"})
            (result/shell-success {:output "https://github.com/o/r%41.git"})
            :push/origin-percent-encoded [push-auth/origin-target-argv push-auth/push-url-argv]]]]
    (testing (str "given " given " → " (or expected "no refusal") ", after " (count reads) " read(s)")
      (let [ran (atom [])
            run (fn [argv] (swap! ran conj argv) (if (= push-auth/origin-target-argv argv) keys-r urls-r))]
        (is (= expected (first (push-auth/push-target-refusal run))))
        (is (= reads @ran))))))

(deftest ^{:stratum 0} test-origin-refusal-names-the-failure-type
  (doseq [k [:push/origin-group :push/origin-unconfigured :push/origin-config-unread :push/origin-percent-encoded]]
    (testing (str "given " k " → a failure with its message and :refusal " (keyword (name k)))
      (let [r (push-auth/origin-refusal [k {:exit 1}])]
        (is (not (result/succeeded? r)))
        (is (= (msg/t k) (:error r)))
        (is (= (keyword (name k)) (:refusal r)))))))
