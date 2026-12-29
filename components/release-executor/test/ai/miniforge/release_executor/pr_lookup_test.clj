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
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} parse-lookup-test
  (testing "no PRs"
    (is (nil? (pr-lookup/parse-lookup "o/r" "")))
    (is (nil? (pr-lookup/parse-lookup "o/r" nil))))
  (testing "one PR"
    (is (= {:pr-number 7 :pr-url "https://github.com/o/r/pull/7" :pr-state "OPEN"
            :pr-head-sha "abc" :pr-base nil :pr-created-at nil}
           (pr-lookup/parse-lookup "o/r" "7\thttps://github.com/o/r/pull/7\tOPEN\tabc\to\tr\tfalse\n"))))
  (testing "given a line with its base and createdAt → both are read"
    (is (= {:pr-base "main" :pr-created-at "2026-12-29T11:00:00Z"}
           (select-keys (pr-lookup/parse-lookup
                         "o/r" "7\thttps://github.com/o/r/pull/7\tOPEN\tabc\to\tr\tfalse\tmain\t2026-12-29T11:00:00Z\n")
                        [:pr-base :pr-created-at]))))
  (testing "open before merged before closed, newest first within a state"
    (is (= 9 (:pr-number (pr-lookup/parse-lookup
                          "o/r"
                          (str "10\thttps://x/pull/10\tCLOSED\ta\to\tr\tfalse\n"
                               "9\thttps://x/pull/9\tMERGED\tb\to\tr\tfalse\n"
                               "8\thttps://x/pull/8\tMERGED\tc\to\tr\tfalse\n")))))
    (is (= 3 (:pr-number (pr-lookup/parse-lookup
                          "o/r"
                          (str "5\thttps://x/pull/5\tCLOSED\ta\to\tr\tfalse\n"
                               "3\thttps://x/pull/3\tOPEN\tb\to\tr\tfalse\n"))))))
  (testing "lines that are not a PR are ignored"
    (is (nil? (pr-lookup/parse-lookup "o/r" "warning: something\nabc\tdef\tOPEN\n")))))

(deftest ^{:stratum 0} parse-lookup-takes-only-the-push-repositorys-pr-test
  (let [line    (fn [n state login repo-name fork?]
                  (str n "\thttps://github.com/o/r/pull/" n "\t" state "\tsha-" n "\t" login "\t" repo-name
                       "\t" fork? "\n"))
        ours    (line 5 "CLOSED" "o" "r" false)
        forked  (line 9 "OPEN" "forker" "r" true)
        sibling (line 7 "OPEN" "o" "r-release" true)
        lost    (line 8 "OPEN" "" "" true)
        others  (str forked lost sibling)
        found   (fn [repository output] (:pr-number (pr-lookup/parse-lookup repository output)))]
    (testing "given other repositories' open PRs beside the push repository's closed one → its own"
      (is (= 5 (found "o/r" (str others ours))))
      (is (= 5 (found "O/R" (str others ours))) "GitHub ignores the case of an owner and a name")
      (is (= 5 (found nil (str others ours))) "no push repository named: the base repository's"))
    (testing "given a release pushed to a fork, of another owner or the same → that fork's PR"
      (is (= 9 (found "forker/r" (str others ours))))
      (is (= 7 (found "o/r-release" (str others ours)))))
    (testing "given only other repositories' PRs → nil"
      (doseq [repository ["o/r" nil]]
        (is (nil? (found repository others)) (pr-str repository))))
    (testing "given a line without its head's repository → nil"
      (doseq [repository ["o/r" nil]]
        (is (nil? (found repository "7\thttps://github.com/o/r/pull/7\tOPEN\tabc\n")) (pr-str repository))))))

(deftest ^{:stratum 0} lookup-argv-reads-every-prs-repository-test
  (let [argv (pr-lookup/lookup-argv "mf/x" "feat/parent")
        flag (fn [f] (second (drop-while #(not= f %) argv)))]
    (is (= "mf/x" (flag "--head")))
    (testing "given a base → only PRs into it; given none → main's, the base a PR is created into then"
      (is (= "feat/parent" (flag "--base")))
      (is (= "main" (second (drop-while #(not= "--base" %) (pr-lookup/lookup-argv "mf/x" nil))))))
    (testing "given any-base → no --base, so PRs into every base"
      (is (not-any? #{"--base"} (pr-lookup/lookup-argv "mf/x" pr-lookup/any-base))))
    (is (= "all" (flag "--state")))
    (testing "other forks' PRs cannot push the branch's own past the limit"
      (is (= (str Integer/MAX_VALUE) (flag "--limit"))))
    (testing "each line ends with the head's owner, its name, whether it is a fork, its base and its createdAt"
      (is (re-find #"headRepositoryOwner,headRepository,isCrossRepository,baseRefName,createdAt$" (flag "--json")))
      (is (re-find (re-pattern (str "\\.headRepositoryOwner\\.login, \\.headRepository\\.name, \\.isCrossRepository,"
                                    " \\.baseRefName, \\.createdAt\\] \\| @tsv$"))
                   (flag "--jq"))))))

(deftest ^{:stratum 0} test-a-pr-into-another-base-counts-as-the-creation-only-when-created-after-its-record
  (let [recorded (java.time.Instant/parse "2026-12-29T12:00:00Z")
        margin   (* 5 60 1000)
        pr       (fn [base created] {:pr-base base :pr-created-at created})
        counts?  (fn [p] (pr-lookup/this-creation? p "feat/parent" recorded margin))]
    (testing "given a PR into the creation's base → it counts, whenever it was created"
      (is (counts? (pr "feat/parent" "2026-01-01T00:00:00Z")))
      (is (counts? (pr "feat/parent" nil))))
    (testing "given a PR into another base created after the record, or within the margin before it → it counts"
      (is (counts? (pr "main" "2026-12-29T12:00:01Z")))
      (is (counts? (pr "main" "2026-12-29T12:00:00.5Z")) "with a fraction of a second")
      (is (pr-lookup/this-creation? (pr "main" "2026-12-29T11:55:00.7Z") "feat/parent"
                                    (java.time.Instant/parse "2026-12-29T12:00:00.5Z") margin)
          "the fraction counts at the margin's edge")
      (is (counts? (pr "main" "2026-12-29T11:56:00Z")))
      (is (counts? (pr "main" "2026-12-29T11:55:00Z")) "at the margin's edge"))
    (testing "given a PR into another base created before the margin, with no createdAt, an unparsed one, or no
              record time → it does not count"
      (is (not (counts? (pr "main" "2026-12-29T11:54:59Z"))))
      (is (not (counts? (pr "main" nil))))
      (is (not (counts? (pr "main" "yesterday"))))
      (is (not (counts? (pr "main" ""))) "an empty createdAt")
      (is (not (counts? (pr "main" "2026-13-40T12:00:01Z"))) "a date with no such month or day")
      (is (not (counts? (pr "main" "2026-12-29T12:00:01Z and more"))) "text after the time")
      (is (false? (pr-lookup/this-creation? (pr "main" "2026-12-29T12:00:01Z") "feat/parent" nil margin))))))

(deftest ^{:stratum 0} open-url-test
  (let [ours    "https://github.com/o/r/pull/7\to\tr\tfalse"
        forked  "https://github.com/o/r/pull/8\tforker\tr\ttrue"
        lost    "https://github.com/o/r/pull/9\t\t\ttrue"
        sibling "https://github.com/o/r/pull/10\to\tr-release\ttrue"
        listed  (str sibling "\n" lost "\n" forked "\n" ours "\n")]
    (testing "given PRs from other repositories with the same branch name → the one from the push repository"
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url "o/r" listed)))
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url "O/R" listed)) "GitHub ignores case")
      (is (= "https://github.com/o/r/pull/8" (pr-lookup/open-url "forker/r" listed)))
      (is (= "https://github.com/o/r/pull/10" (pr-lookup/open-url "o/r-release" listed))))
    (testing "given no push repository → the one from the base repository"
      (is (= "https://github.com/o/r/pull/7" (pr-lookup/open-url nil listed))))
    (testing "given only other repositories' PRs, or none → nil"
      (doseq [output     [(str sibling "\n" lost "\n" forked) "" nil]
              repository ["o/r" nil]]
        (is (nil? (pr-lookup/open-url repository output)) (pr-str repository output))))))

(deftest ^{:stratum 0} head-ref-test
  (testing "an owner/repo URL in any push form → <owner>:<branch>"
    (doseq [url ["git@github.com:o-1/r.git"
                 "github.com:o-1/r.git"
                 "git@x:o-1/r.git"
                 "git+ssh://git@github.com/o-1/r.git"
                 "ssh://git@github.com/o-1/r.git"
                 "ssh://git@ssh.github.com:443/o-1/r.git"
                 "https://ghe.example.com:8443/o-1/r.git"
                 "https://github.com/o-1/r.git"
                 "https://github.com/o-1/r.git/"
                 "https://x-access-token@github.com/o-1/r"]]
      (is (= "o-1:mf/x" (pr-lookup/head-ref url "mf/x")) url)))
  (testing "several push URLs that name one owner → <owner>:<branch>"
    (is (= "o:mf/x" (pr-lookup/head-ref "git@github.com:o/r.git\nhttps://github.com/o/r.git\n" "mf/x")))
    (is (= "o:mf/x" (pr-lookup/head-ref "git@github.com:o/r.git\nhttps://github.com/O/r.git\n" "mf/x"))
        "GitHub ignores the case of an owner")
    (is (= "o:mf/x" (pr-lookup/head-ref "/srv/mirror/r.git\ngit@github.com:o/r.git\n" "mf/x"))))
  (testing "push URLs that name different owners → the bare branch"
    (is (= "mf/x" (pr-lookup/head-ref "git@mirror.example.com:mirror-owner/r.git\ngit@github.com:o/r.git\n"
                                      "mf/x"))))
  (testing "no owner to read → the bare branch"
    (doseq [url [nil "" "/srv/git/r.git" "file:///srv/git/r.git" "file://host/git/r.git" "C:/git/r.git" "../git/r.git"
                 "https://github.com/o/group/r.git" "https://github.com/-o/r.git"]]
      (is (= "mf/x" (pr-lookup/head-ref url "mf/x")) (pr-str url)))))

(deftest ^{:stratum 0} head-from-lookups-test
  (let [read-ok   (fn [output] {:success? true :output output :error ""})
        branch-r  (read-ok "mf/x\n")
        url-r     (read-ok "git@github.com:o/r.git\n")]
    (testing "given a branch and origin's URL → the branch, its <owner>:<branch> head and the repository"
      (is (= {:branch "mf/x" :head "o:mf/x" :repository "o/r"} (pr-lookup/head-from-lookups branch-r url-r))))
    (testing "given no branch printed (detached HEAD) → no branch, no head"
      (is (= {:branch nil :head nil :repository "o/r"} (pr-lookup/head-from-lookups (read-ok "") url-r))))
    (testing "given push URLs in any form that name one repository → it, without the .git suffix"
      (doseq [urls ["git@github.com:o/r.git\nhttps://github.com/o/r\n" "ssh://git@github.com/o/r.git/"
                    "/srv/mirror/r.git\ngit@github.com:o/r.git\n"]]
        (is (= "o/r" (:repository (pr-lookup/head-from-lookups branch-r (read-ok urls)))) urls)))
    (testing "given an SSH URL with no user, or a managed user's fork → that repository"
      (doseq [[url repository] [["github.com:forker/r.git\n" "forker/r"] ["git@github.com:dev_corp/r.git\n" "dev_corp/r"]]]
        (is (= repository (:repository (pr-lookup/head-from-lookups branch-r (read-ok url)))) url)))
    (testing "given push URLs that differ in letter case alone → one repository, as first written"
      (is (= "forker/r" (:repository (pr-lookup/head-from-lookups
                                      branch-r (read-ok "git@github.com:forker/r.git\nhttps://github.com/Forker/R\n"))))))
    (testing "given push URLs that name several repositories, or none → no repository"
      (doseq [urls ["git@github.com:o/r.git\ngit@github.com:o/r-mirror.git\n" "/srv/git/r.git" ""]]
        (is (nil? (:repository (pr-lookup/head-from-lookups branch-r (read-ok urls)))) (pr-str urls))))
    (testing "given a push URL that holds a %, alone or beside one that names a repository → {:stopped <a
              failure saying so>}: gh does not start"
      (doseq [urls ["https://github.com/o/my%2Dr.git" "ssh://git@github.com/o/my%2Dr.git" "git@github.com:o/my%2Dr.git"
                    "git@github.com:o/r.git\nhttps://github.com/o/my%2Dr.git\n" "https://u%40x@github.com/o/r.git"]]
        (let [{:keys [stopped] :as head} (pr-lookup/head-from-lookups branch-r (read-ok urls))]
          (is (= [:stopped] (keys head)) urls)
          (is (false? (:success? stopped)) urls)
          (is (= (msg/t :pr/push-url-encoded) (:error stopped)) urls))))
    (testing "given an interrupted or timed-out lookup → {:stopped <that result>}"
      (let [interrupted {:success? false :output "" :error "cancelled" :interrupted? true}
            timed-out   {:success? false :output "" :error "deadline" :timed-out? true}]
        (is (= {:stopped interrupted} (pr-lookup/head-from-lookups interrupted url-r)))
        (is (= {:stopped timed-out} (pr-lookup/head-from-lookups branch-r timed-out)))))))
