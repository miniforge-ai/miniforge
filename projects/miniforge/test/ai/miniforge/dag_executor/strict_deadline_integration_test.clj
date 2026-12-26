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
(ns ai.miniforge.dag-executor.strict-deadline-integration-test
  "A strict bound, the one worktree provisioning gives `run-runtime-timed`
   ({:timeout-ms n :strict? true}), ends the call at its deadline with real
   processes: no read wait past it after an early exit, and no SIGTERM
   grace for a child still running at it beyond the bound's
   :term-grace-ms. A call without it allows up to 1000 ms more for each.
   With provisioning's bound (`deadline/git-bound`), a git stopped at it
   has that wait to remove its lock files, a descendant git too after the
   process that started it exits. Its reads never wait on a stream, and a
   stream past the capture limit gets the same strict stop."
  (:require [ai.miniforge.dag-executor.oci-output-fixtures :as output]
            [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as runtime]
            [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci]
            [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
            [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
            [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
            [ai.miniforge.git-repo-fixtures :as fixtures :refer [git!]]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]])
  (:import (java.io FilterInputStream InputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} bound-ms
  "The strict bound: long enough for the shell to start and record its pids."
  300)

(def ^{:stratum 0 :private true} held-pipe-script
  "Exit at once while a descendant, its pid recorded, holds stdout open."
  "printf '%s' \"$$\" > \"$1\"; sleep 5 & printf '%s' \"$!\" > \"$2\"; exit 0")

(def ^{:stratum 0 :private true} term-ignoring-script
  "Outlive the bound ignoring SIGTERM, with the shell's and its
   descendant's pids recorded."
  "trap '' TERM; printf '%s' \"$$\" > \"$1\"; sleep 5 & printf '%s' \"$!\" > \"$2\"; wait")

(def ^{:stratum 0 :private true} lock-cleaning-script
  "Hold a lock file at $1 until SIGTERM, then take 50 ms to remove it, as
   git's signal handler removes its lock files. Its descendant ignores
   SIGTERM, so the shell's wait ends only by the signal."
  "trap 'sleep 0.05; rm -f \"$1\"; exit 143' TERM; : > \"$1\"; (trap '' TERM; exec sleep 5) & wait")

(def ^{:stratum 0 :private true} descendant-lock-script
  "Run `descendant-cleaning-script` ($3) in the background and exit at once
   on SIGTERM, as a wrapper does that leaves the git it started to clean up."
  "sh -c \"$3\" descendant \"$1\" \"$2\" & trap 'exit 0' TERM; wait")

(def ^{:stratum 0 :private true} descendant-cleaning-script
  "Hold a lock file at $1 until SIGTERM, then take 50 ms to remove it and
   mark $2, as git's signal handler removes its lock files. The stop's
   SIGKILL ends it if its wait is cut short, so the test kills nothing."
  "trap 'sleep 0.05; rm -f \"$1\"; : > \"$2\"; exit 143' TERM; : > \"$1\"; sleep 5 & wait")

(def ^{:stratum 0 :private true} exiting-script
  "Write a line and exit at once."
  "printf 'out\\n'; exit 0")

(def ^{:stratum 0 :private true} limit-bytes
  "A capture limit that one write of `inc limit-bytes` bytes passes."
  16)

(def ^{:stratum 0 :private true} past-limit-script
  "Write $1, one byte more than `limit-bytes`, to stdout, then outlive
   the bound."
  "printf '%s' \"$1\"; exec sleep 5")

(defn- ^{:stratum 0} held-stream
  "STREAM behind a stand-in for the JDK's process reaper, which holds a
   process's stream while it reads what is left in the pipe at the exit,
   for as long as a worker keeps the pipe full: every call waits until
   RELEASED is delivered."
  ^InputStream [^InputStream stream released]
  (proxy [FilterInputStream] [stream]
    (available [] @released (.available stream))
    (read
      ([] @released (.read stream))
      ([b] @released (.read stream ^bytes b))
      ([b off len] @released (.read stream ^bytes b (int off) (int len))))
    (close [] @released (.close stream))))

(defn- ^{:stratum 0} pausing-hook
  "A reference-transaction hook that creates MARKER and outlives the bound
   while the task branch's ref lock is held."
  [marker]
  (str "#!/bin/sh\n[ \"$1\" = prepared ] && grep -q refs/heads/task-x && { : > '" marker "'; sleep 5; }\nexit 0\n"))

(def ^{:stratum 0 :private true} submodule-bound-ms
  "The bound for a `submodule update`, which starts more processes than a
   `worktree add` before it reaches its first ref update."
  2000)

(defn- ^{:stratum 0} pausing-ref-hook
  "A reference-transaction hook that creates MARKER and outlives the bound
   once any ref update holds its lock."
  [marker]
  (str "#!/bin/sh\n[ \"$1\" = prepared ] && { : > '" marker "'; sleep 5; }\nexit 0\n"))

(defn- ^{:stratum 0} lock-files
  "The *.lock files under DIR."
  [dir]
  (mapv str (fs/glob dir "**.lock")))

(defn- ^{:stratum 0} recorded-handle [pid-file]
  (when (fs/exists? pid-file)
    (.orElse (java.lang.ProcessHandle/of (parse-long (slurp (str pid-file)))) nil)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} ceiling-ms
  "Past the bound by less than the 1000 ms a call without the strict bound
   adds, with room for scheduling."
  (+ bound-ms 600))

(defn- ^{:stratum 1} strict-call!
  "Run SCRIPT with /bin/sh under the strict bound, its pid files in
   DIRECTORY. Returns the reply, the elapsed ms, and whether the shell is
   alive after the call. Kills what the script left before returning."
  [directory script]
  (let [child-file (str (fs/path directory "child"))
        descendant-file (str (fs/path directory "descendant"))
        descriptor (runtime/make-descriptor {:executable "/bin/sh"})
        started (System/nanoTime)
        reply (oci/run-runtime-timed {:timeout-ms bound-ms :strict? true} descriptor
                                     "-c" script "strict-fixture" child-file descendant-file)
        elapsed-ms (quot (- (System/nanoTime) started) 1000000)
        child (recorded-handle child-file)
        child-alive? (boolean (some-> ^java.lang.ProcessHandle child .isAlive))]
    (run! (fn [^java.lang.ProcessHandle handle] (.destroyForcibly handle))
          (keep recorded-handle [child-file descendant-file]))
    {:reply reply :elapsed-ms elapsed-ms :child-alive? child-alive?}))

(defn- ^{:stratum 1} held-strict-call
  "The reply of a strict call of `exiting-script` whose streams the JDK
   holds until RELEASED, or ::held when it has not returned by CEILING-MS."
  [released ceiling]
  (let [drain      runtime-process/drain-stream
        until-exit runtime-process/drain-until-exit
        descriptor (runtime/make-descriptor {:executable "/bin/sh"})]
    (with-redefs [runtime-process/drain-stream     (fn [stream opts] (drain (held-stream stream released) opts))
                  runtime-process/drain-until-exit (fn [stream exited? opts]
                                                     (until-exit (held-stream stream released) exited? opts))]
      (deref (future (oci/run-runtime-timed {:timeout-ms bound-ms :strict? true} descriptor "-c" exiting-script))
             ceiling ::held))))

(defn- ^{:stratum 1} overflowing-strict-call
  "The reply of a strict call that writes past a `limit-bytes` capture
   limit, and the stops it made: :strict for `destroy-process-tree-by!`,
   :untimed for `destroy-process-tree!`. Each stop runs as well."
  []
  (let [stops       (atom [])
        drain       runtime-process/drain-stream
        until-exit  runtime-process/drain-until-exit
        strict-stop runtime-process/destroy-process-tree-by!
        untimed     runtime-process/destroy-process-tree!
        descriptor  (runtime/make-descriptor {:executable "/bin/sh"})]
    (with-redefs [runtime-process/drain-stream             (fn [stream opts]
                                                             (drain stream (assoc opts :max-bytes limit-bytes)))
                  runtime-process/drain-until-exit         (fn [stream exited? opts]
                                                             (until-exit stream exited? (assoc opts :max-bytes limit-bytes)))
                  runtime-process/destroy-process-tree-by! (fn [deadline floor-ms process]
                                                             (swap! stops conj :strict)
                                                             (strict-stop deadline floor-ms process))
                  runtime-process/destroy-process-tree!    (fn [process]
                                                             (swap! stops conj :untimed)
                                                             (untimed process))]
      (let [reply (oci/run-runtime-timed {:timeout-ms bound-ms :strict? true} descriptor
                                         "-c" past-limit-script "strict-fixture"
                                         (apply str (repeat (inc limit-bytes) "x")))]
        {:reply reply :stops @stops}))))

(deftest ^{:stratum 1 :integration true} test-a-provisioning-call-keeps-its-sigterm-wait-for-cleanup
  (testing "given a child under provisioning's bound that takes 50 ms after
            SIGTERM to remove its lock → a timeout, with the lock removed"
    (fs/with-temp-dir [directory {}]
      (let [lock (str (fs/path directory "held.lock"))
            reply (oci/run-runtime-timed (deadline/git-bound (+ (System/currentTimeMillis) bound-ms))
                                         (runtime/make-descriptor {:executable "/bin/sh"})
                                         "-c" lock-cleaning-script "strict-fixture" lock)]
        (is (= 124 (:exit reply)))
        (is (not (fs/exists? lock)))))))

(deftest ^{:stratum 1 :integration true} test-a-provisioning-call-keeps-the-sigterm-wait-for-a-descendant
  (testing "given a wrapper under provisioning's bound that exits at once on
            SIGTERM, and a descendant that takes 50 ms to remove its lock →
            a timeout, with the descendant's cleanup done"
    (fs/with-temp-dir [directory {}]
      (let [lock    (str (fs/path directory "held.lock"))
            cleaned (str (fs/path directory "cleaned"))
            reply   (oci/run-runtime-timed (deadline/git-bound (+ (System/currentTimeMillis) bound-ms))
                                           (runtime/make-descriptor {:executable "/bin/sh"})
                                           "-c" descendant-lock-script "strict-fixture"
                                           lock cleaned descendant-cleaning-script)]
        (is (= 124 (:exit reply)))
        (is (fs/exists? cleaned))
        (is (not (fs/exists? lock)))))))

(deftest ^{:stratum 1 :integration true} test-a-git-stopped-at-a-provisioning-bound-leaves-no-lock
  (testing "given `git worktree add -b` paused holding the task branch's ref lock
            past provisioning's bound → a timeout, and no *.lock left in the
            repository"
    (fs/with-temp-dir [root {}]
      (let [repo   (fixtures/repo! (fs/path root "repo") {"a.txt" "a"})
            hook   (fs/path repo ".git" "hooks" "reference-transaction")
            marker (str (fs/path root "paused"))
            _      (fs/create-dirs (fs/parent hook))
            _      (spit (str hook) (pausing-hook marker))
            _      (fs/set-posix-file-permissions hook "rwx------")
            _      (git! repo "config" "core.hooksPath" (str (fs/parent hook)))
            sha    (git! repo "rev-parse" "HEAD")
            reply  (worktree/run-git (deadline/git-bound (+ (System/currentTimeMillis) 1000))
                                     "-C" repo "worktree" "add" "-b" "task-x"
                                     (str (fs/path root "wt" "task-x")) sha)]
        (is (fs/exists? marker) "the hook paused with the ref lock held")
        (is (= 124 (:exit reply)))
        (is (= [] (lock-files (fs/path repo ".git"))))))))

(deftest ^{:stratum 1 :integration true} test-a-submodule-update-stopped-at-a-provisioning-bound-leaves-no-lock
  (testing "given `submodule update --init` in a linked worktree, paused holding a
            ref lock in the submodule's gitdir past provisioning's bound → a
            timeout, and no *.lock left in the repository's common dir"
    (fs/with-temp-dir [root {}]
      (let [sub         (fixtures/repo! (fs/path root "sub") {"s.txt" "s"})
            repo        (fixtures/repo! (fs/path root "repo") {"a.txt" "a"})
            _           (git! repo "-c" "protocol.file.allow=always" "submodule" "add" "-q" sub "mods/sub")
            _           (git! repo "commit" "-q" "-m" "submodule")
            worktree    (str (fs/path root "wt"))
            _           (git! repo "worktree" "add" "-q" "-b" "task-s" worktree)
            hook        (fs/path root "hooks" "reference-transaction")
            marker      (str (fs/path root "paused"))
            _           (fs/create-dirs (fs/parent hook))
            _           (spit (str hook) (pausing-ref-hook marker))
            _           (fs/set-posix-file-permissions hook "rwx------")
            deadline-ms (+ (System/currentTimeMillis) submodule-bound-ms)
            reply       (worktree/run-git (deadline/git-options submodule-bound-ms deadline-ms)
                                          "-c" "protocol.file.allow=always"
                                          "-c" (str "core.hooksPath=" (fs/parent hook))
                                          "-C" worktree "submodule" "update" "--init" "--recursive"
                                          "--checkout" "--" ".")]
        (is (fs/exists? marker) "the hook paused with a ref lock held")
        (is (= 124 (:exit reply)))
        (is (= [] (lock-files (fs/path repo ".git"))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-strict-call-stops-a-stalled-read-at-its-deadline
  (testing "given a child that has exited and a read that never ends → a timeout
            at the bound, not up to 1000 ms past it"
    (let [descriptor (runtime/make-descriptor {:executable "/bin/sh"})
          started    (System/nanoTime)
          reply      (output/stalled-call!
                      #(apply oci/run-runtime-timed {:timeout-ms bound-ms :strict? true} descriptor %))
          elapsed-ms (quot (- (System/nanoTime) started) 1000000)]
      (is (= 124 (:exit reply)))
      (is (< elapsed-ms ceiling-ms) (str elapsed-ms " ms")))))

(deftest ^{:stratum 2 :integration true} test-a-strict-call-with-a-descendant-holding-stdout-ends-by-its-deadline
  (testing "given a child that exits at once while its descendant holds stdout →
            the child's exit, since the reads end with the child, before the
            bound plus the scheduling margin"
    (fs/with-temp-dir [directory {}]
      (let [{:keys [reply elapsed-ms]} (strict-call! directory held-pipe-script)]
        (is (zero? (:exit reply)) (pr-str (:exit reply)))
        (is (< elapsed-ms ceiling-ms) (str elapsed-ms " ms"))))))

(deftest ^{:stratum 2 :integration true} test-a-strict-call-whose-streams-the-jdk-holds-ends-by-its-deadline
  (testing "given a child that exits while the JDK holds both its streams, so
            a close would wait → a timeout before the bound plus the
            scheduling margin, with no wait on a stream"
    (let [released (promise)]
      (try
        (is (= 124 (:exit (held-strict-call released ceiling-ms))))
        (finally (deliver released true))))))

(deftest ^{:stratum 2 :integration true} test-a-strict-call-past-the-capture-limit-gets-the-strict-stop
  (testing "given a strict call whose stdout passes the capture limit → the
            output-limit exit, after one stop, the strict one"
    (let [{:keys [reply stops]} (overflowing-strict-call)]
      (is (= runtime-process/output-limit-exit-code (:exit reply)) (pr-str reply))
      (is (= [:strict] stops)))))

(deftest ^{:stratum 2 :integration true} test-a-strict-call-kills-a-child-ignoring-sigterm-at-its-deadline
  (testing "given a child that ignores SIGTERM and outlives the bound → a timeout
            near the bound with the child gone, not 1000 ms of SIGTERM grace first"
    (fs/with-temp-dir [directory {}]
      (let [{:keys [reply elapsed-ms child-alive?]} (strict-call! directory term-ignoring-script)]
        (is (= 124 (:exit reply)))
        (is (< elapsed-ms ceiling-ms) (str elapsed-ms " ms"))
        (is (false? child-alive?))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.strict-deadline-integration-test))
