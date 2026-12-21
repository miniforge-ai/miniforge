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
(ns ai.miniforge.agent-worker.shell-test
  (:require
   [ai.miniforge.agent-worker.native.shell :as shell]
   [clojure.java.io :as io]
   [clojure.java.shell :as sh]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-arguments-are-single-quoted
  (is (= "'it'\\''s'" (shell/quote-arg "it's")))
  (is (= "'a b' '$HOME'" (shell/command-line ["a b" "$HOME"]))))

(def ^{:stratum 0} sample-ref "42:12:44:00000000000000000000000000000001")

(deftest ^{:stratum 0} test-a-launch-returns-only-once-its-wrapper-has-recorded-its-pid
  (when (.exists (io/file "/proc/self/stat"))
    (let [root (str (Files/createTempDirectory "handshake" (make-array FileAttribute 0)))
          dir (str root "/1-1")
          staging (str dir "/inputs-1")
          stage! #(do (.mkdirs (io/file staging)) (spit (io/file staging "prompt.txt") "hi"))
          launch #(shell/launch-script root dir staging ["true"])
          pid (io/file dir "launch/pid")]
      (stage!)
      (testing "given a wrapper that ends before it records its pid → exit 1 and the claim released, so a retry launches"
        (is (= 1 (:exit (sh/sh "sh" "-c" (str/replace (launch) "c=0; trap" "c=0; exit 9; trap")))))
        (is (not (.exists (io/file dir "launch"))))
        (stage!)
        (is (zero? (:exit (sh/sh "sh" "-c" (launch)))))
        (is (.exists pid)))
      (testing "given a slow wrapper → the pid is printed only once recorded, so no cancel reaches it before it ignores TERM"
        (let [dir2 (str root "/1-2")
              staging2 (str dir2 "/inputs-1")]
          (.mkdirs (io/file staging2))
          (spit (io/file staging2 "prompt.txt") "hi")
          (is (zero? (:exit (sh/sh "sh" "-c" (str/replace (shell/launch-script root dir2 staging2 ["true"]) "c=0; trap"
                                                         "c=0; sleep 1; trap")))))
          (is (.exists (io/file dir2 "launch/pid"))))))))

(deftest ^{:stratum 0} test-a-launch-whose-inputs-cannot-move-releases-its-claim
  (let [root (str (Files/createTempDirectory "launch" (make-array FileAttribute 0)))
        dir (str root "/1-1")
        staging (str dir "/inputs-1")]
    (.mkdirs (io/file staging))
    (testing "given an empty staging directory, so the move fails before anything starts → exit 1, no claim, no staging left"
      (is (= 1 (:exit (sh/sh "sh" "-c" (shell/launch-script root dir staging ["true"]))))))
    (is (not (.exists (io/file dir "launch"))))
    (is (not (.exists (io/file staging))))))

(deftest ^{:stratum 0} test-a-turn-marked-cancelled-before-its-harness-starts-never-starts-it
  (when (.exists (io/file "/proc/self/stat"))
    (doseq [[given mark!] [["a mark" #(.mkdir (io/file %))]
                           ["a dangling link at the mark" #(Files/createSymbolicLink (.toPath (io/file %)) (.toPath (io/file % "nowhere"))
                                                                                     (make-array FileAttribute 0))]]]
      (let [root (str (Files/createTempDirectory "cancel" (make-array FileAttribute 0)))
            dir (str root "/1-1")
            staging (str dir "/inputs-1")
            exit (io/file dir "exit")]
        (.mkdirs (io/file staging))
        (spit (io/file staging "prompt.txt") "hi")
        (mark! (str dir "/" shell/cancel-mark))
        (is (zero? (:exit (sh/sh "sh" "-c" (shell/launch-script root dir staging ["touch" (str root "/ran")])))))
        (loop [n 0]
          (when (and (< n 50) (str/blank? (when (.exists exit) (slurp exit))))
            (Thread/sleep 100)
            (recur (inc n))))
        (testing (str "given " given " → the harness never runs and the turn exits as cancelled")
          (is (= (str shell/sigterm-exit) (str/trim (slurp exit))))
          (is (not (.exists (io/file root "ran")))))))))

(deftest ^{:stratum 0} test-absence-is-confirmed-only-when-nothing-is-at-the-path
  (let [root (str (Files/createTempDirectory "absent" (make-array FileAttribute 0)))
        probe #(:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/out.jsonl"))))]
    (is (zero? (probe)) "nothing there")
    (is (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/1-1/launch/pid")))))
        "nothing there, nor at its parent")
    (.mkdirs (io/file root "out.jsonl"))
    (is (= 1 (probe)) "a directory where the stream should be")
    (let [locked (io/file root "locked")]
      (.mkdirs locked)
      (spit (io/file locked "out.jsonl") "{}")
      (try
        (.setExecutable locked false false)
        (.setReadable locked false false)
        (is (not (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str locked "/out.jsonl"))))))
            "a file under a directory this user cannot search")
        (Files/createSymbolicLink (.toPath (io/file root "link")) (.toPath (io/file locked "child")) (make-array FileAttribute 0))
        (is (not (zero? (:exit (sh/sh "sh" "-c" (shell/absent-script (str root "/link/out.jsonl"))))))
            "a file under a link into a directory this user cannot search")
        (finally (.setReadable locked true false) (.setExecutable locked true false))))))

(defn- ^{:stratum 0} linux? []
  (.exists (io/file "/proc/self/stat")))

(defn- ^{:stratum 0} process-ref [process]
  (str/trim (:out (sh/sh "sh" "-c" (shell/process-identity-script (str (.pid process)))))))

(defn- ^{:stratum 0} decoy-group
  "A sleep in its own session, distinct from the test runner."
  []
  (let [decoy (.start (ProcessBuilder. ["python3" "-c" "import os; os.setsid(); os.execlp('sleep', 'sleep', '30')"]))]
    (Thread/sleep 200)
    decoy))

(defn- ^{:stratum 0} present? [argv] (zero? (:exit (sh/sh "sh" "-c" (str "command -v " (first argv) " > /dev/null")))))

(deftest ^{:stratum 0} test-a-workdir-with-a-trailing-slash-gives-no-empty-segment
  (is (= "/work/.miniforge/worker/1-1" (shell/run-dir "/work/" 1 1) (shell/run-dir "/work" 1 1))))

(deftest ^{:stratum 0} test-a-process-ref-splits-at-its-last-hash
  (is (= ["/work#1/.miniforge/worker/1-1" "4242"] (shell/split-ref (shell/process-ref "/work#1/.miniforge/worker/1-1" "4242")))))

(deftest ^{:stratum 0} test-status-output-maps-to-states
  (testing "given an exit status file → completed, failed, or cancelled by SIGTERM"
    (is (= {:status/state :state/completed :status/exit 0} (shell/status-of "0\n")))
    (is (= {:status/state :state/failed :status/exit 2} (shell/status-of "2")))
    (is (= :state/cancelled (:status/state (shell/status-of (str shell/sigterm-exit))))))
  (testing "given a live process or nothing at all → running, or unknown"
    (is (= :state/running (:status/state (shell/status-of "running"))))
    (is (= :state/unknown (:status/state (shell/status-of "gone"))))
    (is (= :state/unknown (:status/state (shell/status-of nil)))))
  (testing "given an exit outside 0 to 255, such as one too long for a long → unknown, not a thrown parse"
    (is (= {:status/state :state/failed :status/exit 255} (shell/status-of "255\n")))
    (is (= :state/unknown (:status/state (shell/status-of "256"))))
    (is (= :state/unknown (:status/state (shell/status-of "99999999999999999999")))))
  (is (= "echo gone" (shell/status-script "/w/d" "42"))))

(deftest ^{:stratum 0} test-credential-check-names-only-safe-variables
  (is (= "test -n \"${A_KEY:-}${B_TOKEN:-}\"" (shell/credential-script #{"B_TOKEN" "A_KEY" "x;rm -rf /"}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-hosted-launch-keeps-bearer-and-prompt-on-separate-channels
  (let [root (str (Files/createTempDirectory "hosted-launch" (make-array FileAttribute 0)))
        dir (str root "/1-1")
        staging (str dir "/inputs-1")
        exit (io/file dir "exit")
        token (apply str (repeat 43 "x"))
        fixture-command (fn [op & _]
                          (str "test -z \"$MINIFORGE_MODEL_TOKEN\" && "
                               (if (= op "identity") (str "printf '%s' " sample-ref) "true")))]
    (try
      (.mkdirs (io/file staging))
      (spit (io/file staging "prompt.txt") "fixture prompt")
      (with-redefs-fn {#'shell/group-tool "env" #'shell/process-command fixture-command}
        #(let [script (shell/launch-script root dir staging
                                           ["sh" "-c" "printf '%s\n' \"$MINIFORGE_MODEL_TOKEN\"; cat"] "MINIFORGE_MODEL_TOKEN")]
           (is (zero? (:exit (sh/sh "sh" "-c" script :in (str token "\n")))))))
      (loop [n 0]
        (when (and (< n 100) (not (.exists exit)))
          (Thread/sleep 20)
          (recur (inc n))))
      (is (= "0" (str/trim (slurp exit))))
      (is (= (str token "\nfixture prompt") (slurp (io/file dir "out.jsonl"))))
      (finally (doseq [file (reverse (file-seq (io/file root)))] (io/delete-file file true))))))

(deftest ^{:stratum 1} test-cancel-has-no-numeric-pid-fallback
  (is (= "exit 1" (shell/cancel-script "/w/1-1" "42")))
  (is (= "exit 1" (shell/cancel-script "/w/1-1" "1:12:44:00000000000000000000000000000001")))
  (let [cancel (shell/cancel-script "/w/1-1" sample-ref)]
    (is (str/includes? cancel (str "'cancel' '" sample-ref "'")))
    (is (str/ends-with? cancel "|| { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; exit $k"))))

(deftest ^{:stratum 1} test-status-stays-running-while-a-thread-outlives-its-leading-thread
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "threads" (make-array FileAttribute 0)))
          decoy (.start (ProcessBuilder. ["python3" "-c" (str "import ctypes, os, threading, time; os.setsid(); "
                                                             "threading.Thread(target=time.sleep, args=(30,)).start(); "
                                                             "ctypes.CDLL(None).pthread_exit(None)")]))
          pid (str (.pid decoy))
          status-ref (delay (process-ref decoy))
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir @status-ref))))]
      (try
        (Thread/sleep 500)
        (spit (str dir "/exit") "143\n")
        (testing "given the leading thread ended, a zombie in its own stat, while another thread runs → running"
          (is (= "Z" (str/trim (:out (sh/sh "sh" "-c" (str "t=$(cat /proc/" pid "/stat); set -- ${t##*) }; echo \"$1\""))))))
          (is (= "running" (status))))
        (.waitFor (.destroyForcibly decoy))
        (testing "given the process gone → the recorded exit"
          (is (= "143" (status))))
        (finally (.destroyForcibly decoy))))))

(deftest ^{:stratum 1} test-status-reads-a-member-whose-name-holds-a-newline
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "names" (make-array FileAttribute 0)))
          decoy (.start (ProcessBuilder. ["python3" "-c" (str "import ctypes, os, time; os.setsid(); "
                                                             "ctypes.CDLL(None).prctl(15, b'worker\\nhidden', 0, 0, 0); "
                                                             "time.sleep(30)")]))
          pid (str (.pid decoy))
          status-ref (delay (process-ref decoy))
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir @status-ref))))]
      (try
        (Thread/sleep 500)
        (spit (str dir "/exit") "143\n")
        (testing "given the group's only member named with a newline → running"
          (is (= "worker\nhidden\n" (:out (sh/sh "cat" (str "/proc/" pid "/comm")))))
          (is (= "running" (status))))
        (.waitFor (.destroyForcibly decoy))
        (testing "given the process gone → the recorded exit"
          (is (= "143" (status))))
        (finally (.destroyForcibly decoy))))))

(deftest ^{:stratum 1} test-a-task-directory-that-cannot-be-enumerated-is-uncertain
  (when (present? ["python3"])
    (let [helper (slurp (io/resource "config/agent-worker/process_group.py"))
          code (str "import pathlib, sys\nfrom unittest.mock import patch\n"
                    "fixture = {'__name__': 'fixture'}\nexec(sys.argv[1], fixture)\n"
                    "fixture['last_allocated_pid'] = lambda: b'42'\n"
                    "def entries(path):\n"
                    "    if path == pathlib.Path('/proc'): return iter([path / '42'])\n"
                    "    raise PermissionError(str(path))\n"
                    "with patch.object(pathlib.Path, 'iterdir', entries):\n"
                    "    try: fixture['others_alive'](42)\n"
                    "    except PermissionError: sys.exit(0)\n"
                    "    sys.exit('uninspectable tasks looked empty')\n")]
      (is (= 0 (:exit (sh/sh "python3" "-I" "-c" code helper)))))))

(deftest ^{:stratum 1} test-reused-group-is-never-treated-as-an-active-turn
  (when (linux?)
    (let [dir (str (Files/createTempDirectory "stale-group" (make-array FileAttribute 0)))
          decoy (decoy-group)
          [pid started namespace boot] (str/split (process-ref decoy) #":")
          stale (str/join ":" [pid (inc (parse-long started)) namespace boot])]
      (try
        (spit (str dir "/exit") "0")
        (let [status (sh/sh "sh" "-c" (shell/status-script dir stale))]
          (is (= [0 "0"] [(:exit status) (str/trim (:out status))])))
        (is (= 1 (:exit (sh/sh "sh" "-c" (shell/cancel-script dir stale)))))
        (is (.isAlive decoy))
        (is (empty? (filter #(str/starts-with? (.getName %) "cancel-") (.listFiles (io/file dir)))))
        (finally (.destroyForcibly decoy))))))

(deftest ^{:stratum 1} test-a-cancel-signals-the-exact-group-on-supported-linux
  (when (linux?)
    (let [shells (filterv present? [["dash"] ["bash"] ["busybox" "sh"]])]
      (is (some #{["dash"]} shells))
      (when (zero? (:exit (sh/sh "sh" "-c" (shell/process-probe-script))))
        (doseq [argv shells]
          (let [decoy (decoy-group)
                ref (process-ref decoy)
                dir (str (Files/createTempDirectory "signal-group" (make-array FileAttribute 0)))]
            (try
              (is (re-matches shell/process-identity ref))
              (testing (first argv)
                (is (= 0 (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script dir ref))))))
                (is (.waitFor decoy 5 TimeUnit/SECONDS))
                (is (= 143 (.exitValue decoy))))
              (finally (.destroyForcibly decoy)))))))))

(deftest ^{:stratum 1} test-the-wrapper-pins-the-group-until-a-surviving-tool-exits
  (when (linux?)
    (let [root (str (Files/createTempDirectory "surviving-tool" (make-array FileAttribute 0)))
          dir (str root "/turn")
          staging (str dir "/inputs")
          ready (str root "/ready")
          draining (str root "/draining")
          release (str root "/release")]
      (.mkdirs (io/file staging))
      (spit (io/file staging "prompt.txt") "test")
      (let [tool (str "import os, pathlib, signal, sys, time\n"
                      "if os.fork() == 0:\n"
                      "    signal.signal(signal.SIGTERM, signal.SIG_IGN)\n"
                      "    pathlib.Path(sys.argv[1]).touch()\n"
                      "    while not pathlib.Path(sys.argv[2]).exists(): time.sleep(0.01)\n")
            original (shell/launch-script root dir staging ["python3" "-c" tool ready release])
            delayed (str/replace original "; result=$?; trap \"\" TERM; until "
                                 (str "; result=$?; trap \"\" TERM; touch " draining "; sleep 1; until "))
            launch (sh/sh "sh" "-c" delayed)
            ref (str/trim (:out launch))
            status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir ref))))]
        (try
          (is (= 0 (:exit launch)))
          (is (re-matches shell/process-identity ref))
          (is (= ref (str/trim (slurp (str dir "/launch/pid")))))
          (loop [attempt 0]
            (when (and (< attempt 100) (not (and (.exists (io/file ready)) (.exists (io/file draining)))))
              (Thread/sleep 20)
              (recur (inc attempt))))
          (is (.exists (io/file ready)))
          (is (= "running" (status)))
          (is (not (.exists (io/file dir "exit"))))
          (when (zero? (:exit (sh/sh "sh" "-c" (shell/process-probe-script))))
            (is (.exists (io/file draining)))
            (is (= 0 (:exit (sh/sh "sh" "-c" (shell/cancel-script dir ref)))))
            (is (= "running" (status))))
          (spit release "")
          (let [finished (loop [attempt 0]
                           (let [state (status)]
                             (if (or (= "0" state) (= attempt 100))
                               state
                               (do (Thread/sleep 20) (recur (inc attempt))))))]
            (is (= "0" finished)))
          (finally (spit release "")))))))
