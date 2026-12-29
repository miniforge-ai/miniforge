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
(ns ai.miniforge.release-executor.push-target-sandbox-test
  "In the sandbox, a push to origin and the ls-remote that stands in for
   one run only after the reads of where the push goes allow them
   (`commands/origin-target-failure`), and `force-push!` names origin and
   the branch's full refspec. git's replies come from a mock executor."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.timeouts-config :as timeouts-config]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} replies
  "The executor's replies to the reads of where the push goes, by case.
   Any other command succeeds and prints origin's URL."
  {:allowed      {push-auth/origin-target-argv {:exit-code 0 :stdout "remote.origin.url https://github.com/o/r.git" :stderr ""}
                  push-auth/push-url-argv      {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""}}
   :group        {push-auth/origin-target-argv {:exit-code 0 :stdout "remotes.origin other\nremote.origin.url https://github.com/o/r.git" :stderr ""}}
   :unconfigured {push-auth/origin-target-argv {:exit-code 1 :stdout "" :stderr ""}}
   :stopped      {push-auth/origin-target-argv {:exit-code 124 :stdout "" :stderr ""}}
   :percent      {push-auth/origin-target-argv {:exit-code 0 :stdout "remote.origin.url https://github.com/o/r.git" :stderr ""}
                  push-auth/push-url-argv      {:exit-code 0 :stdout "https://github.com/o/r%41.git" :stderr ""}}})

(def ^{:stratum 0} refusals
  "Each case that refuses, with the refusal it gives."
  {:group :origin-group :unconfigured :origin-unconfigured :stopped :origin-config-unread
   :percent :origin-percent-encoded})

(def ^{:stratum 0} commands
  "Each sandbox command checked, as [label (fn [executor] result) the text
   that marks it]."
  [["push-branch!" #(sandbox/push-branch! % "env-1" "feat/x" {:env {"GH_TOKEN" "tok"}}) "git push"]
   ["force-push!" #(sandbox/force-push! % "env-1" "feat/x" {:env {"GH_TOKEN" "tok"}}) "git push"]
   ["remote-branch-sha!" #(sandbox/remote-branch-sha! % "env-1" "feat/x" {}) "ls-remote"]])

(defn ^{:stratum 0} command-text
  "COMMAND, a string or an argv vector, as one line."
  [command]
  (if (string? command) command (str/join " " command)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} recording-executor
  "A mock executor answering with the replies for CASE, recording each
   [command opts] in CALLS."
  [case calls]
  (reify
    dag/TaskExecutor
    (executor-type [_] :mock)
    (execute! [_ _env-id command opts]
      (swap! calls conj [command opts])
      (dag/ok (get-in replies [case command]
                      {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""})))))

(deftest ^{:stratum 1} test-the-sandbox-token-retry-runs-only-after-the-reads-allow-it-again
  (testing "given a push with GH_TOKEN that fails, then a group set before the retry → the retry is refused as
            :origin-group, and only the first push ran"
    (let [calls  (atom [])
          group? (atom false)
          exec   (reify
                   dag/TaskExecutor
                   (executor-type [_] :mock)
                   (execute! [_ _env-id command opts]
                     (swap! calls conj [command opts])
                     (dag/ok (cond
                               (= push-auth/origin-target-argv command)
                               (get-in replies [(if @group? :group :allowed) command])
                               (str/starts-with? (command-text command) "git push")
                               (do (reset! group? true) {:exit-code 1 :stdout "" :stderr "denied"})
                               :else {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""}))))
          r      (sandbox/push-branch! exec "env-1" "feat/x" {:env {"GH_TOKEN" "tok"}})]
      (is (= :origin-group (:refusal r)))
      (is (= 1 (count (filter #(str/starts-with? (command-text (first %)) "git push") @calls)))))))

(deftest ^{:stratum 1} test-an-interrupted-sandbox-read-refuses-the-command-and-keeps-the-interrupt
  (doseq [[label call marker] commands]
    (testing (str label ": given the read of the keys interrupted → refused as :origin-config-unread, the command
                  does not run, and the interrupt stays pending")
      (let [calls    (atom [])
            exec     (reify
                       dag/TaskExecutor
                       (executor-type [_] :mock)
                       (execute! [_ _env-id command opts]
                         (swap! calls conj [command opts])
                         (if (= push-auth/origin-target-argv command)
                           (do (.interrupt (Thread/currentThread))
                               (dag/err :exec-interrupted "interrupted"))
                           (dag/ok {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""}))))
            r        (call exec)
            ;; Read and clear the flag before any `is`: clojure.test's `is`
            ;; would clear a pending interrupt itself.
            pending? (Thread/interrupted)]
        (is (= :origin-config-unread (:refusal r)))
        (is (:interrupted? r) "the refusal keeps the read's :interrupted?")
        (is (not-any? #(str/includes? (command-text (first %)) marker) @calls))
        (is pending?)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sandbox-command-refused-by-the-reads-does-not-run
  (doseq [[label call marker] commands
          [case expected]     refusals]
    (testing (str label ": given " (name case) " → refused as " expected ", and the command does not run")
      (let [calls (atom [])
            r     (call (recording-executor case calls))]
        (is (not (:success? r)))
        (is (= expected (:refusal r)))
        (is (not-any? #(str/includes? (command-text (first %)) marker) @calls))))))

(deftest ^{:stratum 2} test-the-sandbox-reads-run-without-the-token-under-the-config-deadline
  (doseq [[label call marker] [["push-branch!" #(sandbox/push-branch! %1 "env-1" "feat/x" %2) "git push"]
                               ["force-push!" #(sandbox/force-push! %1 "env-1" "feat/x" %2) "git push"]
                               ["remote-branch-sha!" #(sandbox/remote-branch-sha! %1 "env-1" "feat/x" %2) "ls-remote"]]]
    (testing (str label ": given GH_TOKEN, git credentials asked for and a long deadline → each read of origin's
                  config runs without the env or the credentials and under the config listing's deadline, and the
                  command keeps both")
      (let [calls (atom [])
            limit (get timeouts-config/timeouts :release-executor/config-list-timeout-ms)
            _     (call (recording-executor :allowed calls) {:env {"GH_TOKEN" "tok"} :git-credentials? true
                                                             :timeout-ms (* 1000 limit)})
            reads (remove #(str/includes? (command-text (first %)) marker) @calls)
            [_ command-opts] (first (filter #(str/includes? (command-text (first %)) marker) @calls))]
        (is (some #(= push-auth/origin-target-argv (first %)) reads))
        (doseq [[command opts] reads]
          (is (not (contains? opts :env)) (command-text command))
          (is (not (contains? opts :git-credentials?)) (command-text command))
          (is (= limit (:timeout-ms opts)) (command-text command)))
        (is (= {"GH_TOKEN" "tok"} (:env command-opts)))
        (is (:git-credentials? command-opts))))))

(deftest ^{:stratum 2} test-force-push-names-origin-and-the-full-refspec
  (testing "given reads that allow the push → one force push to origin of refs/heads/<b>:refs/heads/<b> as an argv,
            asking for git credentials, with the caller's env"
    (let [calls (atom [])
          r     (sandbox/force-push! (recording-executor :allowed calls) "env-1" "feat/x" {:env {"GH_TOKEN" "tok"}})
          [cmd opts] (last @calls)]
      (is (:success? r))
      (is (= ["git" "push" "--force-with-lease" "--recurse-submodules=no" "origin" "refs/heads/feat/x:refs/heads/feat/x"]
             cmd))
      (is (:git-credentials? opts))
      (is (= {"GH_TOKEN" "tok"} (:env opts)))
      (is (= 1 (count (filter #(str/starts-with? (command-text (first %)) "git push") @calls)))))))

(deftest ^{:stratum 2} test-force-push-refuses-an-unsafe-branch-name
  (testing "given a branch name that starts with - → a failure, and no command runs"
    (let [calls (atom [])
          r     (sandbox/force-push! (recording-executor :allowed calls) "env-1" "-x" {})]
      (is (not (:success? r)))
      (is (empty? @calls)))))
