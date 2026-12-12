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

(deftest ^{:stratum 0} test-a-cancel-that-signals-nothing-is-not-forced-to-succeed
  (is (str/ends-with? (shell/cancel-script "/w/1-1" "42")
                      "kill -TERM -\"$p\" 2>/dev/null || { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; exit $k")
      "a failed signal removes the mark it made and fails the line; a missing mark fails it too"))

(deftest ^{:stratum 0} test-a-cancel-signals-the-harness-process-group-the-launch-recorded
  (let [dir "/w/.miniforge/worker/1-1"
        launch (shell/launch-script "/w" dir (str dir "/inputs-1") ["claude" "-p"])]
    (is (str/includes? launch (str "'setsid' 'sh' '-c' 'c=0; trap \"\" TERM; echo $$ > '\\''" dir "/launch/pid.new'\\'' && mv '\\''"
                                   dir "/launch/pid.new'\\'' '\\''" dir "/launch/pid'\\'' || exit 1; exec > /dev/null; "
                                   "trap c=1 TERM; ( for f in '\\''" dir "/cancel'\\''*; do { [ -e \"$f\" ] || [ -L \"$f\" ]; } && "
                                   "exit 143; done; [ \"$c\" = 1 ] && exit 143; exec \"$@\" ) <")))
    (is (str/includes? launch (str "' 'harness' 'claude' '-p' 2>/dev/null & echo \"$!\"); if [ -e '" dir "/launch/pid' ]; then "
                                   "echo \"$p\"; else rm -f '" dir "/launch/pid.new'; rmdir '" dir "/launch'; exit 1; fi;")))
    (is (not (str/includes? launch "pgid")))
    (is (str/includes? launch (str "if mkdir '" dir "/launch' 2>/dev/null; then if mv '" dir "/inputs-1'/* '" dir "' && rmdir '" dir "/inputs-1'; then p=$(")))
    (is (str/includes? launch (str "else rm -f '" dir "/inputs-1'/*; rmdir '" dir "/inputs-1' 2>/dev/null; rmdir '" dir "/launch'; exit 1; fi;")))
    (is (str/includes? launch (str "else rm -f '" dir "/inputs-1'/*;")))
    (is (str/ends-with? launch (str "p=$(cat '" dir "/launch/pid' 2>/dev/null) || exit 75; echo \"$p claimed\"; fi")))
    (is (= (str "p='42'; case \"$p\" in ''|0*|1|*[!0-9]*) exit 1 ;; esac; m='" dir "/cancel'-$$; made=0; k=0; mkdir \"$m\" 2>/dev/null && made=1; "
                "[ -e \"$m\" ] || [ -L \"$m\" ] || k=1; kill -TERM -\"$p\" 2>/dev/null || { [ \"$made\" = 1 ] && rmdir \"$m\"; exit 1; }; "
                "exit $k")
           (shell/cancel-script dir "42")))))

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

(defn- ^{:stratum 0} decoy-group
  "A `sleep` that leads its own process group, as a launched harness does, and the group id `ps` reports for it."
  []
  (let [decoy (.start (ProcessBuilder. ["python3" "-c" "import os; os.setsid(); os.execvp('sleep', ['sleep', '30'])"]))]
    (Thread/sleep 500)
    [decoy (str/trim (:out (sh/sh "ps" "-o" "pgid=" "-p" (str (.pid decoy)))))]))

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
  (let [status (shell/status-script "/w/d" "42")]
    (is (str/starts-with? status "[ -d /proc/self/task ] || exit 1;"))
    (is (str/includes? status "read -r _ _ _ _ a < /proc/loadavg || exit 1; for f in /proc/[0-9]*/task/[0-9]*/stat; do"))
    (is (str/includes? status "t=; { while IFS= read -r l; do t=\"$t$l \"; done < \"$f\"; } 2>/dev/null;")
        "a stat is read whole, since a task's name can hold a newline")
    (is (str/includes? status "case \"$t\" in *\") \"*) ;; *) [ -e \"${f%/stat}\" ] && exit 1; continue;; esac;")
        "a stat it cannot read whole while its task remains fails the line")
    (is (str/includes? status "if [ \"$3\" = '42' ] && [ \"$1\" != Z ]; then echo running; exit 0; fi; done;"))
    (is (str/includes? status "read -r _ _ _ _ b < /proc/loadavg || exit 1; [ \"$a\" = \"$b\" ] && break;")
        "no member counts only when nothing was created during the scan")
    (is (not (str/includes? status "$(cat")) "the scan itself starts no process")))

(deftest ^{:stratum 0} test-credential-check-names-only-safe-variables
  (is (= "test -n \"${A_KEY:-}${B_TOKEN:-}\"" (shell/credential-script #{"B_TOKEN" "A_KEY" "x;rm -rf /"}))))

(deftest ^{:stratum 0} test-status-stays-running-while-a-thread-outlives-its-leading-thread
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "threads" (make-array FileAttribute 0)))
          decoy (.start (ProcessBuilder. ["python3" "-c" (str "import ctypes, os, threading, time; os.setsid(); "
                                                             "threading.Thread(target=time.sleep, args=(30,)).start(); "
                                                             "ctypes.CDLL(None).pthread_exit(None)")]))
          pid (str (.pid decoy))
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir pid))))]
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

(deftest ^{:stratum 0} test-status-reads-a-member-whose-name-holds-a-newline
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "names" (make-array FileAttribute 0)))
          decoy (.start (ProcessBuilder. ["python3" "-c" (str "import ctypes, os, time; os.setsid(); "
                                                             "ctypes.CDLL(None).prctl(15, b'worker\\nhidden', 0, 0, 0); "
                                                             "time.sleep(30)")]))
          pid (str (.pid decoy))
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir pid))))]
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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-cancel-line-stops-a-group-under-dash-bash-and-busybox
  (let [shells (filterv present? [["dash"] ["bash"] ["busybox" "sh"]])]
    (is (some #{["dash"]} shells))
    (doseq [argv shells]
      (let [[decoy group] (decoy-group)
            own? (and (= (str (.pid decoy)) group) (< 1 (.pid decoy)))]
        (try
          (testing (str "given " (first argv) " → the decoy's group, checked to be its own above 1, is stopped by TERM")
            (is own?)
            (when own?
              (is (= 1 (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script "/nonexistent/1-1" group)))))
                  "a cancel mark it cannot make still signals, but reports the cancel not requested")
              (is (.waitFor decoy 5 TimeUnit/SECONDS))
              (is (= 143 (.exitValue decoy)))))
          (testing (str "given " (first argv) " and no group id, or 1 → nothing is signalled and the line fails")
            (is (= 1 (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script "/w" "")))) (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script "/w" "1")))))))
          (finally (.destroyForcibly decoy)))))))

(deftest ^{:stratum 1} test-status-stays-running-while-a-group-member-lives
  (when (.exists (io/file "/proc/self/stat"))
    (let [dir (str (Files/createTempDirectory "status" (make-array FileAttribute 0)))
          [decoy group] (decoy-group)
          status #(str/trim (:out (sh/sh "sh" "-c" (shell/status-script dir group))))]
      (try
        (spit (str dir "/exit") "143\n")
        (testing "given the exit recorded, but a member of the turn's group alive → running"
          (is (= "running" (status))))
        (.waitFor (.destroyForcibly decoy))
        (testing "given the group gone → the recorded exit"
          (is (= "143" (status))))
        (finally (.destroyForcibly decoy))))))
