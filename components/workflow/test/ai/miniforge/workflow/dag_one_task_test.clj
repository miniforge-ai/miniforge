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
(ns ai.miniforge.workflow.dag-one-task-test
  "`dag-one-task`'s git probes run bounded, with hooks off and without the
   calling repository's environment: a probe past its deadline, a git that
   fails or cannot start counts as no, and an interrupt or an Error
   propagates, wrapped or not. git is
   stubbed at `release-executor/run-bounded`; the real-git cases are in
   projects/miniforge/test (dag-combined-output-integration-test)."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-one-task :as sut]
   [ai.miniforge.workflow.dag-one-task-config :as probes-config]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} checkout
  "A checkout at :base with no change and no file the index hides, and
   :task-sha holding implement's work: what each probe prints for it, by
   the probe's git command."
  (let [base "1111111111111111111111111111111111111111"]
    {:base     base
     :task-sha "2222222222222222222222222222222222222222"
     :answers  {"gitlinks"     "100644 3333333333333333333333333333333333333333 0\tsrc/a.clj\n"
                "status"       (str "# branch.oid " base "\n# branch.head main\n")
                "ls-files"     "H src/a.clj\n"
                "for-each-ref" ""
                "log"          "implement\n"}}))

(defn ^{:stratum 0} probe
  "The probe ARGV runs: gitlinks for `ls-files --stage`, else the first of
   status, ls-files, for-each-ref and log in it."
  [argv]
  (if (some #{"--stage"} argv)
    "gitlinks"
    (some #{"status" "ls-files" "for-each-ref" "log"} argv)))

(defn ^{:stratum 0} clearing-interrupt
  "Call F, then clear the thread's interrupt flag, returning whether it
   was set and what F returned or threw."
  [f]
  (let [outcome (try {:value (f)} (catch Throwable t {:thrown t}))]
    (assoc outcome :flag? (Thread/interrupted))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} answering
  "A `run-bounded` stub that gives each probe its `checkout` answer,
   except that the probe named OVERRIDE returns what RESULT gives."
  [override result]
  (fn [argv _opts]
    (let [p (probe argv)]
      (if (= p override)
        (result)
        {:exit 0 :out (get-in checkout [:answers p]) :err ""}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-probe-runs-bounded-without-the-hook-s-repository
  (let [{:keys [base task-sha]} checkout
        prefix (-> ["git" "-C" "/w"] (into pr-lifecycle/hooks-disabled-git-args) (conj "--no-lazy-fetch"))
        calls  (atom [])]
    (with-redefs [release-executor/local-git-env (constantly {"PATH" "/usr/bin"})
                  release-executor/run-bounded   (fn [argv opts]
                                                   (swap! calls conj [argv opts])
                                                   ((answering nil nil) argv opts))]
      (testing "given a clean checkout at the base and implement's commit → one task"
        (is (true? (sut/verified-tree? "/w" task-sha base))))
      (testing "given each probe → git in the worktree, hooks off, no lazy fetch, then the probe's own arguments"
        (is (= [(into prefix sut/gitlink-args) (into prefix sut/status-args) (into prefix sut/index-args) (into prefix sut/replace-refs-args)
                (into prefix (sut/phases-args task-sha))]
               (mapv first @calls))))
      (testing "given each probe → the local git environment, no optional locks, the configured deadline"
        (doseq [[_ opts] @calls]
          (is (= {"PATH" "/usr/bin"} (:env opts)))
          (is (= {"GIT_OPTIONAL_LOCKS" "0"} (:extra-env opts)))
          (is (= (:dag/one-task-git-timeout-ms probes-config/probes) (:timeout-ms opts))))))))

(deftest ^{:stratum 2} test-a-probe-gets-only-the-time-left-before-the-runs-deadline
  (let [{:keys [base task-sha]} checkout
        limit    (:dag/one-task-git-timeout-ms probes-config/probes)
        drain    release-executor/drain-grace-ms
        now      (clock/now-ms)
        timeouts (fn [deadline-ms]
                   (let [seen (atom [])]
                     (with-redefs [clock/now-ms                 (constantly now)
                                   release-executor/run-bounded (fn [argv opts]
                                                                  (swap! seen conj (:timeout-ms opts))
                                                                  ((answering nil nil) argv opts))]
                       (binding [merge-git/*deadline-ms* deadline-ms]
                         [(sut/verified-tree? "/w" task-sha base) @seen]))))]
    (testing "given 10 s left before the run's deadline → each probe's git gets the 10 s
              less the wait for its output after a stop"
      (is (= [true (repeat 5 (- 10000 drain))] (timeouts (+ now 10000)))))
    (testing "given no more time left than that wait → no probe starts, and it is not one task"
      (is (= [false []] (timeouts (+ now drain)))))
    (testing "given a deadline further off than the probes' timeout → each probe gets the timeout"
      (is (= [true (repeat 5 limit)] (timeouts (+ now limit drain 1)))))))

(deftest ^{:stratum 2} test-a-probe-git-cannot-answer-counts-as-no
  (let [{:keys [base task-sha answers]} checkout]
    (doseq [p (keys answers)
            [label result] [["past its deadline" #(hash-map :exit 124 :out "" :err "timed out" :timed-out? true)]
                            ["exiting non-zero"  #(hash-map :exit 128 :out (get answers p) :err "fatal")]
                            ["unable to start"   #(throw (java.io.IOException. "no git"))]]]
      (testing (str "given the " p " probe " label " → not one task, and no interrupt")
        (with-redefs [release-executor/run-bounded (answering p result)]
          (let [{:keys [value thrown flag?]} (clearing-interrupt #(sut/verified-tree? "/w" task-sha base))]
            (is (false? value))
            (is (nil? thrown))
            (is (false? flag?))))))))

(deftest ^{:stratum 2} test-an-interrupt-during-a-probe-propagates
  (let [{:keys [base task-sha]} checkout]
    (doseq [[label result] [["returns interrupted"
                             #(do (.interrupt (Thread/currentThread))
                                  {:exit release-executor/interrupted-exit-code :out "" :err "interrupted"
                                   :interrupted? true})]
                            ["times out, interrupted in its cleanup"
                             #(do (.interrupt (Thread/currentThread))
                                  {:exit 124 :out "" :err "timed out" :timed-out? true})]
                            ["throws an interrupt"
                             #(throw (InterruptedException. "stopped"))]]]
      (testing (str "given a status probe that " label " → InterruptedException, the flag still set")
        (with-redefs [release-executor/run-bounded (answering "status" result)]
          (let [{:keys [thrown flag?]} (clearing-interrupt #(sut/verified-tree? "/w" task-sha base))]
            (is (instance? InterruptedException thrown))
            (is (true? flag?))))))))

(deftest ^{:stratum 2} test-an-error-or-a-wrapped-fatal-cause-propagates
  (let [{:keys [base task-sha]} checkout]
    (doseq [[label cause throwable] [["an Error" (Error. "fixture fatal probe") identity]
                                     ["an Error wrapped in an exception" (Error. "fixture fatal probe")
                                      #(Exception. "fixture wrapper" %)]
                                     ["an interrupt wrapped in an exception"
                                      (InterruptedException. "fixture interrupted probe")
                                      #(Exception. "fixture wrapper" %)]]]
      (testing (str "given a status probe that throws " label " → that cause rethrown, and the flag
                set only for an interrupt")
        (with-redefs [release-executor/run-bounded (answering "status" #(throw (throwable cause)))]
          (let [{:keys [thrown flag?]} (clearing-interrupt #(sut/verified-tree? "/w" task-sha base))]
            (is (identical? cause thrown))
            (is (= (instance? InterruptedException cause) flag?))))))))

(deftest ^{:stratum 2} test-work-the-checks-did-not-see-is-not-one-task
  (let [{:keys [base task-sha answers]} checkout]
    (doseq [[label p out] [["a submodule"              "gitlinks"
                            (str (get answers "gitlinks") "160000 4444444444444444444444444444444444444444 0\tvendor/lib\n")]
                           ["a change in the checkout" "status"
                            (str (get answers "status") "1 .M N... 100644 100644 100644 a a src/a.clj\n")]
                           ["a file the index hides"   "ls-files" "S src/a.clj\n"]
                           ["a replacement ref"        "for-each-ref"
                            "3333333333333333333333333333333333333333 commit\trefs/replace/2222222222222222222222222222222222222222\n"]
                           ["another phase's commit"   "log"      "implement,review\n"]]]
      (testing (str "given " label " → not one task")
        (with-redefs [release-executor/run-bounded (answering p #(hash-map :exit 0 :out out :err ""))]
          (is (false? (sut/verified-tree? "/w" task-sha base))))))
    (testing "given a submodule in the index → not one task, and no other probe starts"
      (let [probes (atom [])]
        (with-redefs [release-executor/run-bounded
                      (fn [argv opts]
                        (swap! probes conj (probe argv))
                        (if (= "gitlinks" (probe argv))
                          {:exit 0 :out "160000 4444444444444444444444444444444444444444 0\tvendor/lib\n" :err ""}
                          ((answering nil nil) argv opts)))]
          (is (false? (sut/verified-tree? "/w" task-sha base)))
          (is (= ["gitlinks"] @probes)))))
    (testing "given the tasks changed nothing → one task, with no log probe"
      (let [probes (atom [])]
        (with-redefs [release-executor/run-bounded (fn [argv opts]
                                                     (swap! probes conj (probe argv))
                                                     ((answering nil nil) argv opts))]
          (is (true? (sut/verified-tree? "/w" base base)))
          (is (= ["gitlinks" "status" "ls-files" "for-each-ref"] @probes)))))))

(deftest ^{:stratum 2} test-a-repository-variable-in-the-environment-is-not-one-task
  (let [{:keys [base task-sha]} checkout]
    (doseq [k ["GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_DIR"]]
      (testing (str "given " k " in this process's environment, which land!'s git inherits and
                the probes' does not → not one task, and no probe runs")
        (let [probes (atom [])]
          (with-redefs [sut/process-env              (constantly {"PATH" "/usr/bin" k "1"})
                        release-executor/run-bounded (fn [argv opts]
                                                       (swap! probes conj (probe argv))
                                                       ((answering nil nil) argv opts))]
            (is (false? (sut/verified-tree? "/w" task-sha base)))
            (is (= [] @probes))))))))

(use-fixtures :each
  (fn [f]
    ;; The probes run only for an environment with no repository variable.
    (with-redefs [sut/process-env (constantly {"PATH" "/usr/bin"})] (f))))

(comment ::dag-one-task-test)
