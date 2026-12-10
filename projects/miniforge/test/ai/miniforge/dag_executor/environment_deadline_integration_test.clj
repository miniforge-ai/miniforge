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
(ns ai.miniforge.dag-executor.environment-deadline-integration-test
  "The in-environment supervisor stops a command and its children at the
   caller's deadline, alone and through each adapter. Stand-in `docker` and
   `kubectl` CLIs run the environment's argv on the host's `sh`; where the
   host has no `setsid` (macOS), a stand-in built on Perl's POSIX::setsid
   takes its place."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} short-deadline-ms
  "The shortest deadline the supervisor takes (one whole second), so a test
   that waits for it stays fast."
  1000)

(def ^{:stratum 0 :private true} roomy-deadline-ms
  "A deadline no command here reaches: the call must end on its own."
  30000)

(def ^{:stratum 0 :private true} outliving-seconds
  "How long a stand-in child sleeps: past every deadline here, so only a
   stop ends it."
  60)

(def ^{:stratum 0 :private true} reap-wait-ms
  "How long a stopped process may take to be reaped before it counts as
   still running."
  2000)

(def ^{:stratum 0 :private true} overflow-extra-bytes
  "Bytes written past the capture limit, so the cap must trip."
  1024)

(def ^{:stratum 0 :private true} race-runs
  "How many fast commands to supervise back to back: the first script
   printed a job notice on about half of them."
  100)

(def ^{:stratum 0 :private true} sleep-exit-delay
  "Seconds the stand-in `sleep` takes to exit after TERM, so a watchdog
   that does not wait for it has exited first."
  "0.5")

(def ^{:stratum 0 :private true} poll-seconds
  "How often a fixture command checks for the file it waits on."
  "0.05")

(def ^{:stratum 0 :private true} missing-tmpdir
  "A TMPDIR that does not exist, so nothing can be written there."
  "/nonexistent/miniforge-tmp")

(defn ^{:stratum 0} temp-dir []
  (.toFile (java.nio.file.Files/createTempDirectory
            "env-deadline" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn ^{:stratum 0} executable! [^java.io.File file text]
  (spit file text)
  (.setExecutable file true)
  file)

(defn ^{:stratum 0} path-with-setsid [dir]
  (let [path (System/getenv "PATH")
        stand-in (io/file dir "setsid")]
    (if (zero? (:exit (shell/sh "sh" "-c" "command -v setsid")))
      path
      (do (spit stand-in (str "#!/bin/sh\n"
                              "exec perl -MPOSIX=setsid -e "
                              "'setsid() or die \"setsid: $!\\n\"; "
                              "exec {$ARGV[0]} @ARGV or die \"$ARGV[0]: $!\\n\"' \"$@\"\n"))
          (.setExecutable stand-in true)
          (str dir ":" path)))))

(defn ^{:stratum 0} pid-in [file]
  (parse-long (str/trim (slurp file))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parent-recording-sleep! [dir]
  (executable! (io/file dir "sleep")
               (str "#!/bin/sh\n"
                    "trap 'kill \"$k\" 2>/dev/null; /bin/sleep " sleep-exit-delay "; "
                    "ps -o ppid= -p $$ > \"" dir "/ppid-at-exit\"; exit 0' TERM\n"
                    "ps -o ppid= -p $$ > \"" dir "/ppid-at-start\"\n"
                    "/bin/sleep \"$1\" & k=$!\n"
                    ": > \"" dir "/started\"\n"
                    "wait \"$k\"\n")))

(defn ^{:stratum 1} stopped-within-reap-wait? [pid]
  (let [handle (.orElse (java.lang.ProcessHandle/of pid) nil)]
    (or (nil? handle)
        (some? (deref (.onExit ^java.lang.ProcessHandle handle) reap-wait-ms nil)))))

(defn ^{:stratum 1} term-ignoring-child-command [pid-file]
  ["sh" "-c" (str "trap '' TERM; sleep " outliving-seconds " & echo $! > '" pid-file "'; wait")])

(defn ^{:stratum 1} background-child-command [pid-file]
  ["sh" "-c" (str "sleep " outliving-seconds " >/dev/null 2>&1 & echo $! > '" pid-file "'; exit 0")])

(defn ^{:stratum 1} run-supervised
  ([dir timeout-ms argv] (run-supervised dir timeout-ms argv {}))
  ([dir timeout-ms argv env]
   (let [start (System/currentTimeMillis)
         full-env (merge (into {} (System/getenv)) {"PATH" (path-with-setsid dir)} env)
         reply (apply shell/sh (concat (sut/supervised-argv timeout-ms argv) [:env full-env]))]
     (assoc reply :elapsed-ms (- (System/currentTimeMillis) start)))))

(defn ^{:stratum 1} runtime-running-on-host [dir]
  (executable! (io/file dir "runtime")
               (str "#!/bin/sh\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "shift\n"
                    "while [ $# -gt 0 ]; do case \"$1\" in -w|--env-file) shift 2;; -*) shift;; *) break;; esac; done\n"
                    "shift\n"
                    "exec \"$@\"\n")))

(defn ^{:stratum 1} kubectl-running-on-host [dir]
  (executable! (io/file dir "kubectl")
               (str "#!/bin/sh\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "while [ \"$1\" != -- ]; do shift; done; shift\n"
                    "exec \"$@\"\n")))

(deftest ^{:stratum 1} a-fast-command-gets-no-job-notice-test
  (testing "the watchdog is cancelled before or after it sets its trap: either way stderr stays silent"
    (let [loop-script (str "i=0; while [ $i -lt " race-runs " ]; do "
                           "sh -c \"$1\" sh " (sut/deadline-seconds roomy-deadline-ms) " true || exit 1; "
                           "i=$((i+1)); done")
          reply (shell/sh "sh" "-c" loop-script "sh" sut/supervisor-script)]
      (is (= 0 (:exit reply)))
      (is (= "" (:err reply))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-command-past-its-deadline-is-stopped-with-its-children-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir short-deadline-ms (term-ignoring-child-command pid-file))]
    (is (= process/timeout-exit-code (:exit reply)))
    (is (= "" (:err reply)) "the shell's notice of the stopped job is dropped")
    (is (< (:elapsed-ms reply) sut/host-grace-ms) "stopped at the deadline, not when the child would end")
    (is (stopped-within-reap-wait? (pid-in pid-file)) "the child that ignores TERM is stopped too")))

(deftest ^{:stratum 2} a-command-that-finishes-keeps-its-status-and-output-test
  (let [reply (run-supervised (temp-dir) roomy-deadline-ms ["sh" "-c" "echo out; echo err >&2; exit 3"])]
    (is (= 3 (:exit reply)))
    (is (= "out\n" (:out reply)))
    (is (= "err\n" (:err reply)) "no notice from the supervisor itself")
    (is (< (:elapsed-ms reply) sut/host-grace-ms) "the watchdog does not hold the call open")))

(deftest ^{:stratum 2} a-command-that-exits-first-takes-its-background-jobs-with-it-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir roomy-deadline-ms (background-child-command pid-file))]
    (is (= 0 (:exit reply)))
    (is (< (:elapsed-ms reply) sut/host-grace-ms))
    (is (stopped-within-reap-wait? (pid-in pid-file)) "a job left in the command's group does not run on to the deadline")))

(deftest ^{:stratum 2} the-watchdog-reaps-its-sleep-test
  (testing "the watchdog waits for the sleep it kills, so no zombie is left for PID 1"
    (let [dir (temp-dir)
          started (io/file dir "started")
          wait-for-sleep ["sh" "-c" (str "while [ ! -e '" started "' ]; do /bin/sleep " poll-seconds "; done")]]
      (parent-recording-sleep! dir)
      (run-supervised dir roomy-deadline-ms wait-for-sleep
                      {"PATH" (str dir ":" (path-with-setsid dir))})
      (let [exit-file (io/file dir "ppid-at-exit")
            exited? (.exists exit-file)]
        (is exited? "the sleep exited before the supervisor returned")
        (is (= (str/trim (slurp (io/file dir "ppid-at-start")))
               (when exited? (str/trim (slurp exit-file))))
            "the sleep's parent was still the watchdog when it exited")))))

(deftest ^{:stratum 2} the-deadline-holds-without-a-writable-tmpdir-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir short-deadline-ms (term-ignoring-child-command pid-file)
                              {"TMPDIR" missing-tmpdir})]
    (is (= process/timeout-exit-code (:exit reply)))
    (is (< (:elapsed-ms reply) sut/host-grace-ms))
    (is (stopped-within-reap-wait? (pid-in pid-file)))))

(deftest ^{:stratum 2} exec-in-container-stops-the-command-at-the-deadline-test
  (testing "the runtime CLI's exec runs the supervisor, which stops the command inside"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          runtime (descriptor/make-descriptor {:runtime-kind :podman
                                               :executable (str (runtime-running-on-host dir))})
          reply (oci-ctr/exec-in-container runtime "c" (term-ignoring-child-command pid-file)
                                           {:timeout-ms short-deadline-ms})]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (< (:duration-ms (:data reply)) sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (stopped-within-reap-wait? (pid-in pid-file))))))

(deftest ^{:stratum 2} exec-in-pod-stops-the-command-at-the-deadline-test
  (testing "kubectl exec runs the supervisor, which stops the command in the Pod"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host dir)) "ns" "p"
                                             (term-ignoring-child-command pid-file)
                                             {:timeout-ms short-deadline-ms})]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (< (:duration-ms (:data reply)) sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (stopped-within-reap-wait? (pid-in pid-file))))))

(deftest ^{:stratum 2} exec-in-pod-caps-output-test
  (testing "output past the capture limit stops kubectl and says why"
    (let [overflow-bytes (+ subprocess/max-captured-bytes overflow-extra-bytes)
          reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host (temp-dir))) "ns" "p"
                                             (str "head -c " overflow-bytes " /dev/zero")
                                             {:timeout-ms roomy-deadline-ms})]
      (is (result/ok? reply))
      (is (= process/output-limit-exit-code (:exit-code (:data reply))))
      (is (str/includes? (:stderr (:data reply)) "capture limit")))))

(deftest ^{:stratum 2} exec-in-pod-without-a-deadline-keeps-the-result-test
  (let [reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host (temp-dir))) "ns" "p"
                                           "echo out; echo err >&2; exit 3" {})]
    (is (= {:exit-code 3 :stdout "out\n" :stderr "err\n"}
           (select-keys (:data reply) [:exit-code :stdout :stderr])))))

(comment
  (run-supervised (temp-dir) short-deadline-ms ["sleep" "5"]))
