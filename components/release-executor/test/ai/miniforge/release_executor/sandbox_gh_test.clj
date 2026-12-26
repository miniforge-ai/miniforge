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
   the recorded repository with -R."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox-gh-support
    :refer [auth-cmd ceiling dir ok recording-exec token token-env]]
   [ai.miniforge.release-executor.sandbox.gh :as gh]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repository
  "The repository the executor recorded at acquire, in gh's -R form."
  "github.com/o/r")

(def ^{:stratum 0} ^:private edit-cmd
  "A gh command about one repository."
  "gh pr edit 7")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private outside
  "The gh keys of an executor whose gh commands run outside the workspace,
   naming the repository it recorded at acquire."
  {:gh/outside-workspace? true :gh/repository repository})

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
                       "github.com/o/$(id)"]]
      (let [calls (atom [])
            r     (gh/run-against-repository (recording-exec calls []) edit-cmd
                                             (assoc outside :gh/repository malformed))]
        (is (= (result/shell-failure (msg/t :gh/repository-unknown) {:type :gh-repository-unknown}) r)
            (pr-str malformed))
        (is (empty? @calls) (pr-str malformed))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.sandbox-gh-test))
