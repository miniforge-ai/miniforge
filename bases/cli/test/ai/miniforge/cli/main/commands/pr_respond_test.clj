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
(ns ai.miniforge.cli.main.commands.pr-respond-test
  "`pr respond` checks, before it checks anything out, that the PR's branch
   is in this repository: a fork's PR, or one gh cannot answer for, is
   refused, and a PR from this repository goes on to the checkout."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.pr-checkout :as pr-checkout]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.config.interface :as config-interface]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [babashka.process :as process]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private here
  "The directory the command runs in."
  (System/getProperty "user.dir"))

(defn- ^{:stratum 0} head
  "The PR's head as gh gives it, in a fork or not."
  [fork?]
  {:branch "feature" :commit "abc" :fork? fork?})

(defn- ^{:stratum 0} respond
  "Run `pr respond` on PR 7 when gh gives its `head`, and the checkout
   works or not (`checked-out?`), with GH_HOST, GH_REPO and git's variables
   naming another repository. Answering its comments does nothing but push.
   Returns the arguments of each checkout and push, what those variables hold
   in the checkout and while the comments are answered, the errors printed and
   the exit codes. The first exit ends the run."
  [head checked-out?]
  (let [seen  (atom {:checkouts [] :pushes [] :asked [] :errors [] :exits []})
        note! (fn [k v] (swap! seen update k conj v))
        ask   #(:out (process/sh "sh" "-c" "printf %s \"$GH_HOST/$GH_REPO $GIT_DIR$GIT_WORK_TREE\""))]
    (with-redefs [pr-checkout/gh-pr-head             (fn [_dir _pr] head)
                  pr-checkout/checkout-pr!           (fn [& call]
                                                       (note! :asked (ask))
                                                       (note! :checkouts call)
                                                       (when checked-out? "feature"))
                  pr-checkout/push!                  (fn [& call] (note! :pushes call) true)
                  pr-lifecycle/respond-to-comments!  (fn [_url _dir _run-fix push _opts]
                                                       (note! :asked @(future (ask)))
                                                       {:comments-found 1 :files-processed 1
                                                        :fixes [{:succeeded? true}] :pushed? (push)})
                  shared/exit!           (fn [code] (note! :exits code) (throw (ex-info "exit" {::exit code})))
                  display/print-error    #(note! :errors %)
                  display/print-info     (constantly nil)
                  config-interface/user-config-requires-governed? (constantly false)]
      (try (binding [process/*defaults* (assoc process/*defaults*
                                                 :env (assoc (into {} (System/getenv)) "GIT_DIR" "/else/.git")
                                                 :extra-env {"GH_HOST" "example.com" "GH_REPO" "else/r" "GIT_WORK_TREE" "/else"})]
             (pr/pr-respond-cmd {:url "https://github.com/o/r/pull/7" :execution-mode :local}))
           (catch clojure.lang.ExceptionInfo e
             (when-not (::exit (ex-data e)) (throw e)))))
    @seen))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-fork-pr-is-refused-before-checkout-test
  (testing "given a PR whose branch is in a fork → it is refused and nothing is checked out"
    (let [{:keys [checkouts errors exits]} (respond (head true) true)]
      (is (= [] checkouts))
      (is (= [1] exits))
      (is (str/includes? (first errors) "comes from a fork"))))
  (testing "given gh fails → the PR is refused and nothing is checked out"
    (let [{:keys [checkouts errors exits]} (respond nil true)]
      (is (= [] checkouts))
      (is (= [1] exits))
      (is (str/includes? (first errors) "could not tell")))))

(deftest ^{:stratum 1} a-pr-of-this-repository-is-checked-out-and-pushed-with-hooks-off-test
  (let [pr       {:owner "o" :repo "r" :number 7}
        checkout [here pr (head false)]]
    (testing "given a PR of this repository → pr-checkout checks out its branch and pushes it, and each step asks about this repository"
      (is (= {:checkouts [checkout] :pushes [checkout] :asked ["github.com/o/r " "github.com/o/r "] :errors [] :exits []}
             (respond (head false) true))))
    (testing "given a checkout that fails → exit 1, and nothing is pushed"
      (is (= {:checkouts [checkout] :pushes [] :asked ["github.com/o/r "] :errors ["Failed to checkout PR branch"] :exits [1]}
             (respond (head false) false))))))
