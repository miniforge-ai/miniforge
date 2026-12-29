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
(ns ai.miniforge.release-executor.sandbox-temp-dir-test
  "One command run in a fresh sandbox directory (`sandbox.temp-dir`): made
   and removed by commands with no credential, and git's repository search
   stopped at its parent."
  (:require
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox-gh-support
    :refer [auth-cmd ceiling dir ok recording-exec timeout-ms token token-env]]
   [ai.miniforge.release-executor.sandbox.temp-dir :as temp-dir]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-search-stops-at-the-directory-s-posix-parent
  (testing "given a sandbox directory → git's search stops at what comes before its last /, or at / for
            one directly under /, by POSIX rules on any host"
    (doseq [[path parent] [[dir ceiling] ["/mf-gh.Ab12Cd34" "/"] ["/a/b/mf-gh.x" "/a/b"]]]
      (is (= parent (temp-dir/posix-parent path)) path)
      (is (= {"GIT_CEILING_DIRECTORIES" parent} (:env (temp-dir/in-dir-opts {} path))) path))))

(deftest ^{:stratum 0} test-a-command-runs-in-a-fresh-directory-it-removes
  (testing "given opts with a token and a deadline → mktemp with only the deadline, the command
            in the directory with the token and git's search stopped at its parent, then the
            directory removed with only the deadline"
    (let [calls (atom [])
          r     (temp-dir/run-in-fresh-dir (recording-exec calls [["mktemp" (ok (str dir "\n"))]])
                                           auth-cmd (assoc token-env :timeout-ms timeout-ms))]
      (is (result/succeeded? r))
      (is (= [["mktemp -d /tmp/mf-gh.XXXXXXXX" {:timeout-ms timeout-ms}]
              [auth-cmd {:workdir dir :timeout-ms timeout-ms
                         :env {"GH_TOKEN" token "GIT_CEILING_DIRECTORIES" ceiling}}]
              [(str "rm -rf -- " dir) {:timeout-ms timeout-ms}]]
             @calls))))
  (testing "given no credential → the command still runs with git's search stopped"
    (let [calls (atom [])]
      (temp-dir/run-in-fresh-dir (recording-exec calls [["mktemp" (ok dir)]]) auth-cmd {})
      (is (= {"GIT_CEILING_DIRECTORIES" ceiling} (:env (second (second @calls)))))))
  (testing "given the command failing or throwing → the directory is still removed"
    (doseq [reply [(result/shell-failure "no") :throw]]
      (let [calls (atom [])
            run   #(temp-dir/run-in-fresh-dir (recording-exec calls [["mktemp" (ok dir)] ["gh " reply]])
                                              auth-cmd {})]
        (if (= :throw reply)
          (is (thrown? clojure.lang.ExceptionInfo (run)))
          (is (not (result/succeeded? (run)))))
        (is (= (str "rm -rf -- " dir) (first (last @calls))) (pr-str reply))))))

(deftest ^{:stratum 0} test-a-command-that-returns-interrupted-still-has-its-directory-removed
  (testing "given the command returning with the thread's interrupt set, as an exec stopped by one
            does → rm runs with the flag clear, and the flag is set again after"
    (let [calls (atom [])
          exec! (fn [command _opts]
                  (swap! calls conj [command (.isInterrupted (Thread/currentThread))])
                  (cond
                    (= temp-dir/mktemp-argv command) (ok dir)
                    (= auth-cmd command) (do (.interrupt (Thread/currentThread))
                                             (result/shell-failure "" {:interrupted? true}))
                    :else (ok "")))
          r     (temp-dir/run-in-fresh-dir exec! auth-cmd {})
          set?  (Thread/interrupted)]
      (is (:interrupted? r))
      (is (= [[temp-dir/mktemp-argv false] [auth-cmd false] [["rm" "-rf" "--" dir] false]] @calls))
      (is set?))))

(deftest ^{:stratum 0} test-a-directory-that-cannot-be-made-runs-nothing
  (testing "given mktemp failing, stopped, or printing another path → the call fails as
            :gh-temp-dir-unusable, carries a stop flag, and neither the command nor rm runs"
    (doseq [[label made] [["failed" (result/shell-failure "No space left on device")]
                          ["timed out" (result/shell-failure "" {:timed-out? true})]
                          ["another path" (ok "/workspace/x")]
                          ["a path below it" (ok (str dir "/x"))]]]
      (let [calls (atom [])
            r     (temp-dir/run-in-fresh-dir (recording-exec calls [["mktemp" made]]) auth-cmd {})]
        (is (not (result/succeeded? r)) label)
        (is (= :gh-temp-dir-unusable (:type r)) label)
        (is (= (:timed-out? made) (:timed-out? r)) label)
        (is (= 1 (count @calls)) label)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.sandbox-temp-dir-test))
