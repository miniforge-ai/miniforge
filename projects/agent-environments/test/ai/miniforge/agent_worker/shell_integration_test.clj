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
(ns ai.miniforge.agent-worker.shell-integration-test
  (:require
   [ai.miniforge.agent-worker.native.shell :as shell]
   [clojure.java.io :as io]
   [clojure.java.shell :as sh]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-arguments-are-single-quoted
  (is (= "'it'\\''s'" (shell/quote-arg "it's")))
  (is (= "'a b' '$HOME'" (shell/command-line ["a b" "$HOME"]))))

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
        (let [launched (sh/sh "sh" "-c" (launch))]
          (is (zero? (:exit launched)))
          (is (re-matches shell/process-identity (str/trim (:out launched))))
          (is (= (:out launched) (slurp pid)) "the identity printed is the one recorded")))
      (testing "given a slow wrapper → the pid is printed only once recorded, so no cancel reaches it before it ignores TERM"
        (let [dir2 (str root "/1-2")
              staging2 (str dir2 "/inputs-1")]
          (.mkdirs (io/file staging2))
          (spit (io/file staging2 "prompt.txt") "hi")
          (is (zero? (:exit (sh/sh "sh" "-c" (str/replace (shell/launch-script root dir2 staging2 ["true"]) "c=0; trap"
                                                          "c=0; sleep 1; trap")))))
          (is (.exists (io/file dir2 "launch/pid")))))
      (doseq [[n given harness [from to] printed recorded]
              [[4 "a harness that deletes the record before the call looks for it → the identity is printed"
                ["rm" (str root "/1-4/launch/pid")] ["&); if" "&); sleep 1; if"] shell/process-identity []]
               [5 "a wrapper whose identity never reaches the call → nothing is printed"
                ["true"] ["echo \"$r\"; exec" "exec"] #"" ["pid"]]]]
        (testing (str "given " given ", and the claim is kept")
          (let [dir (str root "/1-" n)
                staging (str dir "/inputs-1")
                _ (.mkdirs (io/file staging))
                _ (spit (io/file staging "prompt.txt") "hi")
                launched (sh/sh "sh" "-c" (str/replace (shell/launch-script root dir staging harness) from to))]
            (is (zero? (:exit launched)))
            (is (re-matches printed (str/trim (:out launched))))
            (is (= recorded (vec (.list (io/file dir "launch"))))))))
      (testing "given a call killed before its wrapper reports → the wrapper still records itself and runs the harness"
        (let [dir3 (str root "/1-3")
              staging3 (str dir3 "/inputs-1")
              exit (io/file dir3 "exit")
              _ (.mkdirs (io/file staging3))
              _ (spit (io/file staging3 "prompt.txt") "hi")
              call (.start (ProcessBuilder. ["sh" "-c" (str/replace (shell/launch-script root dir3 staging3 ["true"]) "c=0; trap"
                                                                    "c=0; sleep 2; trap")]))]
          (Thread/sleep 1000)
          (.waitFor (.destroyForcibly call))
          (is (not (.exists (io/file dir3 "launch/pid"))) "killed before the wrapper reports")
          (loop [n 0]
            (when (and (< n 50) (str/blank? (when (.exists exit) (slurp exit))))
              (Thread/sleep 100)
              (recur (inc n))))
          (is (= "0\n" (slurp exit)))
          (is (.exists (io/file dir3 "launch/pid"))))))))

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

(defn- ^{:stratum 0} process-ref
  "A live process's identity, as a wrapper records its own: pid and start time."
  [process]
  (let [stat (:out (sh/sh "cat" (str "/proc/" (.pid process) "/stat")))]
    (str (.pid process) "." (nth (str/split (subs stat (+ 2 (str/last-index-of stat ") "))) #" ") 19))))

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
  (is (= ["/work#1/.miniforge/worker/1-1" "4242.7"] (shell/split-ref (shell/process-ref "/work#1/.miniforge/worker/1-1" "4242.7")))))

(deftest ^{:stratum 0} test-a-turns-mark-names-one-directory-without-whitespace
  (let [marks (map shell/turn-mark ["/w/a b" "/w/a\nb" "/w/a+b" "/w/a%0Ab"])]
    (is (apply distinct? marks))
    (is (every? #(re-matches #"\S+" %) marks))))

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
    (is (= :state/unknown (:status/state (shell/status-of "99999999999999999999"))))))

(defn- ^{:stratum 0} temp-dir [] (str (Files/createTempDirectory "table" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} stat-line
  "A `/proc` stat of a process in group 42, whose name holds a newline and `) `."
  [state start]
  (str "42 (a ) b\nc) " state " 1 42 " (str/join (repeat 16 "0 ")) start " 0\n"))

(deftest ^{:stratum 0} test-credential-check-names-only-safe-variables
  (is (= "test -n \"${A_KEY:-}${B_TOKEN:-}\"" (shell/credential-script #{"B_TOKEN" "A_KEY" "x;rm -rf /"}))))

(deftest ^{:stratum 0} test-cancel-and-status-refuse-an-id-they-cannot-check
  (doseq [id ["" "0.7" "1.7" "x.7" "42:7:42:00000000000000000000000000000001"]]
    (is (= 1 (:exit (sh/sh "sh" "-c" (shell/cancel-script "/nonexistent" id)))) (pr-str id))
    (is (= 1 (:exit (sh/sh "sh" "-c" (shell/status-script "/nonexistent" id)))) (pr-str id))))

(defn- ^{:stratum 0} status-over
  "Exit and output of the status line of turn 42.7 in `dir` over a fake `/proc` that holds `files`, its recorded exit 0."
  [dir files]
  (doseq [[path text] (merge {"exit" "0\n" "proc/loadavg" "0.00 0.00 0.00 1/1 42\n" "proc/self/task/1/stat" ""} files)]
    (io/make-parents (io/file dir path))
    (spit (io/file dir path) text))
  (let [result (sh/sh "sh" "-c" (str/replace (shell/status-script dir "42.7") "/proc/" (str dir "/proc/")))]
    [(:exit result) (str/trim (:out result))]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-status-tells-the-turns-group-from-the-process-table
  (doseq [[given text expected] [["the wrapper alive → running" (stat-line "S" 7) [0 "running"]]
                                 ["the wrapper a zombie → the recorded exit" (stat-line "Z" 7) [0 "0"]]
                                 ["its pid given to a later process → the recorded exit" (stat-line "S" 8) [0 "0"]]
                                 ["a stat that cannot be read whole → the line fails" "42 (a" [1 ""]]]]
    (testing (str "given " given)
      (is (= expected (status-over (temp-dir) {"proc/42/stat" text "proc/42/task/42/stat" text})))))
  (testing "given a process whose tasks cannot be listed → the line fails"
    (is (= [1 ""] (status-over (temp-dir) {"proc/43/stat" (stat-line "S" 9)})))))

(deftest ^{:stratum 1} test-only-a-whole-environment-entry-marks-a-survivor
  (doseq [[given environ expected] [["the mark among other entries → running" "A=1\u0000%s\u0000B=2\u0000" [0 "running"]]
                                    ["a longer name that ends like the mark's → the line fails" "SAVED_%s\u0000" [1 ""]]
                                    ["the mark inside another value → the line fails" "NOTE=%s\u0000" [1 ""]]
                                    ["the mark on a line of another value → the line fails" "NOTE=a\n%s\u0000" [1 ""]]
                                    ["a later turn's mark → the line fails" "%s0\u0000" [1 ""]]]
          :let [dir (temp-dir)
                survivor {"proc/43/task/43/stat" (stat-line "S" 9)
                          "proc/43/task/43/environ" (format environ (shell/turn-mark dir))}]]
    (testing (str "given the wrapper gone and a survivor with " given)
      (is (= expected (status-over dir survivor)))
      (when (= [0 "running"] expected)
        (is (= expected (status-over dir {"proc/41/task/41/stat" (stat-line "S" 9) "proc/41/task/41/environ" "A=1\u0000"}))
            "an unmarked member beside it is in the same session, so in the turn's group")))))

(deftest ^{:stratum 1} test-hosted-launch-keeps-bearer-and-prompt-on-separate-channels
  (when (linux?)
    (let [root (str (Files/createTempDirectory "hosted-launch" (make-array FileAttribute 0)))
          dir (str root "/1-1")
          staging (str dir "/inputs-1")
          exit (io/file dir "exit")
          token (apply str (repeat 43 "x"))]
      (try
        (.mkdirs (io/file staging))
        (spit (io/file staging "prompt.txt") "fixture prompt")
        (let [script (shell/launch-script root dir staging
                                          ["sh" "-c" "printf '%s\n' \"$MINIFORGE_MODEL_TOKEN\"; cat"] "MINIFORGE_MODEL_TOKEN")
              launched (sh/sh "sh" "-c" script :in (str token "\n")
                              :env (assoc (into {} (System/getenv)) "MINIFORGE_MODEL_TOKEN" "inherited"))]
          (is (zero? (:exit launched)))
          (is (re-matches shell/process-identity (str/trim (:out launched)))))
        (loop [n 0]
          (when (and (< n 100) (not (.exists exit)))
            (Thread/sleep 20)
            (recur (inc n))))
        (is (= "0" (str/trim (slurp exit))))
        (is (= (str token "\nfixture prompt") (slurp (io/file dir "out.jsonl")))
            "the harness reads the credential from its environment and the prompt from its input, and an inherited value of the same name never reaches it")
        (finally (doseq [file (reverse (file-seq (io/file root)))] (io/delete-file file true)))))))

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

(deftest ^{:stratum 1} test-reused-group-is-never-treated-as-an-active-turn
  (when (linux?)
    (let [dir (str (Files/createTempDirectory "stale-group" (make-array FileAttribute 0)))
          decoy (decoy-group)
          [pid started] (str/split (process-ref decoy) #"\.")
          stale (str pid "." (dec (parse-long started)))]
      (try
        (spit (str dir "/exit") "0")
        (let [status (sh/sh "sh" "-c" (shell/status-script dir stale))]
          (is (= [0 "0"] [(:exit status) (str/trim (:out status))])))
        (is (= 1 (:exit (sh/sh "sh" "-c" (shell/cancel-script dir stale)))))
        (is (.isAlive decoy))
        (is (empty? (filter #(str/starts-with? (.getName %) "cancel-") (.listFiles (io/file dir)))))
        (finally (.destroyForcibly decoy))))))

(deftest ^{:stratum 1} test-a-cancel-signals-the-exact-group
  (when (linux?)
    (let [shells (filterv present? [["dash"] ["bash"] ["busybox" "sh"]])]
      (is (some #{["dash"]} shells))
      (doseq [argv shells
              [marked? exit] [[true 0] [false 1]]]
        (let [decoy (decoy-group)
              ref (process-ref decoy)
              dir (str (Files/createTempDirectory "signal-group" (make-array FileAttribute 0)))]
          (try
            (testing (str (first argv) " given a cancel mark it " (if marked? "can" "cannot") " make → signalled, exit " exit)
              (is (= exit (:exit (apply sh/sh (conj argv "-c" (shell/cancel-script (str dir (when-not marked? "/none")) ref))))))
              (is (.waitFor decoy 5 TimeUnit/SECONDS))
              (is (= 143 (.exitValue decoy))))
            (finally (.destroyForcibly decoy))))))))

(deftest ^{:stratum 1} test-a-tool-that-outlives-its-wrapper-is-the-turns-by-its-mark
  (when (linux?)
    (doseq [[given tool marked?] [["a tool that inherited the turn's environment" "sleep 30" true]
                                  ["a tool started with an empty environment" "env -i sleep 30" false]]]
      (let [root (str (Files/createTempDirectory "outlives" (make-array FileAttribute 0)) "/a\nb c")
            dir (str root "/1-1")
            staging (str dir "/inputs-1")
            line #(sh/sh "sh" "-c" %)
            wait! (fn [done?] (loop [n 0] (or (done?) (when (< n 50) (Thread/sleep 100) (recur (inc n))))))
            _ (.mkdirs (io/file staging))
            _ (spit (io/file staging "prompt.txt") "hi")
            id (str/trim (:out (line (shell/launch-script root dir staging ["sh" "-c" (str tool " & echo $! > '" root "/tool'")]))))
            status #(line (shell/status-script dir id))]
        (is (wait! #(not (.exists (io/file "/proc" (first (str/split id #"\.")))))) "the wrapper has ended and been reaped")
        (let [survivor (.orElseThrow (ProcessHandle/of (parse-long (str/trim (slurp (str root "/tool"))))))]
          (try
            (if marked?
              (testing (str "given " given " → running, and a cancel stops it")
                (is (= "running\n" (:out (status))))
                (is (zero? (:exit (line (shell/cancel-script dir id)))))
                (is (wait! #(= "0\n" (:out (status))))))
              (testing (str "given " given " → neither running nor ended can be told, and a cancel signals nothing")
                (is (= 1 (:exit (status))))
                (is (str/includes? (:err (status)) "carries the turn mark"))
                (is (= 1 (:exit (line (shell/cancel-script dir id)))))
                (is (.isAlive survivor))))
            (finally (.destroyForcibly survivor))))))))
