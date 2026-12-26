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
(ns ai.miniforge.release-executor.pr-lookup-test
  (:require
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} parse-lookup-test
  (testing "no PRs"
    (is (nil? (pr-lookup/parse-lookup "o:mf/x" "")))
    (is (nil? (pr-lookup/parse-lookup "o:mf/x" nil))))
  (testing "one PR"
    (is (= {:pr-number 7 :pr-url "https://github.com/o/r/pull/7" :pr-state "OPEN"
            :pr-head-sha "abc"}
           (pr-lookup/parse-lookup "o:mf/x" "7\thttps://github.com/o/r/pull/7\tOPEN\tabc\to\tfalse\n"))))
  (testing "open before merged before closed, newest first within a state"
    (is (= 9 (:pr-number (pr-lookup/parse-lookup
                          "o:mf/x"
                          (str "10\thttps://x/pull/10\tCLOSED\ta\to\tfalse\n"
                               "9\thttps://x/pull/9\tMERGED\tb\to\tfalse\n"
                               "8\thttps://x/pull/8\tMERGED\tc\to\tfalse\n")))))
    (is (= 3 (:pr-number (pr-lookup/parse-lookup
                          "o:mf/x"
                          (str "5\thttps://x/pull/5\tCLOSED\ta\to\tfalse\n"
                               "3\thttps://x/pull/3\tOPEN\tb\to\tfalse\n"))))))
  (testing "lines that are not a PR are ignored"
    (is (nil? (pr-lookup/parse-lookup "o:mf/x" "warning: something\nabc\tdef\tOPEN\n")))))

(deftest ^{:stratum 0} parse-lookup-takes-only-the-heads-own-pr-test
  (let [line   (fn [n state login fork?]
                 (str n "\thttps://github.com/o/r/pull/" n "\t" state "\tsha-" n "\t" login "\t" fork? "\n"))
        ours   (line 5 "CLOSED" "o" false)
        forked (line 9 "OPEN" "forker" true)
        lost   (line 8 "OPEN" "" true)
        found  (fn [head output] (:pr-number (pr-lookup/parse-lookup head output)))]
    (testing "given other forks' open PRs beside the head's closed one → the head's"
      (is (= 5 (found "o:mf/x" (str forked lost ours))))
      (is (= 5 (found "O:mf/x" (str forked lost ours))) "GitHub ignores the case of a login")
      (is (= 5 (found "mf/x" (str forked lost ours))) "a head that names no owner is the base repository's"))
    (testing "given a release pushed to a fork → that fork's PR, not the base repository's"
      (is (= 9 (found "forker:mf/x" (str forked lost ours)))))
    (testing "given only other forks' PRs → nil"
      (doseq [head ["o:mf/x" "mf/x"]]
        (is (nil? (found head (str forked lost))) head)))
    (testing "given a line without its head's owner → nil"
      (doseq [head ["o:mf/x" "mf/x"]]
        (is (nil? (found head "7\thttps://github.com/o/r/pull/7\tOPEN\tabc\n")) head)))))

(deftest ^{:stratum 0} lookup-argv-reads-every-prs-owner-test
  (let [argv (pr-lookup/lookup-argv "mf/x")
        flag (fn [f] (second (drop-while #(not= f %) argv)))]
    (is (= "mf/x" (flag "--head")))
    (is (= "all" (flag "--state")))
    (testing "other forks' PRs cannot push the branch's own past the limit"
      (is (= (str Integer/MAX_VALUE) (flag "--limit"))))
    (testing "each line ends with the head's owner and whether it is a fork"
      (is (re-find #"headRepositoryOwner,isCrossRepository$" (flag "--json")))
      (is (re-find #"\.headRepositoryOwner\.login, \.isCrossRepository\] \| @tsv$" (flag "--jq"))))))

(deftest ^{:stratum 0} open-url-test
  (let [ours   "https://github.com/o/r/pull/7\to\tfalse"
        forked "https://github.com/o/r/pull/8\tforker\ttrue"
        lost   "https://github.com/o/r/pull/9\t\ttrue"
        listed (str lost "\n" forked "\n" ours "\n")]
    (testing "given PRs from forks with the same branch name → the one from the head's own owner"
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url "o:mf/x" listed)))
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url "O:mf/x" listed)) "GitHub ignores the case of a login")
      (is (= "https://github.com/o/r/pull/8" (pr-lookup/open-url "forker:mf/x" listed))))
    (testing "given a head that names no owner → the one from the base repository"
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url "mf/x" listed))))
    (testing "given only other forks' PRs, or none → nil"
      (doseq [output [(str lost "\n" forked) "" nil]
              head   ["o:mf/x" "mf/x"]]
        (is (nil? (pr-lookup/open-url head output)) (pr-str head output))))))

(deftest ^{:stratum 0} head-ref-test
  (testing "an owner/repo URL in any push form → <owner>:<branch>"
    (doseq [url ["git@github.com:o-1/r.git"
                 "ssh://git@github.com/o-1/r.git"
                 "https://github.com/o-1/r.git"
                 "https://github.com/o-1/r.git/"
                 "https://x-access-token@github.com/o-1/r"]]
      (is (= "o-1:mf/x" (pr-lookup/head-ref url "mf/x")) url)))
  (testing "several push URLs that name one owner → <owner>:<branch>"
    (is (= "o:mf/x" (pr-lookup/head-ref "git@github.com:o/r.git\nhttps://github.com/o/r.git\n" "mf/x")))
    (is (= "o:mf/x" (pr-lookup/head-ref "/srv/mirror/r.git\ngit@github.com:o/r.git\n" "mf/x"))))
  (testing "push URLs that name different owners → the bare branch"
    (is (= "mf/x" (pr-lookup/head-ref "git@mirror.example.com:mirror-owner/r.git\ngit@github.com:o/r.git\n"
                                      "mf/x"))))
  (testing "no owner to read → the bare branch"
    (doseq [url [nil "" "/srv/git/r.git" "file:///srv/git/r.git"
                 "https://github.com/o/group/r.git" "https://github.com/-o/r.git"]]
      (is (= "mf/x" (pr-lookup/head-ref url "mf/x")) (pr-str url)))))

(deftest ^{:stratum 0} head-from-lookups-test
  (let [read-ok   (fn [output] {:success? true :output output :error ""})
        branch-r  (read-ok "mf/x\n")
        url-r     (read-ok "git@github.com:o/r.git\n")]
    (testing "given a branch and origin's URL → the branch and its <owner>:<branch> head"
      (is (= {:branch "mf/x" :head "o:mf/x"} (pr-lookup/head-from-lookups branch-r url-r))))
    (testing "given no branch printed (detached HEAD) → no branch, no head"
      (is (= {:branch nil :head nil} (pr-lookup/head-from-lookups (read-ok "") url-r))))
    (testing "given an interrupted or timed-out lookup → {:stopped <that result>}"
      (let [interrupted {:success? false :output "" :error "cancelled" :interrupted? true}
            timed-out   {:success? false :output "" :error "deadline" :timed-out? true}]
        (is (= {:stopped interrupted} (pr-lookup/head-from-lookups interrupted url-r)))
        (is (= {:stopped timed-out} (pr-lookup/head-from-lookups branch-r timed-out)))))))
