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
   prints LISTED. Records each argv in CALLS."
  [calls listed]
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
                           (str/starts-with? line "gh pr create")            "https://github.com/me/r/pull/7\n"
                           (str/starts-with? line "gh pr view")              "main\n"
                           :else                                             "")})))))

(defn- ^{:stratum 0} gh-calls
  "The gh argvs among CALLS, each with its first five words."
  [calls]
  (->> calls (filter #(and (vector? %) (= "gh" (first %)))) (map #(vec (take 5 %)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} released
  "The PR step, then the body step, of a sandbox release of feat/x into main
   against origin's repository, with a degraded body, in a capsule whose
   lookup lists LISTED: [state calls]."
  [listed]
  (let [calls (atom [])
        state (-> {:host-mode? false :create-pr? true :executor (capsule calls listed) :environment-id "env"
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
