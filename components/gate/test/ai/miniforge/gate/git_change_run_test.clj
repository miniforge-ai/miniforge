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
(ns ai.miniforge.gate.git-change-run-test
  "git-change/run under its deadline, with the process runner and the
   executor stubbed: every call, on the host or in the capsule, gets the
   configured deadline; a call that does not exit reads as nil; and an
   interrupted thread starts nothing and keeps its flag. A check wrapped by
   `failing-closed` is denied when one of its calls did not exit.
   stale-references' repo/git runs through it. The miniforge project's
   git-change-interrupt-integration-test runs gates over real
   repositories."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [at-top deadlines ended exited git-failed host-ctx on-thread]]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [ai.miniforge.gate.timeouts-config :as timeouts-config]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private configured-ms
  "A deadline the shipped file does not set, so the tests see where it came from."
  4321)

(def ^{:stratum 0} ^:private printed-host
  "A host result for a command that exited 0 printing \"host\"."
  (exited 0 "host"))

(def ^{:stratum 0} ^:private printed-capsule
  "A capsule result for a command that exited 0 printing \"capsule\"."
  {:ok? true :data {:exit-code 0 :stdout "capsule"}})

(defn- ^{:stratum 0} recording
  "A stand-in for `subprocess/run-bounded` that records [argv opts] in SEEN
   and returns RESULT."
  [seen result]
  (fn [argv opts]
    (swap! seen conj [argv opts])
    result))

(defn- ^{:stratum 0} capsule
  "A governed-run context whose executor answers every command with RESULT
   and records the opts it was given in SEEN."
  [seen result]
  {:execution/execute-fn      (fn [_executor _env-id _cmd opts]
                                (swap! seen conj opts)
                                result)
   :execution/capsule-workdir "/workspace"})

(defn- ^{:stratum 0} throw-interrupted
  "An executor that throws what an interrupted wait throws."
  [& _]
  (throw (InterruptedException.)))

(def ^{:stratum 0} ^:private executor-timeout-exit
  "The exit an executor gives a command it stopped at its deadline."
  124)

(def ^{:stratum 0} ^:private pod-lookup-timed-out
  "What the Kubernetes executor gives when the pod lookup runs out of the
   call's time, before any command runs."
  {:ok? false :timed-out? true :error {:code :pod-timeout :message "lookup deadline"}})

(def ^{:stratum 0} ^:private executor-interrupt-exit
  "The exit the OCI executor gives a command an interrupt ended."
  130)

(defn- ^{:stratum 0} interrupting
  "An executor that, as the executors do when an interrupt ends a command,
   sets the thread's interrupt flag and returns RESULT."
  [result]
  (fn [& _]
    (.interrupt (Thread/currentThread))
    result))

(defn- ^{:stratum 0} reading
  "A gate check that makes one git call and passes."
  [_artifact ctx]
  (git-change/run ctx ["git" "status"])
  {:passed? true})

(defn- ^{:stratum 0} grepping
  "A gate check that makes one git call, whose exit 1 is an answer, and
   passes."
  [_artifact ctx]
  (git-change/run ctx ["git" "grep"] #{0 1})
  {:passed? true})

(defn- ^{:stratum 0} denied-unfinished?
  "True when RESULT denies with one :test-unfinished error marked
   :check/unfinished."
  [result]
  (and (false? (:passed? result))
       (= [:test-unfinished] (mapv :type (:errors result)))
       (every? (comp string? :check/unfinished) (:errors result))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-every-call-gets-the-configured-deadline
  (testing "given a host call and a capsule call → each gets the configured deadline and its own options"
    (let [seen (atom [])]
      (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms configured-ms})
                    subprocess/run-bounded   (recording seen printed-host)]
        (is (= "host" (git-change/run (assoc host-ctx :execution/git-env {"A" "1"}) ["git" "status"])))
        (is (= "capsule" (git-change/run (capsule seen printed-capsule)
                                         ["git" "status"]))))
      (is (= [[["git" "status"] {:timeout-ms configured-ms :dir "/w" :env {"A" "1"}}]
              {:timeout-ms configured-ms :workdir "/workspace"}]
             @seen)))))

(deftest ^{:stratum 1} test-a-call-that-does-not-exit-reads-as-nil
  (testing "given a host call ended by the deadline, the capture limit or an interrupt, or not started → nil"
    (doseq [result [{:outcome :timed-out :out "partial" :err ""} {:outcome :overflowed :out "y\n" :err ""}
                    (ended :interrupted) {:outcome :not-started}]]
      (with-redefs [subprocess/run-bounded (constantly result)]
        (is (nil? (git-change/run host-ctx ["git" "status"])) (pr-str result)))))
  (testing "given a capsule result the executor marks timed out, whatever its exit → nil"
    (is (nil? (git-change/run (capsule (atom []) {:ok? true :timed-out? true :data {:exit-code 0 :stdout "x"}})
                              ["git" "status"])))))

(deftest ^{:stratum 1} test-an-interrupted-thread-starts-nothing
  (testing "given an interrupted thread → nil, the flag still set, and nothing started"
    (let [seen (atom [])]
      (with-redefs [subprocess/run-bounded (recording seen printed-host)]
        (is (= [nil true] (on-thread true #(git-change/run host-ctx ["git" "status"]))))
        (is (= [nil true] (on-thread true #(git-change/run (capsule seen {:ok? true :data {:exit-code 0}})
                                                           ["git" "status"])))))
      (is (empty? @seen) "no command was started, on the host or in the capsule"))))

(deftest ^{:stratum 1} test-an-interrupt-the-executor-throws-keeps-the-flag
  (testing "given an executor that throws an InterruptedException → nil, with the flag set again"
    (is (= [nil true] (on-thread false #(git-change/run {:execution/execute-fn throw-interrupted} ["git" "status"]))))))

(deftest ^{:stratum 1} test-stale-references-git-runs-in-the-capsule-under-the-deadline
  (testing "given a git call of the stale-references gate, its context naming a host worktree and an executor →
            it runs in the capsule's checkout under the configured deadline, with git-argv's pins, and nothing on the host"
    (let [host    (atom [])
          capsule-opts (atom [])
          ctx     (assoc (capsule capsule-opts printed-capsule)
                         :execution/worktree-path "/elsewhere")]
      (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms configured-ms})
                    subprocess/run-bounded   (recording host printed-host)]
        (is (= "capsule" (repo/git ctx #{0} "rev-parse" "--git-dir"))))
      (is (empty? @host))
      (is (= [{:timeout-ms configured-ms :workdir "/workspace"}] @capsule-opts))))
  (testing "given a host worktree and no executor → the gate's git is git-argv's, run by answer-argv, in that worktree"
    (let [host (atom [])]
      (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms configured-ms})
                    subprocess/run-bounded   (recording host printed-host)]
        (is (= "host" (repo/git {:execution/worktree-path "/w"} #{0} "rev-parse" "--git-dir"))))
      (is (= [[(git-change/answer-argv (git-change/git-argv "rev-parse" "--git-dir"))
               {:timeout-ms configured-ms :dir "/w"}]]
             @host)))))

(deftest ^{:stratum 1} test-a-check-whose-call-did-not-exit-is-denied
  (let [closed (git-change/failing-closed reading :test-unfinished :lint/git-unfinished)]
    (testing "given every call exited 0, or exited 1 where its caller reads 1 as an answer → the check's own result"
      (with-redefs [subprocess/run-bounded (at-top (constantly printed-host))]
        (is (= {:passed? true} (closed {} host-ctx))))
      (with-redefs [subprocess/run-bounded (at-top (constantly (exited 1 "")))]
        (is (= {:passed? true} ((git-change/failing-closed grepping :test-unfinished :lint/git-unfinished) {} host-ctx)))))
    (testing "given a call that exited outside its caller's answers, or could not start → denied, marked unfinished, the reason named"
      (doseq [[result reason] [[git-failed (messages/t :git-change/exited {:exit (:exit git-failed)})]
                               [{:outcome :not-started} (messages/t :git-change/not-started)]]]
        (with-redefs [subprocess/run-bounded (constantly result)]
          (let [denial (closed {} host-ctx)]
            (is (denied-unfinished? denial) (pr-str result))
            (is (str/includes? (-> denial :errors first :message) reason))))))
    (testing "given a host call ended by the deadline, the capture limit or an interrupt → denied, marked unfinished"
      (doseq [outcome [:timed-out :overflowed :interrupted]]
        (with-redefs [subprocess/run-bounded (constantly (ended outcome))]
          (is (denied-unfinished? (closed {} host-ctx)) (name outcome)))))
    (testing "given the deadline → the reason names it"
      (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms configured-ms})
                    subprocess/run-bounded   (constantly (ended :timed-out))]
        (is (str/includes? (-> (closed {} host-ctx) :errors first :message)
                           (messages/t :git-change/timed-out {:timeout-ms configured-ms})))))
    (testing "given a capsule call the executor marks timed out, its pod lookup included, or stops at its output limit → denied"
      (doseq [result [{:ok? true :timed-out? true :data {:exit-code executor-timeout-exit}}
                      pod-lookup-timed-out
                      {:ok? true :output-limit? true :data {:exit-code subprocess/output-limit-exit-code :stdout ""}}]]
        (is (denied-unfinished? (closed {} (capsule (atom []) result))) (pr-str result))))
    (testing "given a capsule call an interrupt ended, as the OCI or worktree executor reports it → denied, the flag still set"
      (doseq [result [{:ok? true :data {:exit-code executor-interrupt-exit :stdout ""}}
                      {:ok? false :error {:code :exec-interrupted :message "interrupted"}}]]
        (let [[denial flag] (on-thread false #(closed {} {:execution/execute-fn (interrupting result)}))]
          (is (denied-unfinished? denial) (pr-str result))
          (is (true? flag)))))
    (testing "given an interrupted thread, or an executor's InterruptedException → denied, the flag still set"
      (with-redefs [subprocess/run-bounded (constantly printed-host)]
        (let [[result flag] (on-thread true #(closed {} host-ctx))]
          (is (denied-unfinished? result))
          (is (true? flag))))
      (let [[result flag] (on-thread false #(closed {} {:execution/execute-fn throw-interrupted}))]
        (is (denied-unfinished? result))
        (is (true? flag))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
