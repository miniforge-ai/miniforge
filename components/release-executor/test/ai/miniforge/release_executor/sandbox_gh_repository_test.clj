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
(ns ai.miniforge.release-executor.sandbox-gh-repository-test
  "A sandbox release runs every gh PR command against origin's repository,
   `<host>/<owner>/<repo>` as -R (`pr-lookup/pinned-argv`), and does not
   claim a PR its lookup lists in another repository."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private origin-repository
  "origin's repository, as gh is given it."
  "github.com/me/r")

(defn- ^{:stratum 0} capsule
  "An executor for a capsule on feat/x, pushing to me/r, whose `gh pr list`
   prints LISTED and whose `gh pr create` prints CREATED, by default a PR in
   me/r. Records each argv in CALLS."
  [calls listed & [created]]
  (reify dag/TaskExecutor
    (executor-type [_] :mock)
    (execute! [_ _env-id command _opts]
      (swap! calls conj command)
      (let [line (if (string? command) command (str/join " " command))]
        (dag/ok {:exit-code 0 :stderr ""
                 :stdout (cond
                           (= pr-lookup/branch-argv command)                 "feat/x\n"
                           (= pr-lookup/push-url-argv command)               "https://github.com/me/r.git\n"
                           (str/starts-with? line "gh pr list")              listed
                           (str/starts-with? line "gh pr create")            (or created "https://github.com/me/r/pull/7\n")
                           (str/starts-with? line "gh pr view")              "main\n"
                           :else                                             "")})))))

(defn- ^{:stratum 0} gh-calls
  "The gh argvs among CALLS, each with its first five words."
  [calls]
  (->> calls (filter #(and (vector? %) (= "gh" (first %)))) (map #(vec (take 5 %)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-on-existing
  "create-pr! of feat/x, pushed to me/r, into BASE against origin's
   repository, where gh pr create reports a PR already exists and gh pr list
   prints LISTED, or fails with LIST-ERROR. Returns [result calls]."
  [base listed & [list-error]]
  (let [calls (atom [])
        exec  (reify dag/TaskExecutor
                (executor-type [_] :mock)
                (execute! [_ _env-id command _opts]
                  (swap! calls conj command)
                  (let [line (if (string? command) command (str/join " " command))]
                    (dag/ok (cond
                              (= pr-lookup/branch-argv command)   {:exit-code 0 :stdout "feat/x\n" :stderr ""}
                              (= pr-lookup/push-url-argv command) {:exit-code 0 :stdout "git@github.com:me/r.git\n"
                                                                   :stderr ""}
                              (str/starts-with? line "gh pr create")
                              {:exit-code 1 :stdout "" :stderr "a pull request for branch \"feat/x\" already exists"}
                              (and list-error (str/starts-with? line "gh pr list"))
                              {:exit-code 1 :stdout "" :stderr list-error}
                              (str/starts-with? line "gh pr list") {:exit-code 0 :stdout listed :stderr ""}
                              :else {:exit-code 0 :stdout "" :stderr ""})))))]
    [(sandbox/create-pr! exec "env" {:title "PR" :body "" :base-branch base :repository origin-repository} {})
     @calls]))

(defn- ^{:stratum 1} released
  "The PR step, then the body step, of a sandbox release of feat/x into main
   against origin's repository, with a degraded body, in a capsule whose
   lookup lists LISTED, and whose gh pr create prints CREATED when given:
   [state calls]."
  [listed & [created]]
  (let [calls (atom [])
        state (-> {:host-mode? false :create-pr? true :executor (capsule calls listed created) :environment-id "env"
                   :branch "feat/x" :base-branch "main" :pr-repository origin-repository
                   :release-meta {:release/pr-title "t" :release/pr-body ""}}
                  pipeline/step-create-pr
                  pipeline/step-update-pr-body)]
    [state @calls]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-sandbox-gh-pr-command-names-origin-s-repository
  (testing "given a sandbox release whose lookup lists no PR → gh lists, opens and edits the PR with -R and origin's
            repository"
    (let [[state calls] (released "")]
      (is (= 7 (:pr-number state)))
      (is (= [["gh" "pr" "list" "-R" origin-repository]
              ["gh" "pr" "create" "-R" origin-repository]
              ["gh" "pr" "edit" "-R" origin-repository]]
             (gh-calls calls)))))
  (testing "given a recorded PR's base read, and a lookup → gh reads them with -R and origin's repository"
    (let [calls (atom [])
          exec  (capsule calls "")]
      (sandbox/pr-base! exec "env" "https://github.com/me/r/pull/7" origin-repository {})
      (sandbox/find-pr! exec "env" "feat/x" "main" origin-repository {})
      (is (= [(pr-lookup/pinned-argv (pr-lookup/base-argv "https://github.com/me/r/pull/7") origin-repository)
              ["gh" "pr" "list" "-R" origin-repository]]
             [(first (filter #(= "view" (nth % 2 nil)) @calls))
              (first (gh-calls (filter #(= "list" (nth % 2 nil)) @calls)))])))))

(deftest ^{:stratum 2} test-a-sandbox-lookup-listing-a-pr-in-another-repository-does-not-claim-it
  (testing "given the lookup listing an open PR from me/r's feat/x whose URL is in up/r → the release fails as
            :pr-repository-differs naming it, keeps no PR number, and gh opens, reads and edits nothing"
    (let [[state calls] (released "7\thttps://github.com/up/r/pull/7\tOPEN\tabc\tme\tr\ttrue\n")]
      (is (= :pr-repository-differs (get-in state [:failure :type])))
      (is (re-find #"github.com/up/r/pull/7" (get-in state [:failure :message])))
      (is (nil? (:pr-number state)))
      (is (= [["gh" "pr" "list" "-R" origin-repository]] (gh-calls calls)))))
  (testing "given it listing that PR in origin's repository → it is reused, and its body edited there"
    (let [[state calls] (released "7\thttps://github.com/me/r/pull/7\tOPEN\tabc\tme\tr\tfalse\n")]
      (is (= 7 (:pr-number state)))
      (is (= [["gh" "pr" "list" "-R" origin-repository] ["gh" "pr" "edit" "-R" origin-repository]]
             (gh-calls calls))))))

(deftest ^{:stratum 2} test-a-pr-that-already-exists-is-read-back-filtered-by-base-and-head
  (let [lists (fn [calls] (filter #(and (vector? %) (= ["gh" "pr" "list"] (take 3 %))) calls))]
    (testing "given gh pr create reporting that a PR from feat/x into main exists → it is reused, found by gh pr list
              against origin's repository, into main, from feat/x, and gh pr view does not run"
      (let [[result calls] (create-on-existing "main" "https://github.com/me/r/pull/7\tme\tr\tfalse\n")]
        (is (:success? result))
        (is (= [7 "https://github.com/me/r/pull/7"] [(:pr-number result) (:pr-url result)]))
        (is (= [(pr-lookup/pinned-argv (pr-lookup/open-argv "feat/x" "main") origin-repository)] (lists calls)))
        (is (= ["gh" "pr" "list" "-R" origin-repository "--head" "feat/x" "--base" "main"]
               (subvec (first (lists calls)) 0 9)))
        (is (not-any? #(and (vector? %) (= "view" (nth % 2 nil))) calls))))
    (testing "given the branch's PR is into another base, so none is listed into release/1 → a failure naming
              release/1, and no PR"
      (let [[result calls] (create-on-existing "release/1" "")]
        (is (not (:success? result)))
        (is (nil? (:pr-number result)))
        (is (str/includes? (:error result) "release/1"))
        (is (= "release/1" (nth (first (lists calls)) 8)))))
    (testing "given an open PR listed only from another fork's feat/x → a failure"
      (is (not (:success? (first (create-on-existing "main" "https://github.com/me/r/pull/9\tforker\tr\ttrue\n")))))))
  (testing "given gh pr list failing → that failure, not the create error, and no PR"
    (let [[result] (create-on-existing "main" "" "no pull requests found")]
      (is (not (:success? result)))
      (is (nil? (:pr-number result)))
      (is (str/includes? (:error result) "no pull requests found")))))

(deftest ^{:stratum 2} test-a-pr-the-capsule-s-gh-reports-opening-outside-origin-s-repository-is-not-used
  (testing "given the capsule's gh pr create printing a PR URL in another repository → the release fails as
            :pr-repository-differs naming it, keeps no PR number, and gh edits no PR body"
    (let [[state calls] (released "" "https://github.com/up/r/pull/7\n")]
      (is (= :pr-repository-differs (get-in state [:failure :type])))
      (is (re-find #"github.com/up/r/pull/7" (get-in state [:failure :message])))
      (is (nil? (:pr-number state)))
      (is (= [["gh" "pr" "list" "-R" origin-repository] ["gh" "pr" "create" "-R" origin-repository]]
             (gh-calls calls))))))
