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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline-test
  "The in-environment supervisor stops a command and its children at the
   caller's deadline, through each adapter. Stand-in `docker` and `kubectl`
   CLIs run the environment's argv on the host's `sh`; where the host has no
   `setsid` (macOS), a stand-in built on Perl's POSIX::setsid takes its place."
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

(defn ^{:stratum 0} temp-dir []
  (.toFile (java.nio.file.Files/createTempDirectory
            "env-deadline" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn ^{:stratum 0} executable! [^java.io.File file text]
  (spit file text)
  (.setExecutable file true)
  file)

(defn ^{:stratum 0} alive? [pid]
  (-> (java.lang.ProcessHandle/of pid) (.map (fn [^java.lang.ProcessHandle h] (.isAlive h))) (.orElse false)))

(defn ^{:stratum 0} path-with-setsid
  "A PATH with `setsid` on it: the host's, or, for a host without one, a
   stand-in in `dir` built on Perl's POSIX::setsid."
  [dir]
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

(defn ^{:stratum 0} spawning-command
  "sh argv that starts a child ignoring TERM, writes its pid to `pid-file`,
   and waits for it."
  [pid-file]
  ["sh" "-c" (str "trap '' TERM; sleep 60 & echo $! > '" pid-file "'; wait")])

(deftest ^{:stratum 0} supervised-argv-test
  (testing "no deadline: the argv runs as it is"
    (is (= ["true"] (sut/supervised-argv nil ["true"])))
    (is (= ["true"] (sut/supervised-argv 0 ["true"]))))
  (testing "a deadline: the supervisor runs the argv with whole seconds, at least one"
    (is (= ["sh" "-c" sut/supervisor-script "sh" "2" "echo" "a b"]
           (sut/supervised-argv 1500 ["echo" "a b"])))
    (is (= "1" (nth (sut/supervised-argv 1 ["true"]) 4))))
  (testing "the host waits past the deadline, or not at all without one"
    (is (= (+ 1000 sut/host-grace-ms) (sut/host-timeout-ms 1000)))
    (is (nil? (sut/host-timeout-ms nil)))))

(deftest ^{:stratum 0} exec-argv-test
  (testing "no deadline: kubectl runs the command as it is"
    (is (= ["k" "exec" "p" "-n" "ns" "--" "sh" "-c" "ls"]
           (kubernetes-exec/exec-argv "k" "ns" "p" nil "ls"))))
  (testing "a deadline: kubectl runs it under the supervisor"
    (is (= ["k" "exec" "p" "-n" "ns" "--" "sh" "-c" sut/supervisor-script "sh" "1" "true"]
           (kubernetes-exec/exec-argv "k" "ns" "p" 1000 ["true"])))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-supervised
  "Run `argv` under the supervisor on the host with `timeout-ms`; the
   result of `clojure.java.shell/sh` plus the elapsed ms."
  [dir timeout-ms argv]
  (let [start (System/currentTimeMillis)
        reply (apply shell/sh (concat (sut/supervised-argv timeout-ms argv)
                                      [:env (assoc (into {} (System/getenv))
                                                   "PATH" (path-with-setsid dir))]))]
    (assoc reply :elapsed-ms (- (System/currentTimeMillis) start))))

(defn ^{:stratum 1} running-runtime
  "A stand-in runtime CLI whose `exec` runs the argv after the container id
   on the host, with `setsid` on its PATH."
  [dir]
  (executable! (io/file dir "runtime")
               (str "#!/bin/sh\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "shift\n"
                    "while [ $# -gt 0 ]; do case \"$1\" in -w|--env-file) shift 2;; -*) shift;; *) break;; esac; done\n"
                    "shift\n"
                    "exec \"$@\"\n")))

(defn ^{:stratum 1} running-kubectl
  "A stand-in kubectl whose `exec` runs the argv after `--` on the host, with
   `setsid` on its PATH."
  [dir]
  (executable! (io/file dir "kubectl")
               (str "#!/bin/sh\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "while [ \"$1\" != -- ]; do shift; done; shift\n"
                    "exec \"$@\"\n")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-command-past-its-deadline-is-stopped-with-its-children-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir 1000 (spawning-command pid-file))
        child (parse-long (str/trim (slurp pid-file)))]
    (is (= process/timeout-exit-code (:exit reply)))
    (is (= "" (:err reply)) "the shell's notice of the stopped job is dropped")
    (is (< (:elapsed-ms reply) 10000) "stopped at the deadline, not when the child would end")
    (is (not (alive? child)) "the child that ignores TERM is stopped too")))

(deftest ^{:stratum 2} a-command-that-finishes-keeps-its-status-and-output-test
  (let [reply (run-supervised (temp-dir) 30000 ["sh" "-c" "echo out; echo err >&2; exit 3"])]
    (is (= 3 (:exit reply)))
    (is (= "out\n" (:out reply)))
    (is (= "err\n" (:err reply)) "no notice from the supervisor itself")
    (is (< (:elapsed-ms reply) 10000) "the watchdog does not hold the call open")))

(deftest ^{:stratum 2} exec-in-container-stops-the-command-at-the-deadline-test
  (testing "the runtime CLI's exec runs the supervisor, which stops the command inside"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          runtime (descriptor/make-descriptor {:runtime-kind :podman
                                               :executable (str (running-runtime dir))})
          start (System/currentTimeMillis)
          reply (oci-ctr/exec-in-container runtime "c" (spawning-command pid-file)
                                           {:timeout-ms 1000})
          elapsed (- (System/currentTimeMillis) start)
          child (parse-long (str/trim (slurp pid-file)))]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (< elapsed sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (not (alive? child))))))

(deftest ^{:stratum 2} exec-in-pod-stops-the-command-at-the-deadline-test
  (testing "kubectl exec runs the supervisor, which stops the command in the Pod"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          start (System/currentTimeMillis)
          reply (kubernetes-exec/exec-in-pod (str (running-kubectl dir)) "ns" "p"
                                             (spawning-command pid-file) {:timeout-ms 1000})
          elapsed (- (System/currentTimeMillis) start)
          child (parse-long (str/trim (slurp pid-file)))]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (< elapsed sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (not (alive? child))))))

(deftest ^{:stratum 2} exec-in-pod-caps-output-test
  (testing "output past the capture limit stops kubectl and says why"
    (let [dir (temp-dir)
          reply (kubernetes-exec/exec-in-pod
                 (str (running-kubectl dir)) "ns" "p"
                 (str "head -c " (+ subprocess/max-captured-bytes 1024) " /dev/zero")
                 {:timeout-ms 60000})]
      (is (result/ok? reply))
      (is (= process/output-limit-exit-code (:exit-code (:data reply))))
      (is (str/includes? (:stderr (:data reply)) "capture limit")))))

(deftest ^{:stratum 2} exec-in-pod-without-a-deadline-keeps-the-result-test
  (let [reply (kubernetes-exec/exec-in-pod (str (running-kubectl (temp-dir))) "ns" "p"
                                           "echo out; echo err >&2; exit 3" {})]
    (is (= {:exit-code 3 :stdout "out\n" :stderr "err\n"}
           (select-keys (:data reply) [:exit-code :stdout :stderr])))))
