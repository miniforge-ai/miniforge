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
(ns ai.miniforge.release-executor.sandbox-gh-test
  "Release's gh commands in the sandbox (`sandbox.gh`): outside the
   workspace each runs in a fresh directory without the gh keys and names
   the recorded repository with -R; the sandbox PR operations and release
   steps run through it."
  (:require
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.sandbox-gh-support
    :refer [auth-cmd ceiling dir exit gh-calls joined ok recording-exec sandbox-executor token
            token-env]]
   [ai.miniforge.release-executor.sandbox.gh :as gh]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repository
  "The repository the executor recorded at acquire, in gh's -R form."
  "github.com/o/r")

(def ^{:stratum 0} ^:private branch
  "The release branch, the PR's head."
  "release/x")

(def ^{:stratum 0} ^:private base
  "The PR's base branch."
  "main")

(def ^{:stratum 0} ^:private env-id
  "The sandbox's environment id."
  "env-1")

(def ^{:stratum 0} ^:private pr-url
  "The URL gh prints for the PR it opens."
  "https://github.com/o/r/pull/9")

(def ^{:stratum 0} ^:private edit-cmd
  "A gh command about one repository."
  "gh pr edit 7")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private outside
  "The gh keys of an executor whose gh commands run outside the workspace,
   naming the repository it recorded at acquire."
  {:gh/outside-workspace? true :gh/repository repository})

(defn- ^{:stratum 1} pr-opts
  "create-pr!'s PR options into `base`, with EXTRA."
  [& {:as extra}]
  (merge {:title "T" :body "B" :base-branch base} extra))

(deftest ^{:stratum 1} test-a-gh-command-in-the-workspace-runs-as-given
  (testing "given opts with no :gh/outside-workspace? → the command runs once, with the opts as given"
    (let [calls (atom [])]
      (gh/run-in-temp-dir (recording-exec calls []) auth-cmd token-env)
      (gh/run-against-repository (recording-exec calls []) edit-cmd token-env)
      (is (= [[auth-cmd token-env] [edit-cmd token-env]] @calls)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-outside-the-workspace-gh-runs-in-a-fresh-directory-without-the-gh-keys
  (testing "given opts outside the workspace with a token → mktemp, gh in that directory with the
            token and git's search stopped, and no gh keys, then rm"
    (let [calls (atom [])]
      (gh/run-in-temp-dir (recording-exec calls [["mktemp" (ok dir)]]) auth-cmd (merge outside token-env))
      (is (= [["mktemp -d /tmp/mf-gh.XXXXXXXX" {}]
              [auth-cmd {:workdir dir :env {"GH_TOKEN" token "GIT_CEILING_DIRECTORIES" ceiling}}]
              [(str "rm -rf -- " dir) {}]]
             @calls)))))

(deftest ^{:stratum 2} test-a-repository-command-names-it-with-r
  (testing "given a shell string or an argv vector → -R and the repository follow it"
    (is (= (str edit-cmd " -R " repository) (gh/with-repository edit-cmd repository)))
    (is (= ["gh" "pr" "list" "-R" repository] (gh/with-repository ["gh" "pr" "list"] repository))))
  (testing "given outside the workspace → the command names the repository and runs in a fresh
            directory"
    (let [calls (atom [])]
      (gh/run-against-repository (recording-exec calls [["mktemp" (ok dir)]]) edit-cmd outside)
      (is (= [(str edit-cmd " -R " repository) dir] ((juxt first (comp :workdir second)) (second @calls))))))
  (testing "given no repository, or one that is not host/owner/repo, outside the workspace → the
            call fails, and no command runs"
    (doseq [malformed [nil "" "github.com/o" (str repository ";id") (str repository " -R x/y/z")
                       "github.com/o/$(id)" "github.com/o/." "github.com/o/.." "github.com/-o/r"]]
      (let [calls (atom [])
            r     (gh/run-against-repository (recording-exec calls []) edit-cmd
                                             (assoc outside :gh/repository malformed))]
        (is (= (result/shell-failure (msg/t :gh/repository-unknown) {:type :gh-repository-unknown}) r)
            (pr-str malformed))
        (is (empty? @calls) (pr-str malformed))))))

(deftest ^{:stratum 2} test-a-repository-the-acquire-records-is-named-with-r
  (testing "given a repository starting with . or -, as the acquire records → the command names it
            with -R and runs"
    (doseq [named ["github.com/o/.github" "github.com/o/-r" "github.com/o/r.x_y-z"]]
      (let [calls (atom [])]
        (gh/run-against-repository (recording-exec calls [["mktemp" (ok dir)]]) edit-cmd
                                   (assoc outside :gh/repository named))
        (is (= (str edit-cmd " -R " named) (first (second @calls))) named)))))

(deftest ^{:stratum 2} test-a-pr-outside-the-workspace-is-opened-against-the-repository
  (testing "given a head branch outside the workspace → gh pr create runs in its own directory
            with --head and -R, and the workspace's branch and push URLs are not read"
    (let [calls (atom [])
          ex    (sandbox-executor calls [["mktemp" (exit 0 dir)]
                                         ["gh pr create" (exit 0 (str pr-url "\n"))]])
          r     (sandbox/create-pr! ex env-id (pr-opts :head-branch branch) (merge outside token-env))
          [create opts] (first (gh-calls @calls))]
      (is (= 9 (:pr-number r)))
      (is (str/ends-with? create (str "--base " base " --head " branch " -R " repository)))
      (is (= dir (:workdir opts)))
      (is (not-any? #(re-find #"--show-current|get-url" (first %)) @calls))))
  (testing "given no head branch outside the workspace → refused before any command"
    (let [calls (atom [])
          r     (sandbox/create-pr! (sandbox-executor calls []) env-id (pr-opts) outside)]
      (is (= (msg/t :pr/head-branch-required) (:error r)))
      (is (empty? @calls))))
  (testing "given gh saying the PR exists → the open PR from the head branch into the base is
            listed against the repository, and the base repository's one reused"
    (let [calls (atom [])
          ex    (sandbox-executor calls [["mktemp" (exit 0 dir)]
                                         ["gh pr create" {:exit-code 1 :stdout ""
                                                          :stderr (str "a pull request for branch \"" branch
                                                                       "\" already exists")}]
                                         ["gh pr list" (exit 0 (str "https://github.com/f/r/pull/3\tf\tr\ttrue\n"
                                                                    "https://github.com/o/r/pull/8\to\tr\tfalse\n"))]])
          r     (sandbox/create-pr! ex env-id (pr-opts :head-branch branch) outside)]
      (is (= 8 (:pr-number r)))
      (is (= [(str (joined (pr-lookup/open-argv branch base)) " -R " repository)]
             (map first (filter #(str/starts-with? (first %) "gh pr list") @calls)))))))

(deftest ^{:stratum 2} test-a-pr-in-the-workspace-takes-the-head-branch-given
  (testing "given a head branch in the workspace → the checked-out branch is not read, and --head
            names it with the owner of origin's push URLs"
    (let [calls (atom [])
          ex    (sandbox-executor calls [[(joined pr-lookup/push-url-argv) (exit 0 "git@github.com:o/r.git\n")]
                                         ["gh pr create" (exit 0 (str pr-url "\n"))]])]
      (sandbox/create-pr! ex env-id (pr-opts :head-branch branch) token-env)
      (is (not-any? #(str/includes? (first %) "--show-current") @calls))
      (is (str/ends-with? (ffirst (gh-calls @calls)) (str "--head o:" branch))))))

(deftest ^{:stratum 2} test-a-pr-in-the-workspace-reuses-the-one-from-origin-s-push-repository
  (testing "given gh saying the PR exists in the workspace → the open PR whose head is in the
            repository origin pushes to is reused, not the base repository's of that branch name"
    (let [calls (atom [])
          ex    (sandbox-executor calls [[(joined pr-lookup/push-url-argv) (exit 0 "git@github.com:o/r-release.git\n")]
                                         ["gh pr create" {:exit-code 1 :stdout ""
                                                          :stderr (str "a pull request for branch \"" branch
                                                                       "\" already exists")}]
                                         ["gh pr list" (exit 0 (str "https://github.com/up/r/pull/3\tup\tr\tfalse\n"
                                                                    "https://github.com/up/r/pull/8\to\tr-release\ttrue\n"))]])
          r     (sandbox/create-pr! ex env-id (pr-opts :head-branch branch) token-env)]
      (is (= 8 (:pr-number r)))
      (is (= [(joined (pr-lookup/open-argv branch base))]
             (map first (filter #(str/starts-with? (first %) "gh pr list") @calls)))))))

(deftest ^{:stratum 2} test-each-gh-lookup-and-edit-runs-outside-the-workspace
  (testing "given opts outside the workspace → find-pr! and edit-pr-body! name the repository,
            check-gh-auth! does not, and each runs in its own directory, removed after"
    (let [calls (atom [])
          ex    (sandbox-executor calls [["mktemp" (exit 0 dir)]])]
      (sandbox/find-pr! ex env-id branch outside)
      (sandbox/edit-pr-body! ex env-id 7 "body" outside)
      (sandbox/check-gh-auth! ex env-id outside)
      (let [[found edited checked] (gh-calls @calls)]
        (is (every? #(= dir (:workdir (second %))) [found edited checked]))
        (is (every? #(str/ends-with? (first %) (str "-R " repository)) [found edited]))
        (is (= auth-cmd (first checked)))
        (is (= 3 (count (filter #(str/starts-with? (first %) "rm -rf -- ") @calls))))))))

(deftest ^{:stratum 2} test-gh-opts-carry-the-gh-keys-the-state-took
  (testing "given a state with a token and the gh keys → gh-opts carries both, gh-exec-opts the
            token alone"
    (let [state (merge {:github-token token} outside)]
      (is (= (merge token-env outside) (core/gh-opts state)))
      (is (= token-env (core/gh-exec-opts state)))
      (is (= {} (core/gh-opts {})))))
  (testing "given a context with the gh keys → the release state takes them; without → neither"
    (is (= outside (select-keys (core/release-state {} outside {}) (keys outside))))
    (is (empty? (select-keys (core/release-state {} {} {}) (keys outside))))))

(deftest ^{:stratum 2} test-the-pr-step-names-the-release-branch-to-the-sandbox
  (testing "given a sandbox release with no PR yet → create-pr! is given the release branch as
            :head-branch, and the gh keys"
    (let [seen (atom nil)]
      (with-redefs [sandbox/find-pr!   (fn [& _] (result/shell-success {:pr nil}))
                    sandbox/create-pr! (fn [_ex _env opts exec-opts]
                                         (reset! seen [opts exec-opts])
                                         (result/shell-success {:pr-number 9 :pr-url pr-url}))]
        (pipeline/step-create-pr (merge {:create-pr? true :release-meta {:release/pr-title "T"}
                                         :base-branch base :branch branch :commit-sha "abc"
                                         :executor ::executor :environment-id env-id}
                                        outside)))
      (is (= branch (:head-branch (first @seen))))
      (is (= outside (select-keys (second @seen) (keys outside)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.sandbox-gh-test))
