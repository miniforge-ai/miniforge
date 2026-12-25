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
(ns ai.miniforge.dag-executor.protocols.impl.worktree-test
  "Tests for the worktree executor: concurrent-add lock and fallback strategy."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.string :as str]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.impl.worktree.config :as settings]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as timed-process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.protocols.impl.worktree-git-mock :as git-mock]
   [ai.miniforge.dag-executor.protocols.impl.worktree.archive :as worktree-archive]
   [ai.miniforge.dag-executor.protocols.impl.worktree.archive-steps :as worktree-archive-steps]
   [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree-executor]
   [ai.miniforge.dag-executor.protocols.impl.worktree.paths :as worktree-paths]
   [ai.miniforge.dag-executor.protocols.impl.worktree.provision :as worktree-provision]
   [ai.miniforge.dag-executor.result :as result]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} interrupt-submodule! [& args]
  (if (= "submodule" (first (git-mock/subcommand args)))
    (do (.interrupt (Thread/currentThread)) {:exit runtime-process/interrupted-exit-code :out "" :err "fixture cancelled Git command"})
    {:exit 0 :out "" :err ""}))

(defn- ^{:stratum 0} cancellation-state [context]
  {:failure (:throwable context) :interrupted? (.isInterrupted (Thread/currentThread))})

(defn- ^{:stratum 0} submodule-status-result [marker & args]
  (let [status? (= ["submodule" "status"] (take 2 (git-mock/subcommand args)))
        stdout (if status? (str marker "a0123456789012345678901234567890123456789 standards/miniforge\n") "")]
    {:exit 0 :err "" :out stdout}))

(deftest ^{:stratum 0} test-bounded-git-delegates-the-deadline-and-argv-to-the-owned-process-runner
  (let [seen (atom nil)
        timeout-ms (get (config/load-config-resource settings/resource-path) :submodule-timeout-ms)]
    (with-redefs [timed-process/run-runtime-timed (fn [& args] (reset! seen (vec args)) {:exit 124 :out "" :err "deadline"})]
      (is (= 124 (:exit (worktree/run-git {:timeout-ms timeout-ms} "-C" "/tmp/worktree" "submodule" "update"))))
      (is (= [timeout-ms {:runtime/executable "git"} "-C" "/tmp/worktree" "submodule" "update"] @seen)))))

;; ============================================================================
;; create-worktree: lock and fallback strategy
;; ============================================================================
(deftest ^{:stratum 0} test-a-base-lookup-resolves-only-a-full-object-id
  (testing "given a lookup that exits 0 with no output, blank output, a path
            or an abbreviated sha → nothing resolves"
    (doseq [output [nil false :not-a-sha 42 " \n" "docs\n" "/tmp/repo\n" "abc1234\n"]]
      (with-redefs [worktree/run-git (fn [& _] {:exit 0 :out output :err ""})]
        (is (nil? (#'worktree/resolve-branch-sha "/tmp/repo" "main" nil))
            (str "ignored " (pr-str output)))))))

(deftest ^{:stratum 0} create-worktree-succeeds-on-first-attempt-test
  (testing "returns ok with worktree-path when git worktree add -b succeeds immediately"
    (with-redefs [worktree/run-git     (git-mock/with-base (fn [& _] {:exit 0 :out "" :err ""}))
                  worktree/run-shell   (fn [& _] {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)]
        (is (result/ok? r))
        (is (= "/tmp/base/task-abc" (:worktree-path (:data r))))))))

(deftest ^{:stratum 0} test-invalid-provisioning-config-does-not-create-a-worktree
  (let [calls (atom [])]
    (with-redefs [config/load-config-resource (constantly {:submodule-timeout-ms 0})
                  worktree/run-git (fn [& args] (swap! calls conj args))
                  worktree-paths/ensure-directory (fn [path] (swap! calls conj path))]
      (is (thrown? AssertionError
                   (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)))
      (is (empty? @calls)))))

(deftest ^{:stratum 0} test-pinned-submodules-are-ready-before-acquisition-succeeds
  (let [calls (atom [])]
    (with-redefs [worktree/run-git (git-mock/with-base (fn [& args] (swap! calls conj (vec args)) {:exit 0 :out "" :err ""}))
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (is (result/ok? (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)))
      (let [[updated status] (take-last 2 @calls)]
        (is (= ["-C" "/tmp/base/task-abc" "submodule" "update" "--init" "--recursive" "--checkout" "--" "."] (rest updated)))
        (is (= ["submodule" "status" "--recursive" "--" "."] (git-mock/subcommand status)))
        (is (<= 1 (get-in status [0 :timeout-ms]) (get-in updated [0 :timeout-ms])))
        (is (= ["worktree" "add"] (take 2 (git-mock/subcommand (last (drop-last 2 @calls))))))))))

(deftest ^{:stratum 0} test-submodule-initialization-failure-is-not-a-ready-worktree
  (let [rolled-back (atom nil)]
    (with-redefs [worktree/run-git (git-mock/with-base (fn [& args]
                                 (if (= "submodule" (first (git-mock/subcommand args)))
                                   {:exit 1 :out "" :err "pinned revision unavailable"}
                                   {:exit 0 :out "" :err ""})))
                worktree/remove-worktree (fn [path] (reset! rolled-back path) (result/ok {}))
                worktree-paths/ensure-directory (fn [_] nil)
                worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
    (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)]
      (is (result/err? r))
      (is (= :worktree-submodule-init-failed (get-in r [:error :code])))
      (is (= "pinned revision unavailable" (get-in r [:error :message])))
      (is (= "/tmp/base/task-abc" @rolled-back))))))

(deftest ^{:stratum 0} create-worktree-resolves-branch-to-sha-before-add-test
  (testing "the parent branch is resolved to its sha before `worktree add -b` so the
            command works even when that branch is already checked out elsewhere"
    (let [add-args (atom nil)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= (git-mock/base-lookup "main") tail)
                          {:exit 0 :out (str git-mock/base-sha "\n") :err ""}

                          ;; Tight match on `worktree add` specifically —
                          ;; `(some #{"worktree" "add"} args)` would also
                          ;; trigger on `worktree prune` from the cleanup
                          ;; path and read the wrong call's args.
                          (= ["worktree" "add"] (take 2 tail))
                          (do (reset! add-args (vec args))
                              {:exit 0 :out "" :err ""})

                          :else {:exit 0 :out "" :err ""})))
                    worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)
        ;; Final positional arg of `worktree add` should be the resolved sha,
        ;; not the literal branch name. Without this, `git worktree add -b
        ;; new path main` fails when main is already checked out in another
        ;; worktree (the common case for `bb dogfood` from a feature branch).
        (is (= git-mock/base-sha (last @add-args))
            "create-worktree must pass the resolved sha to `worktree add`, not the branch name")))))

(deftest ^{:stratum 0} create-worktree-retries-after-cleanup-on-first-failure-test
  (testing "cleans up stale branch/dir and retries -b when first add fails"
    (let [add-b-calls (atom 0)]
      (with-redefs [worktree/run-git
                    (git-mock/with-base (fn [& args]
                      (if (some #{"add"} args)
                        (if (zero? (swap! add-b-calls inc))
                          {:exit 0 :out "" :err ""}
                          ;; First add-b fails; second succeeds
                          (if (= 1 @add-b-calls)
                            {:exit 1 :out "" :err "fatal: branch already exists"}
                            {:exit 0 :out "" :err ""}))
                        {:exit 0 :out "" :err ""})))
                    worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)]
          (is (result/ok? r))
          (is (= "/tmp/base/task-abc" (:worktree-path (:data r)))))))))

(defn- ^{:stratum 0} add-b-failing
  "`create-worktree` for task-abc at main, OPTS its options, with every
   `git worktree add -b` failing with GIT-ERROR, main's rev-parse giving
   BASE-SHA (nil: main does not resolve, here or on origin), and the
   repository's common git dir COMMON-DIR. Returns [result git-calls]."
  [opts git-error base-sha common-dir]
  (let [git-calls (atom [])]
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (swap! git-calls conj (vec args))
                    (cond
                      (and (some #{"add"} args) (some #{"-b"} args)) {:exit 128 :out "" :err git-error}
                      (some #{"--git-common-dir"} args)              {:exit 0 :out (str common-dir "\n") :err ""}
                      (and (some #{"rev-parse"} args) (nil? base-sha)) {:exit 128 :out "" :err "fatal: bad revision"}
                      (some #{"rev-parse"} args)                     {:exit 0 :out (str base-sha "\n") :err ""}
                      (some #{"remote"} args)                        {:exit 0 :out "origin\n" :err ""}
                      :else                                          {:exit 0 :out "" :err ""}))
                  worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" opts) @git-calls])))

(def ^{:stratum 0} ^:private a-sha "0123456789012345678901234567890123456789")

(defn- ^{:stratum 0} resolving
  "`create-worktree` for task-abc at develop with `git worktree add`
   succeeding, where REV-PARSE maps each rev-parse's last argument to its
   sha (absent: it does not resolve) and REMOTES are the repo's remotes.
   Returns [result git-calls]."
  [rev-parse remotes]
  (let [git-calls (atom [])]
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (swap! git-calls conj (vec args))
                    (cond
                      (some #{"rev-parse"} args)
                      (if-let [sha (get rev-parse (last args))]
                        {:exit 0 :out (str sha "\n") :err ""}
                        {:exit 128 :out "" :err "fatal: bad revision"})
                      (some #{"remote"} args) {:exit 0 :out (apply str (map #(str % "\n") remotes)) :err ""}
                      :else                   {:exit 0 :out "" :err ""}))
                  worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "develop" {}) @git-calls])))

(deftest ^{:stratum 0} test-a-governed-placeholder-fails-when-every-add-fails
  (testing "given a governed placeholder whose -b retry and --detach adds all fail → :worktree-create-failed"
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (if (some #{"add"} args)
                      {:exit 1 :out "" :err "fatal: cannot create worktree"}
                      {:exit 0 :out "" :err ""}))
                  worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                  {:detached-fallback? true})]
        (is (not (result/ok? r)))
        (is (= :worktree-create-failed (get-in r [:error :code])))))))

(deftest ^{:stratum 0} worktree-lock-is-present-test
  (testing "worktree-lock is an Object used to serialize concurrent git add calls"
    (is (some? @#'worktree-provision/worktree-lock))
    (is (instance? Object @#'worktree-provision/worktree-lock))))

;; ============================================================================
;; create-worktree: a governed run's deadline (N11 §2.2)
;; ============================================================================
(deftest ^{:stratum 0} create-worktree-past-the-deadline-runs-no-git-test
  (let [calls (atom [])]
    (with-redefs [worktree/run-git (fn [& args] (swap! calls conj args) {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                  {:deadline-ms (System/currentTimeMillis)})]
        (is (= :timeout (get-in r [:error :code])))
        (is (empty? @calls))))))

(deftest ^{:stratum 0} create-worktree-waits-for-the-lock-only-until-the-deadline-test
  (testing "another worktree holds the lock; a deadline 50 ms ahead ends the
            wait with :timeout, and no git command runs"
    (let [lock @#'worktree-provision/worktree-lock
          held (promise)
          release (promise)
          calls (atom [])
          holder (future (.lock ^ReentrantLock lock)
                         (deliver held true)
                         (deref release 5000 nil)
                         (.unlock ^ReentrantLock lock))]
      (with-redefs [worktree/run-git (fn [& args] (swap! calls conj args) {:exit 0 :out "" :err ""})
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        @held
        (try
          (let [started (System/currentTimeMillis)
                r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                      {:deadline-ms (+ started 50)})]
            (is (= :timeout (get-in r [:error :code])))
            (is (< (- (System/currentTimeMillis) started) 1000))
            (is (empty? @calls)))
          (finally
            (deliver release true)
            @holder))))))

(deftest ^{:stratum 0} create-worktree-serializes-git-worktree-add-across-threads-test
  (testing "two worktrees at once, one with a deadline and one without: the
            second waits for the lock while the first is inside its
            `git worktree add`, and its own add starts only after that one
            ends"
    (let [lock       @#'worktree-provision/worktree-lock
          events     (atom [])
          a-in-add   (promise)
          release-a  (promise)
          b-waiting  (promise)
          ;; The lock the second worktree, which has no deadline, waits on
          ;; with `lock`: it says so when that wait starts.
          watched    (proxy [ReentrantLock] []
                       (lock [] (deliver b-waiting true) (proxy-super lock)))
          bound-ms   5000]
      (with-redefs [worktree-provision/worktree-lock watched
                    worktree/run-git (git-mock/with-base (fn [& args]
                                       (when (= ["worktree" "add"] (take 2 (git-mock/subcommand args)))
                                         (let [task (some #{"task-a" "task-b"} args)]
                                           (swap! events conj [task :start])
                                           (when (= "task-a" task)
                                             (deliver a-in-add true)
                                             (deref release-a bound-ms nil))
                                           (swap! events conj [task :end])))
                                       {:exit 0 :out "" :err ""}))
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (let [create (fn [task deadline]
                       (future (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" task "main" {:deadline-ms deadline})))
              a (create "task-a" (+ (System/currentTimeMillis) 60000))]
          (is (true? (deref a-in-add bound-ms false)))
          (let [b (create "task-b" nil)]
            (is (true? (deref b-waiting bound-ms false)) "the second waits for the lock")
            (deliver release-a true)
            (is (every? result/ok? [(deref a bound-ms nil) (deref b bound-ms nil)]))
            (is (= [["task-a" :start] ["task-a" :end] ["task-b" :start] ["task-b" :end]] @events))))))
    (is (not (.isLocked ^ReentrantLock @#'worktree-provision/worktree-lock)))))

(deftest ^{:stratum 0} create-worktree-under-a-held-lock-is-reentrant-test
  (let [lock ^ReentrantLock @#'worktree-provision/worktree-lock]
    (with-redefs [worktree/run-git (git-mock/with-base (fn [& _] {:exit 0 :out "" :err ""}))
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (.lock lock)
      (try
        (is (result/ok? (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                            {:deadline-ms (+ (System/currentTimeMillis) 60000)})))
        (is (= 1 (.getHoldCount lock)) "it released its own hold and no other")
        (finally
          (.unlock lock))))
    (is (not (.isLocked lock)))))

(deftest ^{:stratum 0} create-worktree-bounds-git-by-the-deadline-test
  (let [calls (atom [])]
    (with-redefs [worktree/run-git (git-mock/with-base (fn [& args] (swap! calls conj (vec args)) {:exit 0 :out "" :err ""}))
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (is (result/ok? (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                          {:deadline-ms (+ (System/currentTimeMillis) 60000)})))
      (let [timeout-of (fn [sub] (some #(when (= sub (take (count sub) (git-mock/subcommand %))) (get-in % [0 :timeout-ms]))
                                       @calls))]
        (is (<= 1 (timeout-of (git-mock/base-lookup "main")) 60000) "resolving the base ends by the deadline")
        (is (<= 1 (timeout-of ["worktree" "add"]) 60000) "the add ends by the deadline")
        (is (<= 1 (timeout-of ["submodule" "update"]) 60000)
            "the submodules get the time left, not the configured 120 s")))))

(defn- ^{:stratum 0} expiring-at
  "`create-worktree` for task-abc with a deadline that passes during the
   git command WHEN matches, or once the lock is taken when it matches
   [:lock]. EXITS maps a git subcommand's first two words to its exit, 0
   for the rest. OPTS are create-worktree's, besides the deadline.
   Returns [result git-and-shell-calls]."
  [when? exits opts]
  (let [calls    (atom [])
        expired? (atom false)
        lock-by! deadline/lock-by!
        record   (fn [& args]
                   (let [whole (vec (git-mock/subcommand args))
                         sub   (if (= "rev-parse" (first whole)) whole (vec (take 2 whole)))]
                     (swap! calls conj (if (= "rm" (first args)) ["rm"] sub))
                     (when (when? sub) (reset! expired? true))
                     {:exit (get exits sub 0)
                      :out  (if (= (git-mock/base-lookup "main") sub) (str git-mock/base-sha "\n") "")
                      :err  "git error"}))]
    (with-redefs [deadline/past? (fn [deadline-ms] (and (some? deadline-ms) @expired?))
                  deadline/lock-by! (fn [lock deadline-ms]
                                      (let [taken (lock-by! lock deadline-ms)]
                                        (when (when? [:lock]) (reset! expired? true))
                                        taken))
                  worktree/run-git record
                  worktree/run-shell record
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                           (assoc opts :deadline-ms (+ (System/currentTimeMillis) 60000)))
       @calls])))

(def ^{:stratum 0} ^:private removal
  "What `remove-attempt!` runs, in order."
  [["rm"] ["worktree" "unlock"] ["worktree" "prune"] ["branch" "-D"]])

(defn- ^{:stratum 0} deadline-error? [r]
  (and (= :timeout (get-in r [:error :code]))
       (= (messages/t :worktree/deadline-passed) (get-in r [:error :message]))))

(deftest ^{:stratum 0} acquire-gives-the-worktree-the-runs-deadline-test
  (let [seen (atom [])]
    (with-redefs [worktree-provision/create-worktree (fn [& args] (swap! seen conj (last args))
                                                       (result/err :worktree-create-failed "stub"))]
      (doseq [env-config [{:deadline-ms 42 :execution-mode :governed} {:deadline-ms 42} {}]]
        (proto/acquire-environment! (worktree-executor/create-worktree-executor {:base-path "/tmp/base"})
                                    (random-uuid) env-config))
      (is (= [{:deadline-ms 42 :detached-fallback? true}
              {:deadline-ms 42 :detached-fallback? false}
              {:deadline-ms nil :detached-fallback? false}]
             @seen)
          "only a governed run's worktree may fall back to a detached HEAD"))))

;; ============================================================================
;; persist-workspace! / restore-workspace! (no-op for worktree)
;; ============================================================================
(deftest ^{:stratum 0} archive-bundle-recovers-from-detached-head-test
  (testing "detached-HEAD scratch gets a real branch before bundling so the
            bundle records refs/heads/<name>, not bare HEAD"
    ;; Regression: the dogfood of PR #732 caught this — when create-worktree
    ;; falls back to `--detach`, archive-bundle! used to record the literal
    ;; string \"HEAD\" as the branch name. The bundle then advertised only
    ;; HEAD (legacy `base..HEAD` shape), which the harvest CLI correctly
    ;; refused to fetch. ensure-named-branch! creates `task-<id>` at HEAD
    ;; before any of the rest of the pipeline runs.
    (let [checkout-args (atom nil)
          bundle-args (atom nil)
          status-calls (atom 0)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          ;; Scratch is detached — abbrev-ref returns the literal "HEAD"
                          (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                          {:exit 0 :out "HEAD\n" :err ""}

                          ;; ensure-named-branch! runs `checkout -B <name>`
                          ;; (-B, not -b — idempotent across reruns, doesn't
                          ;; fail if the branch name already exists from a
                          ;; previous run with the same task-id)
                          (and (= "checkout" (first tail))
                               (= "-B" (second tail)))
                          (do (reset! checkout-args (vec tail))
                              {:exit 0 :out "" :err ""})

                          (= ["status" "--porcelain"] tail)
                          (do (swap! status-calls inc)
                              (if (= 1 @status-calls)
                                {:exit 0 :out " M file.clj\n" :err ""}
                                {:exit 0 :out "" :err ""}))

                          (= "rev-list" (first tail))
                          {:exit 0 :out "1\n" :err ""}

                          (= "rev-parse" (first tail))
                          {:exit 0 :out "abc123\n" :err ""}

                          (= "bundle" (first tail))
                          (do (reset! bundle-args (vec tail))
                              {:exit 0 :out "" :err ""})

                          :else {:exit 0 :out "" :err ""})))
                    worktree-archive-steps/ensure-archive-dir (fn [d] d)]
        (let [r (worktree-archive/archive-bundle! "/tmp/scratch"
                                          {:archive-dir "/tmp/test-archive"
                                           :task-id     "abc"
                                           :base-ref    "main"})]
          (is (result/ok? r))
          ;; Real branch name was created via `checkout -B` (force-reset)
          ;; rather than `-b` (create-only) so reruns with the same task-id
          ;; don't fail on a leftover ref from an earlier run.
          (is (= ["checkout" "-B" "task-abc"] @checkout-args))
          ;; Bundle uses the new branch name, not "HEAD"
          (is (= ["bundle" "create" "/tmp/test-archive/abc.bundle"
                  "task-abc" "--not" "main"]
                 @bundle-args))
          (is (= "task-abc" (get-in r [:data :branch]))
              "result reports the materialized branch name so callers know
               which ref name to fetch"))))))

(deftest ^{:stratum 0} archive-bundle-recovery-branch-no-double-prefix-test
  (testing "recovery branch name is not double-prefixed when task-id already
            starts with `task-`"
    ;; persist-workspace! defaults :task-id to environment-id, which the
    ;; executor names `task-<8-char-uuid>`. Naively prepending `task-` here
    ;; would yield `task-task-<id>` — verbose and hard to grep for in logs.
    (let [checkout-args (atom nil)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                          {:exit 0 :out "HEAD\n" :err ""}

                          (and (= "checkout" (first tail))
                               (= "-B" (second tail)))
                          (do (reset! checkout-args (vec tail))
                              {:exit 0 :out "" :err ""})

                          :else {:exit 0 :out "" :err ""})))
                    worktree-archive-steps/ensure-archive-dir (fn [d] d)]
        (worktree-archive/archive-bundle! "/tmp/scratch"
                                  {:archive-dir "/tmp/test-archive"
                                   :task-id     "task-already-prefixed"
                                   :base-ref    "main"})
        (is (= ["checkout" "-B" "task-already-prefixed"] @checkout-args)
            "task-id already starts with `task-` so the prefix is not added again")))))

(deftest ^{:stratum 0} persist-workspace-clean-worktree-no-changes-test
  (testing "persist-workspace! reports no-changes when the scratch worktree is clean"
    (let [executor (worktree-executor/create-worktree-executor {})
          calls (atom [])]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (swap! calls conj (vec args))
                      (cond
                        ;; rev-parse --abbrev-ref HEAD → some branch name
                        (= ["rev-parse" "--abbrev-ref" "HEAD"] (git-mock/subcommand args))
                        {:exit 0 :out "task-1\n" :err ""}
                        ;; status --porcelain → empty (clean)
                        (= ["status" "--porcelain"] (git-mock/subcommand args))
                        {:exit 0 :out "" :err ""}
                        ;; rev-list --count → 0 (no commits ahead of base)
                        (= "rev-list" (nth args 2))
                        {:exit 0 :out "0\n" :err ""}
                        :else {:exit 0 :out "" :err ""}))]
        (let [r (proto/persist-workspace! executor "env-1"
                                          {:branch "task-1" :base-branch "main"})]
          (is (result/ok? r))
          (is (false? (get-in r [:data :persisted?])))
          (is (true? (get-in r [:data :no-changes?]))))))))

(deftest ^{:stratum 0} persist-workspace-dirty-bundles-test
  (testing "persist-workspace! commits dirty changes and writes a bundle"
    (let [executor (worktree-executor/create-worktree-executor {})
          status-calls (atom 0)
          bundle-args (atom nil)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                          {:exit 0 :out "task-1\n" :err ""}

                          (= ["status" "--porcelain"] tail)
                          (do (swap! status-calls inc)
                              ;; Dirty before commit, clean after
                              (if (= 1 @status-calls)
                                {:exit 0 :out " M src/foo.clj\n" :err ""}
                                {:exit 0 :out "" :err ""}))

                          (= "rev-list" (first tail))
                          {:exit 0 :out "1\n" :err ""}

                          (= "rev-parse" (first tail))
                          {:exit 0 :out "abc123\n" :err ""}

                          (= "bundle" (first tail))
                          (do (reset! bundle-args (vec tail))
                              {:exit 0 :out "" :err ""})

                          :else {:exit 0 :out "" :err ""})))
                    worktree-archive-steps/ensure-archive-dir
                    (fn [d] d)]
        (let [r (proto/persist-workspace!
                 executor "env-1"
                 {:branch "task-1"
                  :base-branch "main"
                  :archive-dir "/tmp/test-archive"
                  :task-id "env-1"})]
          (is (result/ok? r))
          (is (true? (get-in r [:data :persisted?])))
          (is (= "abc123" (get-in r [:data :commit-sha])))
          (is (= "/tmp/test-archive/env-1.bundle"
                 (get-in r [:data :bundle-path])))
          (is (= ["bundle" "create" "/tmp/test-archive/env-1.bundle"
                  "task-1" "--not" "main"]
                 @bundle-args)))))))

(deftest ^{:stratum 0} restore-workspace-fetches-from-bundle-test
  (testing "restore-workspace! fetches the branch back into the host repo"
    (let [executor (worktree-executor/create-worktree-executor {})
          fetch-args (atom nil)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (when (= "fetch" (nth args 2 nil))
                        (reset! fetch-args (vec args)))
                      {:exit 0 :out "" :err ""})]
        (let [r (proto/restore-workspace!
                 executor "env-1"
                 {:host-repo-path "/host/repo"
                  :bundle-path    "/tmp/checkpoints/env-1.bundle"
                  :branch         "task-1"})]
          (is (result/ok? r))
          (is (true? (get-in r [:data :restored?])))
          (is (= "task-1" (get-in r [:data :branch])))
          (is (= ["-C" "/host/repo" "fetch"
                  "/tmp/checkpoints/env-1.bundle" "task-1:task-1"]
                 @fetch-args)))))))

(deftest ^{:stratum 0} restore-workspace-accepts-already-checked-out-branch-test
  (testing "restore succeeds when the checked-out branch already contains the bundled commit"
    (let [executor (worktree-executor/create-worktree-executor {})
          calls (atom [])]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (swap! calls conj (vec args))
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["fetch" "/tmp/checkpoints/env-1.bundle" "task-1:task-1"] tail)
                          {:exit 128
                           :out ""
                           :err "fatal: refusing to fetch into branch 'refs/heads/task-1' checked out"}

                          (= ["fetch" "/tmp/checkpoints/env-1.bundle"
                              "task-1:refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "" :err ""}

                          (= ["rev-parse" "task-1"] tail)
                          {:exit 0 :out "abc123\n" :err ""}

                          (= ["rev-parse" "refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "abc123\n" :err ""}

                          (= ["merge-base" "--is-ancestor" "abc123" "abc123"] tail)
                          {:exit 0 :out "" :err ""}

                          (= ["update-ref" "-d" "refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "" :err ""}

                          :else {:exit 1 :out "" :err (str "unexpected git call " tail)})))]
        (let [r (proto/restore-workspace!
                 executor "env-1"
                 {:host-repo-path "/host/repo"
                  :bundle-path    "/tmp/checkpoints/env-1.bundle"
                  :branch         "task-1"})]
          (is (result/ok? r))
          (is (true? (get-in r [:data :already-checked-out?])))
          (is (some #(= ["-C" "/host/repo" "update-ref" "-d"
                         "refs/miniforge/resume/task-1"] %)
                    @calls)))))))

(deftest ^{:stratum 0} restore-workspace-surfaces-resume-fetch-failure-test
  (testing "checked-out branch fallback reports resume-ref fetch failures and cleans up"
    (let [executor (worktree-executor/create-worktree-executor {})
          calls (atom [])]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (swap! calls conj (vec args))
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["fetch" "/tmp/checkpoints/env-1.bundle" "task-1:task-1"] tail)
                          {:exit 128
                           :out ""
                           :err "fatal: refusing to fetch into branch 'refs/heads/task-1' checked out"}

                          (= ["fetch" "/tmp/checkpoints/env-1.bundle"
                              "task-1:refs/miniforge/resume/task-1"] tail)
                          {:exit 128 :out "" :err "fatal: bad bundle"}

                          (= ["update-ref" "-d" "refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "" :err ""}

                          :else {:exit 1 :out "" :err (str "unexpected git call " tail)})))]
        (let [r (proto/restore-workspace!
                 executor "env-1"
                 {:host-repo-path "/host/repo"
                  :bundle-path    "/tmp/checkpoints/env-1.bundle"
                  :branch         "task-1"})]
          (is (result/err? r))
          (is (= "fatal: bad bundle" (get-in r [:error :message])))
          (is (some #(= ["-C" "/host/repo" "update-ref" "-d"
                         "refs/miniforge/resume/task-1"] %)
                    @calls)))))))

(deftest ^{:stratum 0} restore-workspace-errors-when-checked-out-branch-lacks-bundle-tip-test
  (testing "checked-out branch fallback rejects stale branches and cleans up"
    (let [executor (worktree-executor/create-worktree-executor {})
          calls (atom [])]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (swap! calls conj (vec args))
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["fetch" "/tmp/checkpoints/env-1.bundle" "task-1:task-1"] tail)
                          {:exit 128
                           :out ""
                           :err "fatal: refusing to fetch into branch 'refs/heads/task-1' checked out"}

                          (= ["fetch" "/tmp/checkpoints/env-1.bundle"
                              "task-1:refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "" :err ""}

                          (= ["rev-parse" "task-1"] tail)
                          {:exit 0 :out "branch-sha\n" :err ""}

                          (= ["rev-parse" "refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "bundle-sha\n" :err ""}

                          (= ["merge-base" "--is-ancestor" "bundle-sha" "branch-sha"] tail)
                          {:exit 1 :out "" :err ""}

                          (= ["update-ref" "-d" "refs/miniforge/resume/task-1"] tail)
                          {:exit 0 :out "" :err ""}

                          :else {:exit 1 :out "" :err (str "unexpected git call " tail)})))]
        (let [r (proto/restore-workspace!
                 executor "env-1"
                 {:host-repo-path "/host/repo"
                  :bundle-path    "/tmp/checkpoints/env-1.bundle"
                  :branch         "task-1"})]
          (is (result/err? r))
          (is (= "Checked-out branch does not contain bundled checkpoint commit"
                 (get-in r [:error :message])))
          (is (some #(= ["-C" "/host/repo" "update-ref" "-d"
                         "refs/miniforge/resume/task-1"] %)
                    @calls)))))))

(deftest ^{:stratum 0} persist-workspace-base-ref-never-falls-back-to-task-branch-test
  (testing "persist-workspace! does NOT use the task branch as base-ref fallback"
    ;; Regression: the original fallback chain was
    ;;   (or :base-branch :base-ref :branch \"main\")
    ;; which made commits-ahead compute task-branch..HEAD = 0, silently
    ;; skipping bundle creation when callers passed :branch but not
    ;; :base-branch. The current chain stops at default-base-ref ('main').
    (let [executor (worktree-executor/create-worktree-executor {})
          rev-list-args (atom nil)]
      (with-redefs [worktree/run-git
                    (fn [& args]
                      (let [tail (git-mock/subcommand args)]
                        (cond
                          (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                          {:exit 0 :out "task-1\n" :err ""}

                          (= ["status" "--porcelain"] tail)
                          {:exit 0 :out " M src/foo.clj\n" :err ""}

                          (= "rev-list" (first tail))
                          (do (reset! rev-list-args (vec tail))
                              {:exit 0 :out "1\n" :err ""})

                          (= "rev-parse" (first tail))
                          {:exit 0 :out "abc123\n" :err ""}

                          (= "bundle" (first tail))
                          {:exit 0 :out "" :err ""}

                          :else {:exit 0 :out "" :err ""})))
                    worktree-archive-steps/ensure-archive-dir (fn [d] d)]
        (proto/persist-workspace! executor "env-1"
                                  ;; Caller passes :branch but no :base-branch
                                  ;; — the executor must NOT use task-1 as base.
                                  {:branch "task-1"
                                   :archive-dir "/tmp/test-archive"
                                   :task-id "env-1"})
        (is (some? @rev-list-args))
        (is (some #(re-matches #"main\.\.HEAD" %) @rev-list-args)
            "rev-list must compare against the default base ('main'),
             not against the task branch")))))

(deftest ^{:stratum 0} archive-bundle-surfaces-status-failure-test
  (testing "git status failure returns result/err — not a silent no-changes"
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (let [tail (git-mock/subcommand args)]
                      (cond
                        (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                        {:exit 0 :out "task-1\n" :err ""}

                        (= ["status" "--porcelain"] tail)
                        {:exit 128 :out "" :err "fatal: not a git repository"}

                        :else {:exit 0 :out "" :err ""})))]
      (let [r (worktree-archive/archive-bundle! "/tmp/scratch"
                                        {:archive-dir "/tmp/test-archive"
                                         :task-id     "env-1"
                                         :base-ref    "main"})]
        (is (result/err? r))
        (is (= :archive-status-failed (get-in r [:error :code]))
            "git status failure must bubble up; the previous code silently
             treated non-zero exit as 'no changes' and dropped the persist")))))

(deftest ^{:stratum 0} archive-bundle-surfaces-rev-list-failure-test
  (testing "git rev-list failure returns result/err — not a silent zero"
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (let [tail (git-mock/subcommand args)]
                      (cond
                        (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                        {:exit 0 :out "task-1\n" :err ""}

                        (= ["status" "--porcelain"] tail)
                        {:exit 0 :out "" :err ""}

                        (= "rev-list" (first tail))
                        {:exit 128 :out "" :err "fatal: bad revision"}

                        :else {:exit 0 :out "" :err ""})))]
      (let [r (worktree-archive/archive-bundle! "/tmp/scratch"
                                        {:archive-dir "/tmp/test-archive"
                                         :task-id     "env-1"
                                         :base-ref    "main"})]
        (is (result/err? r))
        (is (= :archive-rev-list-failed (get-in r [:error :code]))
            "rev-list failure must bubble up rather than be coerced to 0")))))

(deftest ^{:stratum 0} archive-bundle-fails-cleanly-on-bundle-error-test
  (testing "archive-bundle! returns an err result when git bundle fails"
    (with-redefs [worktree/run-git
                  (fn [& args]
                    (let [tail (git-mock/subcommand args)]
                      (cond
                        (= ["rev-parse" "--abbrev-ref" "HEAD"] tail)
                        {:exit 0 :out "task-1\n" :err ""}

                        (= ["status" "--porcelain"] tail)
                        {:exit 0 :out " M src/foo.clj\n" :err ""}

                        (= "rev-list" (first tail))
                        {:exit 0 :out "1\n" :err ""}

                        (= "bundle" (first tail))
                        {:exit 128 :out "" :err "fatal: refusing to create empty bundle"}

                        :else {:exit 0 :out "" :err ""})))
                  worktree-archive-steps/ensure-archive-dir (fn [d] d)]
      (let [r (worktree-archive/archive-bundle! "/tmp/scratch"
                                        {:archive-dir "/tmp/test-archive"
                                         :task-id     "env-1"
                                         :base-ref    "main"})]
        (is (result/err? r))
        (is (= :archive-bundle-failed (get-in r [:error :code])))))))

;; ============================================================================
;; default-base-path — survives reboots + config-aware resolution
;; ============================================================================
(deftest ^{:stratum 0} default-base-path-lives-under-miniforge-home-not-tmp-test
  ;; Regression for the 2026-04-17 gates-workflow data-loss incident:
  ;; the old `/tmp/miniforge-worktrees` default got wiped on macOS
  ;; tmpfs cleanup, taking 8+ minutes of working code with it. The
  ;; default sits under the miniforge home, next to checkpoints.
  (with-redefs [config/miniforge-home (constantly "/mf-home")]
    (testing "default-base-path is <miniforge-home>/worktrees"
      (is (= "/mf-home/worktrees" (worktree-paths/default-base-path))))))

(deftest ^{:stratum 0} default-base-path-without-miniforge-home-is-under-user-home-test
  (testing "with MINIFORGE_HOME unset, the home is <user.home>/.miniforge"
    (with-redefs [config/miniforge-home-override (constantly nil)]
      (is (= (str (System/getProperty "user.home") "/.miniforge/worktrees")
             (worktree-paths/default-base-path))))))

(deftest ^{:stratum 0} default-base-path-reads-workflow-worktree-root-from-config-test
  (testing "default-base-path with config map returns :workflow/worktree-root when present"
    (let [custom "/custom/worktrees"
          p (worktree-paths/default-base-path {:workflow/worktree-root custom})]
      (is (= custom p)
          "config :workflow/worktree-root overrides the miniforge-home default")))

  (with-redefs [config/miniforge-home (constantly "/mf-home")]
    (testing "default-base-path with empty config falls back to <miniforge-home>/worktrees"
      (is (= "/mf-home/worktrees" (worktree-paths/default-base-path {}))))

    (testing "default-base-path with nil :workflow/worktree-root falls back the same way"
      (is (= "/mf-home/worktrees" (worktree-paths/default-base-path {:workflow/worktree-root nil}))))))

(deftest ^{:stratum 0} default-base-path-tmp-opt-in-via-config-test
  (testing "/tmp-rooted path is valid when explicitly set via :workflow/worktree-root"
    (let [tmp-path "/tmp/miniforge-worktrees-ci"
          p (worktree-paths/default-base-path {:workflow/worktree-root tmp-path})]
      (is (= tmp-path p)
          "/tmp opt-in works when caller sets :workflow/worktree-root explicitly"))))

(deftest ^{:stratum 0} create-worktree-executor-uses-new-default-test
  (testing "create-worktree-executor with no :base-path picks up the home default"
    (let [exec (worktree-executor/create-worktree-executor {})]
      (is (= (worktree-paths/default-base-path) (:base-path exec)))))

  (testing "explicit :base-path override still works (CI ephemeral runs opt in)"
    (let [exec (worktree-executor/create-worktree-executor
                {:base-path "/tmp/miniforge-worktrees-ci"})]
      (is (= "/tmp/miniforge-worktrees-ci" (:base-path exec))))))

(deftest ^{:stratum 0} create-worktree-executor-reads-workflow-worktree-root-test
  (testing ":workflow/worktree-root in config is used as base-path when :base-path absent"
    (let [exec (worktree-executor/create-worktree-executor
                {:workflow/worktree-root "/configured/worktrees"})]
      (is (= "/configured/worktrees" (:base-path exec))
          "executor picks up :workflow/worktree-root from user config")))

  (testing ":base-path takes priority over :workflow/worktree-root"
    (let [exec (worktree-executor/create-worktree-executor
                {:base-path "/explicit/override"
                 :workflow/worktree-root "/configured/worktrees"})]
      (is (= "/explicit/override" (:base-path exec))
          ":base-path is highest priority, overrides :workflow/worktree-root"))))

;; ============================================================================
;; Legacy /tmp worktree detection
;; ============================================================================
(deftest ^{:stratum 0} check-legacy-tmp-worktrees-does-not-throw-test
  (testing "check-legacy-tmp-worktrees! is safe to call regardless of filesystem state"
    ;; No assertion on output — just verify it never throws.
    (is (nil? (worktree-paths/check-legacy-tmp-worktrees!)))))

(deftest ^{:stratum 0} create-worktree-calls-legacy-check-test
  (testing "create-worktree invokes check-legacy-tmp-worktrees! as advisory step"
    (let [check-called? (atom false)]
      (with-redefs [worktree-paths/check-legacy-tmp-worktrees!
                    (fn [] (reset! check-called? true))
                    worktree/run-git        (fn [& _] {:exit 0 :out "" :err ""})
                    worktree/run-shell      (fn [& _] {:exit 0 :out "" :err ""})
                    worktree-paths/ensure-directory (fn [_] nil)]
        (worktree-provision/create-worktree "/base" "/repo" "task-x" "main" nil)
        (is @check-called?
            "create-worktree must delegate to check-legacy-tmp-worktrees!")))))

(deftest ^{:stratum 0} check-legacy-tmp-worktrees-never-throws-test
  (testing "check-legacy-tmp-worktrees! is safe against any real filesystem state"
    ;; No mock needed: just runs against real FS. /tmp/miniforge-worktrees
    ;; almost certainly does not exist in CI — but even if it does, the
    ;; function only reads and emits a warning; it never throws.
    (is (nil? (worktree-paths/check-legacy-tmp-worktrees!))
        "must return nil (not throw) in any filesystem state")))

;; ============================================================================
;; default-base-path — tilde expansion
;; ============================================================================
(deftest ^{:stratum 0} default-base-path-expands-tilde-test
  (testing "leading ~/ in :workflow/worktree-root is expanded to user home"
    (let [home (System/getProperty "user.home")
          p    (worktree-paths/default-base-path
                {:workflow/worktree-root "~/.miniforge/worktrees"})]
      (is (= (str home "/.miniforge/worktrees") p)
          "tilde must be substituted with the actual home directory")))

  (testing "absolute path in :workflow/worktree-root is returned unchanged"
    (let [p (worktree-paths/default-base-path
             {:workflow/worktree-root "/absolute/custom/path"})]
      (is (= "/absolute/custom/path" p)
          "absolute path must pass through without modification"))))

;; ============================================================================
;; Legacy /tmp detection — warning content and graceful coexistence
;; ============================================================================
(deftest ^{:stratum 0} check-legacy-tmp-worktrees-warns-with-message-test
  (testing "warning message includes legacy path, migration key, and cleanup command"
    (let [warnings (atom [])]
      ;; Reset the one-shot dedup atom so this test is independent of execution order.
      (reset! worktree-paths/legacy-tmp-warned? false)
      (with-redefs [worktree-paths/legacy-tmp-worktrees-exist? (constantly true)]
        (binding [worktree-paths/*warn-fn* (fn [msg] (swap! warnings conj msg))]
          (worktree-paths/check-legacy-tmp-worktrees!)
          (is (= 1 (count @warnings))
              "exactly one warning is emitted")
          (is (str/includes? (first @warnings) "WARNING")
              "message must include WARNING for operator visibility")
          (is (str/includes? (first @warnings) "/tmp/miniforge-worktrees")
              "message must identify the legacy path")
          (is (str/includes? (first @warnings) ":workflow/worktree-root")
              "message must reference the config key for migration")
          (is (str/includes? (first @warnings) "rm -rf")
              "message must include cleanup command"))))))

(deftest ^{:stratum 0} check-legacy-tmp-worktrees-silent-when-absent-test
  (testing "no warning is emitted when the legacy directory does not exist"
    (let [warnings (atom [])]
      (with-redefs [worktree-paths/legacy-tmp-worktrees-exist? (constantly false)]
        (binding [worktree-paths/*warn-fn* (fn [msg] (swap! warnings conj msg))]
          (worktree-paths/check-legacy-tmp-worktrees!)
          (is (zero? (count @warnings))
              "warning must not fire when legacy path is absent"))))))

(deftest ^{:stratum 0} create-worktree-succeeds-with-legacy-worktrees-present-test
  (testing "create-worktree returns ok even when legacy /tmp worktrees exist"
    ;; Graceful coexistence constraint: a warning is emitted but the worktree
    ;; is still created at the new configured base-path without any error.
    ;; Reset the one-shot dedup atom so this test is independent of execution order.
    (reset! worktree-paths/legacy-tmp-warned? false)
    (let [warned? (atom false)]
      (with-redefs [worktree-paths/legacy-tmp-worktrees-exist? (constantly true)
                    worktree/run-git          (git-mock/with-base (fn [& _] {:exit 0 :out "" :err ""}))
                    worktree/run-shell        (fn [& _] {:exit 0 :out "" :err ""})
                    worktree-paths/ensure-directory (fn [_] nil)]
        (binding [worktree-paths/*warn-fn* (fn [_] (reset! warned? true))]
          (let [r (worktree-provision/create-worktree
                   "/home/user/.miniforge/worktrees"
                   "/repo" "task-coexist" "main" nil)]
            (is (result/ok? r)
                "creation must succeed — the warning is advisory, not an error")
            (is @warned?
                "warning was emitted before creation proceeded")))))))

(deftest ^{:stratum 0} test-an-interrupted-base-lookup-ends-provisioning-before-any-add
  (testing "given the base's rev-parse interrupted, as a cancelled timed git returns it →
            :exec-interrupted with the flag kept, and no add or removal starts"
    (let [calls  (atom [])
          record (fn [& args]
                   (let [whole (vec (git-mock/subcommand args))
                         sub   (cond (= "rm" (first args))       ["rm"]
                                     (= "rev-parse" (first whole)) whole
                                     :else                        (vec (take 2 whole)))]
                     (swap! calls conj sub)
                     (if (= "rev-parse" (first sub))
                       (do (.interrupt (Thread/currentThread))
                           {:exit runtime-process/interrupted-exit-code :out "" :err "fixture cancelled Git command"})
                       {:exit 0 :out "" :err ""})))]
      (with-redefs [worktree/run-git record
                    worktree/run-shell record
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (let [[r interrupted?] (try [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                                         {:deadline-ms (+ (System/currentTimeMillis) 60000)})
                                     (.isInterrupted (Thread/currentThread))]
                                    (finally (Thread/interrupted)))]
          (is (= :exec-interrupted (get-in r [:error :code])))
          (is (= (messages/t :worktree/base-interrupted {:branch "main"}) (get-in r [:error :message])))
          (is (true? interrupted?))
          (is (= [(git-mock/base-lookup "main")] @calls)
              "no origin lookup, add or removal runs after the interrupted lookup"))))))

(deftest ^{:stratum 0} test-an-interrupted-origin-lookup-lists-no-remotes
  (testing "given a local lookup that finds nothing and an interrupted origin
            lookup → :exec-interrupted with the flag kept, and no remote
            listing or add runs"
    (let [calls  (atom [])
          origin ["rev-parse" "--verify" "--quiet" "refs/remotes/origin/main^{commit}"]
          record (fn [& args]
                   (let [whole (vec (git-mock/subcommand args))]
                     (swap! calls conj whole)
                     (if (= origin whole)
                       (do (.interrupt (Thread/currentThread))
                           {:exit runtime-process/interrupted-exit-code :out "" :err "fixture cancelled Git command"})
                       {:exit 1 :out "" :err ""})))]
      (with-redefs [worktree/run-git record
                    worktree/run-shell record
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (let [[r interrupted?] (try [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                                         {:deadline-ms (+ (System/currentTimeMillis) 60000)})
                                     (.isInterrupted (Thread/currentThread))]
                                    (finally (Thread/interrupted)))]
          (is (= :exec-interrupted (get-in r [:error :code])))
          (is (true? interrupted?))
          (is (= [(git-mock/base-lookup "main") origin] @calls)))))))

(defn- ^{:stratum 0} interrupting-at
  "`create-worktree` for task-abc at main, with each `git worktree add -b`
   failing and the thread interrupted by the git call whose args
   INTERRUPTS? matches, as a cancelled timed git leaves it. Returns
   [result interrupted? git-calls]; the flag is cleared after."
  [interrupts?]
  (let [calls (atom [])]
    (with-redefs [worktree/run-git (fn [& args]
                                     (swap! calls conj (vec args))
                                     (cond
                                       (and (some #{"add"} args) (some #{"-b"} args))
                                       {:exit 128 :out "" :err "fatal: cannot lock ref"}

                                       (interrupts? args)
                                       (do (.interrupt (Thread/currentThread))
                                           {:exit runtime-process/interrupted-exit-code :out "" :err "fixture cancelled Git command"})

                                       :else {:exit 0 :out (str git-mock/base-sha "\n") :err ""}))
                  worktree/run-shell (fn [& _] {:exit 0 :out "" :err ""})
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (try [(worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)
            (.isInterrupted (Thread/currentThread))
            @calls]
           (finally (Thread/interrupted))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-deadline-during-provisioning-ends-it-and-removes-what-it-left-test
  (testing "once the lock is taken: no git runs"
    (let [[r calls] (expiring-at #{[:lock]} {} {})]
      (is (deadline-error? r))
      (is (empty? calls))))
  (testing "during the base's rev-parse: no add starts and nothing is removed"
    (let [[r calls] (expiring-at #{(git-mock/base-lookup "main")} {(git-mock/base-lookup "main") 124} {})]
      (is (deadline-error? r))
      (is (nil? (get-in r [:error :data :cause])) "no add failed, so there is no cause")
      (is (= [(git-mock/base-lookup "main")] calls))))
  (testing "during the retry after a failed add: what the retry left is
            removed, and no detached add starts"
    (let [adds      (atom 0)
          [r calls] (expiring-at (fn [sub] (and (= ["worktree" "add"] sub) (= 2 (swap! adds inc))))
                                 {["worktree" "add"] 128} {})]
      (is (deadline-error? r))
      (is (= {:code :worktree-create-failed :message "git error"}
             (select-keys (get-in r [:error :data :cause]) [:code :message]))
          "the failed add is the timeout's cause")
      (is (= (concat [(git-mock/base-lookup "main") ["worktree" "add"]] removal [["worktree" "add"]] removal)
             calls))))
  (testing "given a deadline during a governed placeholder's detached add → what it left is removed"
    (let [adds      (atom 0)
          [r calls] (expiring-at (fn [sub] (and (= ["worktree" "add"] sub) (= 3 (swap! adds inc))))
                                 {["worktree" "add"] 128} {:detached-fallback? true})]
      (is (deadline-error? r))
      (is (= removal (take-last 4 calls)))
      (is (= 3 (count (filter #{["worktree" "add"]} calls))))))
  (testing "during an add that succeeds: no submodule starts, and the worktree
            is removed"
    (let [[r calls] (expiring-at #{["worktree" "add"]} {} {})]
      (is (deadline-error? r))
      (is (not-any? #{["submodule" "update"]} calls))
      (is (= removal (take-last 4 calls)))))
  (testing "during submodules that succeed: the worktree is removed"
    (let [[r calls] (expiring-at #{["submodule" "status"]} {} {})]
      (is (deadline-error? r))
      (is (= removal (take-last 4 calls)))))
  (testing "submodules the deadline cut short: the :timeout, with the
            submodule failure as its cause"
    (let [[r _] (expiring-at #{["submodule" "update"]} {["submodule" "update"] 124} {})]
      (is (deadline-error? r))
      (is (= :worktree-submodule-init-failed (get-in r [:error :data :cause :code]))))))

(deftest ^{:stratum 1} test-a-worktree-fails-closed-when-both-branch-attempts-fail
  (testing "given a base that resolves neither here nor on origin → an error
            naming it, and no `git worktree add` runs"
    (let [[r calls] (add-b-failing {} "fatal: invalid reference: main" nil "/tmp/repo/.git")]
      (is (= :worktree-base-missing (get-in r [:error :code])))
      (is (= (messages/t :worktree/base-missing {:branch "main" :repo "/tmp/repo"})
             (get-in r [:error :message])))
      (is (not-any? #(some #{"add"} %) calls))))
  (testing "given a locked task-branch ref → an error naming the lock file,
            which is left in place"
    (let [dir  (str (java.nio.file.Files/createTempDirectory "wt-lock" (make-array java.nio.file.attribute.FileAttribute 0)))
          lock (doto (java.io.File. dir "refs/heads/task-abc.lock") (-> .getParentFile .mkdirs) (.createNewFile))]
      (try
        (let [[r calls] (add-b-failing {} "fatal: cannot lock ref 'refs/heads/task-abc'" a-sha dir)]
          (is (= :worktree-branch-locked (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) (str lock)))
          (is (.exists lock) "the lock is the operator's to remove")
          (is (not-any? #(some #{"--detach"} %) calls)))
        (finally
          (run! #(.delete ^java.io.File %) (reverse (file-seq (java.io.File. dir))))))))
  (testing "given any other failure to make the task branch → an error naming
            the task branch, the base and git's error"
    (let [[r calls] (add-b-failing {} "fatal: a branch named 'task-abc' already exists" a-sha "/nonexistent/.git")]
      (is (= :worktree-create-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "already exists"))
      (is (not-any? #(some #{"--detach"} %) calls)))))

(deftest ^{:stratum 1} test-an-interrupt-at-the-lock-lookup-is-not-a-branch-error
  (testing "given both task-branch attempts failed and the lookup of the
            ref's lock interrupted → :exec-interrupted with the catalog
            text and the flag kept"
    (let [[r interrupted?] (interrupting-at (fn [args] (some #{"--git-common-dir"} args)))]
      (is (= :exec-interrupted (get-in r [:error :code])))
      (is (= (messages/t :worktree/create-interrupted {:task-branch "task-abc"}) (get-in r [:error :message])))
      (is (true? interrupted?))))
  (testing "given the flag set while the second attempt is removed → no
            lookup of the lock starts"
    (let [deletes (atom 0)
          [r interrupted? calls] (interrupting-at (fn [args] (and (some #{"-D"} args) (= 2 (swap! deletes inc)))))]
      (is (= :exec-interrupted (get-in r [:error :code])))
      (is (true? interrupted?))
      (is (not-any? #(some #{"--git-common-dir"} %) calls)))))

(deftest ^{:stratum 1} test-a-governed-placeholder-falls-back-and-says-so
  (testing "given a governed run's placeholder → it still falls back to a
            detached HEAD, with :base-sha nil and a :fallback record naming the base"
    (testing "given both task-branch attempts failed → git's error is the reason"
      (let [[r calls] (add-b-failing {:detached-fallback? true} "fatal: cannot lock ref" a-sha "/tmp/repo/.git")]
        (is (result/ok? r))
        (is (nil? (get-in r [:data :base-sha])) "it is not at the base")
        (is (= {:kind :detached-head :base-ref "main" :reason "fatal: cannot lock ref"}
               (get-in r [:data :fallback])))
        (is (= 2 (count (filter #(some #{"-b"} %) calls))))
        (is (some #(some #{"--detach"} %) calls))))
    (testing "given a base that does not resolve → no task-branch attempt, and
              the reason is the missing base"
      (let [[r calls] (add-b-failing {:detached-fallback? true} "unused" nil "/tmp/repo/.git")]
        (is (result/ok? r))
        (is (= {:kind :detached-head :base-ref "main"
                :reason (messages/t :worktree/base-missing {:branch "main" :repo "/tmp/repo"})}
               (get-in r [:data :fallback])))
        (is (not-any? #(some #{"-b"} %) calls) "a name, not a sha, is never passed to -b")
        (is (= 1 (count (filter #(some #{"add"} %) calls))))))))

(deftest ^{:stratum 1} test-a-base-only-origin-has-is-made-at-origins-sha
  (testing "given a base that resolves as given → its sha, recorded as :local"
    (let [[r calls] (resolving {"develop^{commit}" a-sha} ["origin"])]
      (is (= {:base-sha a-sha :base-source :local} (select-keys (:data r) [:base-sha :base-source])))
      (is (some #{["-C" "/tmp/repo" "worktree" "add" "-b" "task-abc" "/tmp/base/task-abc" a-sha]} calls))))
  (testing "given a name only origin has → its remote-tracking ref's sha,
            recorded as :remote-tracking"
    (let [[r calls] (resolving {"refs/remotes/origin/develop^{commit}" a-sha} ["origin"])]
      (is (= {:base-sha a-sha :base-source :remote-tracking :base-ref "develop"}
             (select-keys (:data r) [:base-sha :base-source :base-ref])))
      (is (some #{["-C" "/tmp/repo" "worktree" "add" "-b" "task-abc" "/tmp/base/task-abc" a-sha]} calls))))
  (testing "given no origin → no other remote is guessed, and the error names
            the remotes there are"
    (let [[r calls] (resolving {"refs/remotes/upstream/develop^{commit}" a-sha} ["upstream" "fork"])]
      (is (= :worktree-base-missing (get-in r [:error :code])))
      (is (= ["upstream" "fork"] (get-in r [:error :data :remotes])))
      (is (= (messages/t :worktree/base-missing-no-origin
                         {:branch "develop" :repo "/tmp/repo" :remotes "upstream, fork"})
             (get-in r [:error :message])))
      (is (not-any? #(some #{"add"} %) calls)))))

(deftest ^{:stratum 1} test-a-base-lookup-that-prints-no-object-id-falls-to-origin
  (testing "given a local lookup that exits 0 printing a path, as plain
            rev-parse does for a directory → the base is origin's sha,
            recorded as :remote-tracking"
    (let [[r calls] (resolving {"develop^{commit}" "develop"
                                "refs/remotes/origin/develop^{commit}" a-sha} ["origin"])]
      (is (= {:base-sha a-sha :base-source :remote-tracking}
             (select-keys (:data r) [:base-sha :base-source])))
      (is (some #{(into ["-C" "/tmp/repo"] (git-mock/base-lookup "develop"))} calls)
          "the local lookup reads the name only as a commit")))
  (testing "given an origin lookup that prints no object id → the base is
            refused, and no worktree is added"
    (let [[r calls] (resolving {"refs/remotes/origin/develop^{commit}" "develop"} ["origin"])]
      (is (= :worktree-base-missing (get-in r [:error :code])))
      (is (not-any? #(some #{"add"} %) calls)))))

(deftest ^{:stratum 1} test-a-submodule-checkout-that-ends-at-the-deadline-runs-no-status
  (testing "given a submodule update that succeeds as the deadline passes →
            no submodule status runs, the worktree is removed, and the
            result is the run's :timeout"
    (let [[r calls] (expiring-at #{["submodule" "update"]} {} {})]
      (is (deadline-error? r))
      (is (some #{["submodule" "update"]} calls))
      (is (not-any? #{["submodule" "status"]} calls))
      (is (= removal (take-last 4 calls))))))

(deftest ^{:stratum 1} an-interrupted-add-is-removed-and-thrown-without-another-add-test
  (let [calls (atom [])
        record (fn [& args]
                 (let [sub (if (= "rm" (first args)) ["rm"] (vec (take 2 (git-mock/subcommand args))))]
                   (swap! calls conj [sub (.isInterrupted (Thread/currentThread))])
                   (if (= ["worktree" "add"] sub)
                     (do (.interrupt (Thread/currentThread))
                         {:exit runtime-process/interrupted-exit-code :out "" :err "fixture cancelled Git command"})
                     {:exit 0 :out "" :err ""})))]
    (with-redefs [worktree/run-git (git-mock/with-base record)
                  worktree/run-shell record
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (let [observed (try+
                       (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main"
                                                           {:deadline-ms (+ (System/currentTimeMillis) 60000)})
                       (catch Object _ (cancellation-state &throw-context))
                       (finally (Thread/interrupted)))]
        (is (instance? InterruptedException (:failure observed)))
        (is (true? (:interrupted? observed)) "the flag is set when it is thrown")
        (is (= 1 (count (filter #(= ["worktree" "add"] (first %)) @calls))) "no second add starts")
        (is (= (map vector removal (repeat false)) (take-last 4 @calls))
            "what the add left is removed with the flag clear")))))

(deftest ^{:stratum 1} test-cancelled-submodule-provisioning-cleans-before-restoring-interruption
  (let [cleanup (atom nil)]
    (with-redefs [worktree/run-git (git-mock/with-base interrupt-submodule!)
                  worktree/remove-worktree (fn [path] (reset! cleanup {:path path :interrupted? (Thread/interrupted)}))
                  worktree-paths/ensure-directory (fn [_] nil)
                  worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
      (let [observed (try+
                       (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)
                       (catch Object _ (cancellation-state &throw-context))
                       (finally (Thread/interrupted)))]
        (is (instance? InterruptedException (:failure observed)))
        (is (true? (:interrupted? observed)))
        (is (= {:path "/tmp/base/task-abc" :interrupted? false} @cleanup))))))

(deftest ^{:stratum 1} test-successful-git-exit-does-not-hide-uninitialized-or-mismatched-submodules
  (doseq [marker [" " "-" "+" "U"]]
    (let [rolled-back (atom nil)]
      (with-redefs [worktree/run-git (git-mock/with-base (partial submodule-status-result marker))
                    worktree/remove-worktree (fn [path] (reset! rolled-back path) (result/ok {}))
                    worktree-paths/ensure-directory (fn [_] nil)
                    worktree-paths/check-legacy-tmp-worktrees! (fn [] nil)]
        (let [r (worktree-provision/create-worktree "/tmp/base" "/tmp/repo" "task-abc" "main" nil)]
          (is (= (= " " marker) (result/ok? r)))
          (is (= (when (not= " " marker) "/tmp/base/task-abc") @rolled-back)))))))
