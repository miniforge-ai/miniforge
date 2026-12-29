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
(ns ai.miniforge.workflow.dag-merge-git-test
  "A merge's git under the run's deadline: the timeout and grace
   `run-git` gives `subprocess/run-bounded` leave room, before the
   deadline, for each wait of the stop that follows a timeout (N11 §2.2).
   Its options: no auto maintenance, no step but a hook-free one while the
   repository's own config sets a hook key or a program key, and the
   config check's environment."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.subprocess.interface :as subprocess]
   [ai.miniforge.workflow.dag-merge-anomaly :as anomaly]
   [ai.miniforge.workflow.dag-merge-attempt :as attempt]
   [ai.miniforge.workflow.dag-merge-collapse :as collapse]
   [ai.miniforge.workflow.dag-merge-exec :as exec]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.merge-resolution :as resolution]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private now-ms
  "The epoch millisecond the fixed test clock reads."
  1000000)

(def ^{:stratum 0} ^:private budgets
  "Time left before the deadline, and the timeout and grace git's run
   gets for it with the shipped 2 s stop grace. The stop may wait its
   grace three times (after SIGTERM, after SIGKILL, and for the output),
   so the timeout is the time left less three graces, each at most a
   quarter of the time left."
  [{:left-ms 60000 :timeout-ms 54000 :grace-ms 2000}
   {:left-ms 4000  :timeout-ms 1000  :grace-ms 1000}
   {:left-ms 400   :timeout-ms 100   :grace-ms 100}
   {:left-ms 3     :timeout-ms 3     :grace-ms 0}])

(def ^{:stratum 0} ^:private checked-steps
  "Steps outside `merge-git/hook-free-steps`, with arguments: the merge's,
   the resolution's, the landing's, and a command no merge runs."
  [["worktree" "add" "--detach" "/tmp/merge" "abc"]
   ["merge" "-s" "ort" "--no-edit" "abc"]
   ["update-ref" "refs/miniforge/dag-base/x" "abc"]
   ["commit" "--no-edit" "-m" "resolved"]
   ["add" "-A"]
   ["diff" "--raw" "-z" "abc" "def"]
   ["frobnicate" "--now"]])

(def ^{:stratum 0} ^:private reader-steps
  "The steps in `merge-git/hook-free-steps` and not in
   `merge-git/program-free-steps`, with arguments: they read objects, refs
   or the index."
  [["rev-parse" "HEAD"]
   ["merge-base" "abc" "def"]
   ["cat-file" "-e" "abc:src"]
   ["ls-files" "--unmerged" "-z"]])

(def ^{:stratum 0} ^:private cleanup-steps
  "The steps in `merge-git/program-free-steps`, with arguments."
  [["worktree" "prune"]
   ["worktree" "remove" "--force" "/tmp/merge"]])

(def ^{:stratum 0} ^:private only-hooks-found
  "`release/repository-config-keys`'s result for a config that sets a
   hook key and no program key: a hook's command is both."
  {:success? true :config/keys ["hook.x.event" "user.name"]})

(def ^{:stratum 0} ^:private hooks-found
  "`release/repository-config-keys`'s result for a config that sets hook
   keys, one of them twice, and a program key."
  {:success? true :config/keys ["hook.x.command" "hook.x.event" "hook.x.command" "filter.x.clean"]})

(def ^{:stratum 0} ^:private hooks-message
  "The refusal's message for `hooks-found` in a merge step."
  (messages/t :dag.merge/config-hooks {:step "merge" :keys "hook.x.command, hook.x.event"}))

(def ^{:stratum 0} ^:private programs-found
  "`release/repository-config-keys`'s result for a config that sets
   program keys and keys the merge leaves."
  {:success? true :config/keys ["filter.x.clean" "core.hookspath" "merge.x.driver" "user.name"]})

(def ^{:stratum 0} ^:private hook-env
  "This process's environment as a git hook leaves it: GIT_DIR and
   GIT_WORK_TREE name the hook's repository."
  {"PATH" "/usr/bin" "GIT_DIR" "/hook/.git" "GIT_WORK_TREE" "/hook"})

(defn- ^{:stratum 0} with-config-check
  "F's result while the config listing returns CHECK, a listing of no
   keys when nil, with the listings made, and the argv and environment of
   the last git started, nil when none started."
  [check f]
  (let [checked (atom [])
        started (atom nil)
        env     (atom nil)]
    (with-redefs [release/repository-config-keys (fn [dir git-args _limit-ms]
                                                   (swap! checked conj [dir git-args])
                                                   (or check {:success? true :config/keys []}))
                  shell/sh                     (fn [& argv]
                                                 (let [[git opts] (split-with string? argv)]
                                                   (reset! started (vec git))
                                                   (reset! env (:env (apply hash-map opts))))
                                                 {:exit 0 :out "" :err ""})]
      {:result  (f)
       :checked @checked
       :started @started
       :env     @env})))

(deftest ^{:stratum 0} test-a-git-that-refuses-the-option-names-the-git-it-needs
  (testing "given git's exit 129 for an unknown --no-lazy-fetch → the step fails with the git it needs"
    (is (= {:exit 129 :out "" :err (messages/t :dag.merge/git-too-old) :git/too-old? true}
           (merge-git/git-too-old {:exit 129 :out "" :err "unknown option: --no-lazy-fetch\nusage: git ..."}))))
  (testing "given any other failure → git's own result"
    (is (= {:exit 129 :out "" :err "usage: git merge"} (merge-git/git-too-old {:exit 129 :out "" :err "usage: git merge"})))
    (is (= {:exit 1 :out "" :err "x"} (merge-git/git-too-old {:exit 1 :out "" :err "x"}))))
  (testing "given run-git's git exits 129 for the option → run-git's result names the git it needs"
    (with-redefs [release/repository-config-keys (constantly {:success? true :config/keys []})
                  shell/sh                       (constantly {:exit 129 :out "" :err "unknown option: --no-lazy-fetch"})]
      (is (= (messages/t :dag.merge/git-too-old) (:err (merge-git/run-git "/repo" "merge" "abc"))))))
  (testing "given the merge's first git call, the parents' rev-parse, refused for the option → the merge's anomaly names the git it needs"
    (with-redefs [release/repository-config-keys (constantly {:success? true :config/keys []})
                  shell/sh                       (constantly {:exit 129 :out "" :err "unknown option: --no-lazy-fetch"})]
      (let [a (collapse/snapshot-parent-shas "/repo" [{:task-id :a :branch "task-a"}])]
        (is (= [:anomalies/dag-multi-parent-branch-unresolvable (messages/t :dag.merge/git-too-old)]
               [(:anomaly/category a) (:anomaly/message a)])))))
  (testing "given a parent branch that does not resolve → the merge's anomaly blames the branch"
    (is (= (messages/t :dag.merge/branch-unresolvable)
           (:anomaly/message (anomaly/branch-unresolvable-anomaly {:branch "task-a"} {:exit 128 :err "bad revision"}))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-git-with
  "`with-config-check` of `run-git` of ARGS in /repo."
  [check args]
  (with-config-check check #(apply merge-git/run-git "/repo" args)))

(defn- ^{:stratum 1} run-bounded-opts
  "The options `run-git` gives `subprocess/run-bounded` with LEFT-MS
   before its deadline, for a config with no hook key."
  [left-ms]
  (let [seen (atom nil)]
    (with-redefs [clock/now-ms                 (constantly now-ms)
                  release/repository-config-keys (constantly {:success? true :config/keys []})
                  subprocess/run-bounded       (fn [_ opts]
                                                 (reset! seen opts)
                                                 {:outcome :exited :exit 0 :out "" :err ""})]
      (binding [merge-git/*deadline-ms* (+ now-ms left-ms)]
        (merge-git/run-git "." "--version")))
    @seen))

(deftest ^{:stratum 1} test-the-config-check-ends-by-the-deadline
  (testing "given 5000 ms left → the check's listing is limited to 5000 ms"
    (let [limit (atom nil)]
      (with-redefs [clock/now-ms                 (constantly now-ms)
                    release/repository-config-keys (fn [_ _ limit-ms] (reset! limit limit-ms) {:success? true :config/keys []})
                    subprocess/run-bounded       (constantly {:outcome :exited :exit 0 :out "" :err ""})]
        (binding [merge-git/*deadline-ms* (+ now-ms 5000)]
          (merge-git/run-git "/repo" "merge" "abc")))
      (is (= 5000 @limit))))
  (testing "given a check that fails once the deadline has passed → the deadline's result, not a refusal"
    (let [clock (atom now-ms)]
      (with-redefs [clock/now-ms                 #(deref clock)
                    release/repository-config-keys (fn [_ _ _] (swap! clock + 5000) {:success? false :error "timed out"})]
        (binding [merge-git/*deadline-ms* (+ now-ms 5000)]
          (is (= {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)}
                 (merge-git/run-git "/repo" "merge" "abc"))))))))

(deftest ^{:stratum 1} test-a-bounded-step-fetches-no-missing-object
  (let [seen (atom nil)]
    (with-redefs [clock/now-ms                   (constantly now-ms)
                  release/repository-config-keys (constantly {:success? true :config/keys []})
                  subprocess/run-bounded         (fn [argv _]
                                                   (reset! seen argv)
                                                   {:outcome :exited :exit 0 :out "" :err ""})]
      (binding [merge-git/*deadline-ms* (+ now-ms 60000)]
        (merge-git/run-git "/repo" "merge" "abc")))
    (testing "given a step under the run's deadline → git's global options hold --no-lazy-fetch before the step"
      (is (= ["--no-lazy-fetch" "merge" "abc"] (take-last 3 @seen))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-merge-git-leaves-time-for-each-wait-of-its-stop
  (doseq [{:keys [left-ms timeout-ms grace-ms]} budgets]
    (testing (str "given " left-ms " ms left → git runs " timeout-ms " ms with a " grace-ms
                  " ms grace, so its stop's three waits end by the deadline")
      (is (= {:timeout-ms timeout-ms :grace-ms grace-ms}
             (select-keys (run-bounded-opts left-ms) [:timeout-ms :grace-ms]))))))

(deftest ^{:stratum 2} test-merge-git-starts-without-the-hook-s-repository
  (with-redefs [release/local-git-env #(release/without-repository-env hook-env)]
    (testing "given GIT_DIR and GIT_WORK_TREE in this process's environment → the step's git starts without both"
      (is (= {"PATH" "/usr/bin"} (:env (run-git-with nil ["merge" "abc"])))))
    (testing "given the same under the run's deadline → the bounded git starts without both"
      (is (= {"PATH" "/usr/bin"} (:env (run-bounded-opts 60000)))))))

(deftest ^{:stratum 2} test-a-step-after-the-deadline-starts-neither-the-check-nor-git
  (testing "given the run's deadline passed and a config that sets hook keys → no config check, no git, the deadline's result"
    (with-redefs [clock/now-ms (constantly now-ms)]
      (binding [merge-git/*deadline-ms* now-ms]
        (is (= {:result  {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)}
                :checked []
                :started nil
                :env     nil}
               (run-git-with hooks-found ["merge" "abc"])))))))

(deftest ^{:stratum 2} test-merge-git-starts-no-auto-maintenance
  (testing "given any step → git runs with the hooks directory off, auto maintenance and gc off, and no lazy fetch"
    (is (= (concat ["git" "-C" "/repo"] pr-lifecycle/hooks-disabled-git-args
                   ["-c" "maintenance.auto=false" "-c" "gc.auto=0" "--no-lazy-fetch" "rev-parse" "HEAD"])
           (:started (run-git-with nil ["rev-parse" "HEAD"]))))))

(deftest ^{:stratum 2} test-a-step-outside-the-hook-free-list-waits-for-the-config-check
  (doseq [args checked-steps
          :let [step (if (= "worktree" (first args)) "worktree add" (first args))]]
    (testing (str "given git " step " and a config that sets hook keys → git does not start")
      (is (= {:result  {:exit -1 :out "" :err (messages/t :dag.merge/config-hooks {:step step :keys "hook.x.command, hook.x.event"})
                        :config-refusal {:step step :hook-keys ["hook.x.command" "hook.x.event"] :program-keys []}}
              :checked [["/repo" pr-lifecycle/hooks-disabled-git-args]]
              :started nil
              :env     nil}
             (run-git-with hooks-found args))))
    (testing (str "given git " step " and a config that sets program keys → git does not start, with those keys")
      (is (= {:step step :hook-keys [] :program-keys ["filter.x.clean" "merge.x.driver"]}
             (get-in (run-git-with programs-found args) [:result :config-refusal]))))
    (testing (str "given git " step " and a config git cannot list → git does not start, with no keys")
      (is (= {:step step :hook-keys [] :program-keys []}
             (get-in (run-git-with {:success? false :error "unreadable"} args) [:result :config-refusal]))))
    (testing (str "given git " step " and a config with no hook key → git starts")
      (is (some? (:started (run-git-with nil args)))))))

(deftest ^{:stratum 2} test-reader-steps-skip-only-the-hook-check
  (testing "given the exempt lists → the hook-free steps are the readers and the cleanup, the program-free the cleanup"
    (is (= (set (map merge-git/step-of (concat reader-steps cleanup-steps))) merge-git/hook-free-steps))
    (is (= (set (map merge-git/step-of cleanup-steps)) merge-git/program-free-steps)))
  (doseq [args reader-steps
          :let [step (first args)]]
    (testing (str "given git " step " and a config that sets hook keys only → git starts")
      (is (some? (:started (run-git-with only-hooks-found args)))))
    (testing (str "given git " step " and a config that sets program keys → git does not start, with those keys")
      (is (= {:step step :hook-keys [] :program-keys ["filter.x.clean" "merge.x.driver"]}
             (get-in (run-git-with programs-found args) [:result :config-refusal])))
      (is (nil? (:started (run-git-with programs-found args)))))
    (testing (str "given git " step " and a config git cannot list → git does not start")
      (is (nil? (:started (run-git-with {:success? false :error "unreadable"} args)))))))

(deftest ^{:stratum 2} test-cleanup-steps-start-without-the-check
  (doseq [args cleanup-steps]
    (testing (str "given git worktree " (second args) " and a config that sets hook and program keys → git starts without a config check")
      (let [{:keys [checked started]} (run-git-with hooks-found args)]
        (is (= [] checked))
        (is (some? started))))))

(deftest ^{:stratum 2} test-a-refusal-names-a-key-without-its-userinfo
  (testing "given a credential key whose address holds a user and password → the refusal names it without them"
    (let [{:keys [err config-refusal]}
          (:result (run-git-with {:success? true :config/keys ["credential.https://u:secret@h.example.helper"]}
                                 ["merge" "abc"]))]
      (is (= ["credential.https://h.example.helper"] (:program-keys config-refusal)))
      (is (not (re-find #"secret" err))))))

(deftest ^{:stratum 2} test-a-refused-step-gives-the-merge-anomaly
  (testing "given a refusal naming hook keys → merge-failed, reason :config-hooks, with the keys"
    (is (= {:anomaly/category :anomalies/dag-multi-parent-merge-failed
            :anomaly/message  (messages/t :dag.merge/config-hooks {:step "merge" :keys "hook.x.command, hook.x.event"})
            :task/id          "t"
            :merge/reason     :config-hooks
            :merge/hook-keys  ["hook.x.command" "hook.x.event"]
            :git/stderr       hooks-message}
           (anomaly/config-refusal-anomaly "t" (:result (run-git-with hooks-found ["merge" "abc"]))))))
  (testing "given a refusal naming program keys → merge-failed, reason :config-programs, with the keys"
    (let [message (messages/t :dag.merge/config-programs {:step "merge" :keys "filter.x.clean, merge.x.driver"})]
      (is (= {:anomaly/category   :anomalies/dag-multi-parent-merge-failed
              :anomaly/message    message
              :task/id            "t"
              :merge/reason       :config-programs
              :merge/hook-keys    []
              :merge/program-keys ["filter.x.clean" "merge.x.driver"]
              :git/stderr         message}
             (anomaly/config-refusal-anomaly "t" (:result (run-git-with programs-found ["merge" "abc"])))))))
  (testing "given a refusal for a config git cannot list → the unchecked message"
    (is (= (messages/t :dag.merge/config-unchecked {:step "commit"})
           (:anomaly/message (anomaly/config-refusal-anomaly
                              "t" (:result (run-git-with {:success? false :error "x"} ["commit" "-m" "m"])))))))
  (testing "given a git failure that is no refusal → nil"
    (is (nil? (anomaly/config-refusal-anomaly "t" {:exit 1 :out "" :err "fatal"})))))

(deftest ^{:stratum 2} test-a-refused-merge-ref-write-or-add-gives-the-config-reason
  (testing "given a refused git merge → the config anomaly, with no look for conflicts"
    (let [refused                  (:result (run-git-with hooks-found ["merge" "abc"]))
          {:keys [result started]} (with-config-check
                                     hooks-found
                                     #(exec/merge-failure-anomaly "/repo" "t" :git-merge [] "k" refused))]
      (is (= :config-hooks (:merge/reason result)))
      (is (nil? started))))
  (testing "given a refused update-ref → the config anomaly, not ref-write-failed"
    (let [{:keys [result started]} (with-config-check
                                     hooks-found
                                     #(attempt/write-ref-and-build-success "/repo" "t" "refs/miniforge/dag-base/x"
                                                                           "abc" "k" :git-merge [] [] {}))]
      (is (= :config-hooks (:merge/reason result)))
      (is (nil? started))))
  (testing "given a refused add in the resolution's commit → its failure holds the refusal the loop's :config-hooks reason reads"
    (let [{:keys [result started]} (with-config-check hooks-found #(#'resolution/commit-resolution! "/repo" "t" [] 1))]
      (is (= "add" (get-in result [:error :data :git-result :config-refusal :step])))
      (is (nil? started)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-git-test)
  :leave-this-here)
