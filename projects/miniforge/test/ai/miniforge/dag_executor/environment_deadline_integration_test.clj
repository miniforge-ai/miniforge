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
   takes its place. The host holds the supervisor's stdin through the real
   transport (`command/run-held!`), as the adapters do."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} short-deadline-ms
  "A deadline short enough to keep a test that waits for it fast, and long
   enough for the command to start first."
  1000)

(def ^{:stratum 0 :private true} sub-second-deadline-ms
  "A deadline under one second: a supervisor that rounded it up to a whole
   second would let a later write through."
  300)

(def ^{:stratum 0 :private true} late-write-seconds
  "When the sub-second fixture writes its file: past `sub-second-deadline-ms`,
   before one second."
  "0.6")

(def ^{:stratum 0 :private true} launch-delay-seconds
  "How long a slow stand-in CLI takes to start the supervisor: most of
   `short-deadline-ms`, so a write `late-write-seconds` into the command
   lands past the caller's deadline and before the supervisor's own."
  "0.8")

(def ^{:stratum 0 :private true} lookup-deadline-ms
  "The deadline for a call whose pod lookup is slow: long enough that a
   loaded host still finds the pod before it."
  3000)

(def ^{:stratum 0 :private true} slow-lookup-seconds
  "How long the slow pod lookup takes: most of `lookup-deadline-ms`."
  "2.0")

(def ^{:stratum 0 :private true} after-lookup-write-seconds
  "When the command after a slow lookup writes its file: past what the
   lookup left of `lookup-deadline-ms`, well inside the whole of it."
  "1.5")

(def ^{:stratum 0 :private true} caller-shell-options
  "Shell options a caller can export to a bash `sh` through SHELLOPTS that
   change how a script runs."
  "errexit:nounset:pipefail")

(def ^{:stratum 0 :private true} roomy-deadline-ms
  "A deadline no command here reaches: the call must end on its own."
  30000)

(def ^{:stratum 0 :private true} own-timeout-code
  "A command that exits at once with the code a stopped one gets."
  ["sh" "-c" (str "exit " process/timeout-exit-code)])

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
  "How many fast commands to supervise back to back: earlier scripts printed
   a job notice on about half, left a sleep running on about a third, and
   kept a few waiting out their whole deadline."
  100)

(def ^{:stratum 0 :private true} staggered-command
  "Commands that end 0 to 9 ms after they start, so some stops land while
   the supervisor forks its sleep or cat."
  "/bin/sleep 0.00$((i % 10))")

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

(defn ^{:stratum 0} env-argv
  "`argv` run by `env` with `env`'s assignments."
  [env argv]
  (into ["env"] (concat (map (partial str/join "=") env) argv)))

(def ^{:stratum 0 :private true} decoy-seconds
  "How long a decoy process sleeps: past any test's deadline, so it is alive
   unless something signalled it."
  60)

(defn ^{:stratum 0} held-run
  "Run `argv` as the adapters do, its stdin held open for `stdin-ms` and
   the call bounded `host-grace-ms` after that."
  [stdin-ms argv]
  (command/run-held! (deadline/after-ms (+ stdin-ms sut/host-grace-ms))
                     (deadline/after-ms stdin-ms)
                     (vec argv)))

(defn ^{:stratum 0} execute-with-credentials
  "Run `command` through an OCI executor whose environment `c` recorded a
   remote with a credential, as acquire records one, asking for it, with
   `runtime` as given and a `timeout-ms` deadline."
  [runtime timeout-ms command]
  (let [executor (oci-cli/create-oci-cli-executor {:runtime-kind :podman
                                                   :executable (str runtime)})
        remote (capsule-git/recorded-remote {:repo-url "https://u:t@example.test/o/r.git"}
                                            "https://example.test/o/r.git")
        _ (reset! (:git-remotes executor) {"c" remote})
        start (System/currentTimeMillis)
        reply (proto/execute! executor "c" command {:timeout-ms timeout-ms
                                                    :git-credentials? true})]
    (assoc reply :elapsed-ms (- (System/currentTimeMillis) start))))

(defn ^{:stratum 0} execute-on-uncached-pod
  "Run `command` through a Kubernetes executor that has not cached its pod,
   with `kubectl` as given and a `timeout-ms` deadline."
  [kubectl timeout-ms command]
  (let [executor (kubernetes/create-kubernetes-executor {:kubectl-path (str kubectl)
                                                         :namespace "ns"})
        start (System/currentTimeMillis)
        reply (proto/execute! executor "job" command {:timeout-ms timeout-ms})]
    (assoc reply :elapsed-ms (- (System/currentTimeMillis) start))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start-decoy!
  "A process this test owns, for pids handed to the supervisor as decoys."
  ^Process []
  (.start (ProcessBuilder. ^java.util.List ["sleep" (str decoy-seconds)])))

(defn ^{:stratum 1} fraction-rejecting-sleep! [dir]
  (executable! (io/file dir "sleep")
               (str "#!/bin/sh\n"
                    "case \"$1\" in *.*) echo \"sleep: invalid time interval\" >&2; exit 1;; esac\n"
                    "exec /bin/sleep \"$1\"\n")))

(defn ^{:stratum 1} pid-recording! [dir program]
  (executable! (io/file dir program)
               (str "#!/bin/sh\n"
                    "echo $$ >> \"" dir "/" program "-pids\"\n"
                    "exec /bin/" program " \"$@\"\n")))

(defn ^{:stratum 1} supervise-fast-commands [env command]
  (let [start (System/currentTimeMillis)
        loop-script (str "i=0; while [ $i -lt " race-runs " ]; do "
                         "sh -c \"$1\" sh " (sut/deadline-seconds roomy-deadline-ms) " "
                         (sut/whole-seconds roomy-deadline-ms) " " command " || exit 1; "
                         "i=$((i+1)); done")]
    (-> (held-run roomy-deadline-ms
                  (env-argv env ["sh" "-c" loop-script "sh" sut/supervisor-script]))
        (assoc :elapsed-ms (- (System/currentTimeMillis) start)))))

(defn ^{:stratum 1} stopped-within-reap-wait? [pid]
  (let [handle (.orElse (java.lang.ProcessHandle/of pid) nil)]
    (or (nil? handle)
        (some? (deref (.onExit ^java.lang.ProcessHandle handle) reap-wait-ms nil)))))

(defn ^{:stratum 1} term-ignoring-child-command [pid-file]
  ["sh" "-c" (str "trap '' TERM; sleep " outliving-seconds " & echo $! > '" pid-file "'; wait")])

(defn ^{:stratum 1} background-child-command [pid-file]
  ["sh" "-c" (str "sleep " outliving-seconds " >/dev/null 2>&1 & echo $! > '" pid-file "'; exit 0")])

(defn ^{:stratum 1} run-supervised
  "Run `argv` under the supervisor with a `timeout-ms` deadline. The host
   holds its stdin open for `stdin-ms`: by default past that deadline, so
   the supervisor's own timer is what stops the command."
  ([dir timeout-ms argv] (run-supervised dir timeout-ms argv {}))
  ([dir timeout-ms argv env] (run-supervised dir timeout-ms argv env roomy-deadline-ms))
  ([dir timeout-ms argv env stdin-ms]
   (let [start (System/currentTimeMillis)
         full-env (merge {"PATH" (path-with-setsid dir)} env)
         reply (held-run stdin-ms (env-argv full-env (sut/supervised-argv timeout-ms argv)))]
     (assoc reply :elapsed-ms (- (System/currentTimeMillis) start)))))

(defn ^{:stratum 1} late-write-command
  "A command that writes `written` after `seconds`. Its delay is
   `/bin/sleep`, so a stand-in `sleep` on PATH, there for the supervisor's
   timer, cannot cut it short and let the write through early."
  ([written] (late-write-command written late-write-seconds))
  ([written seconds]
   ["sh" "-c" (str "/bin/sleep " seconds "; : > '" written "'")]))

(defn ^{:stratum 1} runtime-running-on-host
  "A stand-in runtime CLI; with `launch-delay`, it waits that many seconds
   before starting the command."
  ([dir] (runtime-running-on-host dir nil))
  ([dir launch-delay]
   (executable! (io/file dir "runtime")
                (str "#!/bin/sh\n"
                     (when launch-delay (str "/bin/sleep " launch-delay "\n"))
                     "PATH='" (path-with-setsid dir) "'; export PATH\n"
                     "shift\n"
                     "while [ $# -gt 0 ]; do case \"$1\" in -w|--env-file) shift 2;; -*) shift;; *) break;; esac; done\n"
                     "shift\n"
                     "exec \"$@\"\n"))))

(defn ^{:stratum 1} runtime-with-inspect
  "A stand-in runtime CLI whose `inspect` runs the sh `inspect`, and whose
   `exec` runs as `runtime-running-on-host`."
  [dir inspect]
  (executable! (io/file dir "runtime")
               (str "#!/bin/sh\n"
                    "if [ \"$1\" = inspect ]; then " inspect "; fi\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "shift\n"
                    "while [ $# -gt 0 ]; do case \"$1\" in -w|--env-file) shift 2;; -*) shift;; *) break;; esac; done\n"
                    "shift\n"
                    "exec \"$@\"\n")))

(defn ^{:stratum 1} path-with-bash-as-sh
  "PATH with `dir` first, holding an `sh` that is bash run under that name,
   as `/bin/sh` is on some hosts and images. Run so, bash takes the options
   in an exported SHELLOPTS; `bash --posix` refuses them."
  [dir]
  (let [bash (str/trim (:out (shell/sh "sh" "-c" "command -v bash")))]
    (java.nio.file.Files/createSymbolicLink (.toPath (io/file dir "sh")) (.toPath (io/file bash))
                                            (make-array java.nio.file.attribute.FileAttribute 0))
    (str dir ":" (path-with-setsid dir))))

(defn ^{:stratum 1} kubectl-running-on-host
  "A stand-in `kubectl`; with `launch-delay`, as `runtime-running-on-host`."
  ([dir] (kubectl-running-on-host dir nil))
  ([dir launch-delay]
   (executable! (io/file dir "kubectl")
                (str "#!/bin/sh\n"
                     (when launch-delay (str "/bin/sleep " launch-delay "\n"))
                     "PATH='" (path-with-setsid dir) "'; export PATH\n"
                     "while [ \"$1\" != -- ]; do shift; done; shift\n"
                     "exec \"$@\"\n"))))

(defn ^{:stratum 1} kubectl-with-lookup
  "A stand-in `kubectl` whose `get pods` runs the sh `lookup`, and whose
   `exec` runs as `kubectl-running-on-host`."
  [dir lookup]
  (executable! (io/file dir "kubectl")
               (str "#!/bin/sh\n"
                    "if [ \"$1\" = get ]; then " lookup "; fi\n"
                    "PATH='" (path-with-setsid dir) "'; export PATH\n"
                    "while [ \"$1\" != -- ]; do shift; done; shift\n"
                    "exec \"$@\"\n")))

(defn ^{:stratum 1} exec-in-container-via [cli command]
  (let [runtime (descriptor/make-descriptor {:runtime-kind :podman :executable (str cli)})]
    (oci-ctr/exec-in-container runtime "c" command {:timeout-ms short-deadline-ms} (System/nanoTime))))

(defn ^{:stratum 1} exec-in-pod-via [cli command]
  (kubernetes-exec/exec-in-pod (str cli) "ns" "p" command {:timeout-ms short-deadline-ms}
                               (System/nanoTime)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-fast-command-gets-no-job-notice-test
  (testing "a command that ends at once leaves stderr silent, and no run waits out its deadline"
    (let [reply (supervise-fast-commands {} "true")]
      (is (= 0 (:exit reply)))
      (is (= "" (:err reply)))
      (is (< (:elapsed-ms reply) roomy-deadline-ms)))))

(deftest ^{:stratum 2} a-finished-run-leaves-no-sleep-or-cat-running-test
  (testing "a stop that lands just as the supervisor forks its sleep or cat still stops it"
    (let [dir (temp-dir)]
      (run! (partial pid-recording! dir) ["sleep" "cat"])
      (let [reply (supervise-fast-commands {"PATH" (str dir ":" (System/getenv "PATH"))}
                                           staggered-command)]
        (is (= 0 (:exit reply)))
        (is (< (:elapsed-ms reply) roomy-deadline-ms) "no run waited out its deadline"))
      (doseq [program ["sleep" "cat"]]
        (let [pid-file (io/file dir (str program "-pids"))
              pids (when (.exists pid-file) (map parse-long (str/split-lines (slurp pid-file))))]
          (is (seq pids) (str "some runs started their " program " before the stop"))
          (is (empty? (remove stopped-within-reap-wait? pids))
              (str "no " program " outlived its run")))))))

(deftest ^{:stratum 2} a-command-past-its-deadline-is-stopped-with-its-children-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir short-deadline-ms (term-ignoring-child-command pid-file))]
    (is (= process/timeout-exit-code (:exit reply)))
    (is (= "" (:err reply)) "the shell's notice of the stopped job is dropped")
    (is (< (:elapsed-ms reply) sut/host-grace-ms) "stopped at the deadline, not when the child would end")
    (is (stopped-within-reap-wait? (pid-in pid-file)) "the child that ignores TERM is stopped too")))

(deftest ^{:stratum 2} the-host-closing-stdin-stops-the-command-test
  (testing "the host's deadline stops the command, though the supervisor's own is later"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          reply (run-supervised dir roomy-deadline-ms (term-ignoring-child-command pid-file)
                                {} short-deadline-ms)]
      (is (= process/timeout-exit-code (:exit reply)))
      (is (< (:elapsed-ms reply) sut/host-grace-ms))
      (is (stopped-within-reap-wait? (pid-in pid-file))))))

(deftest ^{:stratum 2} a-launch-past-the-deadline-is-refused-test
  (testing "neither transport starts the CLI once the caller's deadline has passed"
    (let [dir (temp-dir)
          started (io/file dir "started")
          runtime (descriptor/make-descriptor {:runtime-kind :podman
                                               :executable (str (runtime-running-on-host dir))})
          reply (command/run-held! (deadline/after-ms roomy-deadline-ms) (System/nanoTime)
                                   ["touch" (str started)])]
      (is (= :deadline (:reason reply)))
      (is (= process/timeout-exit-code
             (:exit (oci-run/run-runtime-process-until (System/nanoTime) roomy-deadline-ms runtime
                                                       ["exec" "c" "touch" (str started)]))))
      (is (not (.exists started))))))

(deftest ^{:stratum 2} a-sub-second-deadline-is-not-rounded-up-test
  (testing "a command that would write after the deadline but within the second is stopped first"
    (let [dir (temp-dir)
          written (io/file dir "written")
          reply (run-supervised dir sub-second-deadline-ms (late-write-command written))]
      (is (= process/timeout-exit-code (:exit reply)))
      (is (not (.exists written)) "the write after the deadline never happened"))))

(deftest ^{:stratum 2} a-sleep-without-fractions-rounds-up-to-whole-seconds-test
  (testing "where sleep rejects a fraction, the timer sleeps whole seconds instead of firing at once"
    (let [dir (temp-dir)
          written (io/file dir "written")]
      (fraction-rejecting-sleep! dir)
      (let [reply (run-supervised dir sub-second-deadline-ms (late-write-command written)
                                  {"PATH" (str dir ":" (path-with-setsid dir))})]
        (is (= 0 (:exit reply)))
        (is (.exists written) "the command ran to its end within the rounded-up second")))))

(deftest ^{:stratum 2} a-command-that-finishes-keeps-its-status-and-output-test
  (let [reply (run-supervised (temp-dir) roomy-deadline-ms ["sh" "-c" "echo out; echo err >&2; exit 3"])]
    (is (= 3 (:exit reply)))
    (is (= "out\n" (:out reply)))
    (is (= "err\n" (:err reply)) "no notice from the supervisor itself")
    (is (< (:elapsed-ms reply) sut/host-grace-ms) "the supervisor does not hold the call open")))

(deftest ^{:stratum 2} a-command-that-exits-first-takes-its-background-jobs-with-it-test
  (let [dir (temp-dir)
        pid-file (io/file dir "child.pid")
        reply (run-supervised dir roomy-deadline-ms (background-child-command pid-file))]
    (is (= 0 (:exit reply)))
    (is (< (:elapsed-ms reply) sut/host-grace-ms))
    (is (stopped-within-reap-wait? (pid-in pid-file)) "a job left in the command's group does not run on to the deadline")))

(deftest ^{:stratum 2} a-command-keeps-default-int-and-quit-test
  (testing "INT and QUIT still stop the command, so an interrupted run cannot report success"
    (doseq [[signal status] [["INT" 130] ["QUIT" 131]]]
      (is (= status (:exit (run-supervised (temp-dir) roomy-deadline-ms
                                           ["sh" "-c" (str "kill -" signal " $$; exit 0")])))
          signal))))

(deftest ^{:stratum 2} the-environment-does-not-steer-the-supervisor-test
  (testing "given variables named like the supervisor's own, naming a decoy → the deadline holds and the decoy lives"
    ;; The pid passed in is a process this test owns, never 0 or 1: a supervisor
    ;; that took it from the environment signals only the decoy.
    (let [decoy (start-decoy!)
          pid (str (.pid decoy))]
      (try
        (let [reply (run-supervised (temp-dir) short-deadline-ms ["sleep" "5"]
                                    {"e" "x0" "c" pid "t" pid "r" pid "s" "echo"})]
          (is (= process/timeout-exit-code (:exit reply)))
          (is (.isAlive decoy) "no pid from the environment was signalled"))
        (finally (.destroyForcibly decoy))))))

(deftest ^{:stratum 2} the-command-keeps-variables-named-like-the-supervisors-test
  (testing "given the caller sets the names the supervisor uses → the command sees the caller's values"
    (let [names ["d" "D" "s" "c" "t" "r" "e" "p" "k" "v"]
          values (map #(str "caller-" %) names)
          reply (run-supervised (temp-dir) roomy-deadline-ms
                                ["sh" "-c" "echo $d $D $s $c $t $r $e $p $k $v"]
                                (zipmap names values))]
      (is (= 0 (:exit reply)))
      (is (= (str (str/join " " values) "\n") (:out reply))))))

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
                                           {:timeout-ms short-deadline-ms} (System/nanoTime))]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (true? (:timed-out? reply)))
      (is (< (:duration-ms (:data reply)) sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (stopped-within-reap-wait? (pid-in pid-file))))))

(deftest ^{:stratum 2} exec-in-pod-stops-the-command-at-the-deadline-test
  (testing "kubectl exec runs the supervisor, which stops the command in the Pod"
    (let [dir (temp-dir)
          pid-file (io/file dir "child.pid")
          reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host dir)) "ns" "p"
                                             (term-ignoring-child-command pid-file)
                                             {:timeout-ms short-deadline-ms} (System/nanoTime))]
      (is (result/ok? reply))
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (true? (:timed-out? reply)))
      (is (< (:duration-ms (:data reply)) sut/host-grace-ms) "the supervisor, not the host bound, ended it")
      (is (stopped-within-reap-wait? (pid-in pid-file))))))

(deftest ^{:stratum 2} a-commands-own-timeout-code-is-not-a-timeout-test
  (doseq [[adapter reply] [["runtime exec" (oci-ctr/exec-in-container
                                            (descriptor/make-descriptor
                                             {:runtime-kind :podman
                                              :executable (str (runtime-running-on-host (temp-dir)))})
                                            "c" own-timeout-code {:timeout-ms roomy-deadline-ms}
                                            (System/nanoTime))]
                           ["kubectl exec" (kubernetes-exec/exec-in-pod
                                            (str (kubectl-running-on-host (temp-dir))) "ns" "p"
                                            own-timeout-code {:timeout-ms roomy-deadline-ms}
                                            (System/nanoTime))]]]
    (testing (str "given a command that exits 124 before its deadline, through " adapter " → its exit code, no time-out")
      (is (= process/timeout-exit-code (:exit-code (:data reply))))
      (is (nil? (:timed-out? reply))))))

(deftest ^{:stratum 2} a-slow-launch-does-not-extend-the-deadline-test
  (testing "the deadline runs from the call: a CLI slow to start the supervisor gets no extra time"
    (doseq [[adapter stand-in exec-via] [["runtime exec" runtime-running-on-host exec-in-container-via]
                                         ["kubectl exec" kubectl-running-on-host exec-in-pod-via]]]
      (testing adapter
        (let [dir (temp-dir)
              written (io/file dir "written")
              cli (stand-in dir launch-delay-seconds)
              reply (exec-via cli (late-write-command written))]
          (is (= process/timeout-exit-code (:exit-code (:data reply))))
          (is (not (.exists written)) "the write due past the caller's deadline never happened"))))))

(deftest ^{:stratum 2} a-pod-lookup-that-never-answers-ends-at-the-deadline-test
  (testing "given an uncached pod and a kubectl that never lists it → execute! ends at the caller's deadline"
    (let [lookup (str "exec /bin/sleep " outliving-seconds)
          reply (execute-on-uncached-pod (kubectl-with-lookup (temp-dir) lookup)
                                         short-deadline-ms "true")]
      (is (= :pod-timeout (get-in reply [:error :code])) (pr-str reply))
      (is (< (:elapsed-ms reply) sut/host-grace-ms)))))

(deftest ^{:stratum 2} a-credential-lookup-that-never-answers-ends-at-the-deadline-test
  (testing "given a remote credential and a runtime whose inspect never answers → execute! ends at the caller's deadline"
    (let [inspect (str "exec /bin/sleep " outliving-seconds)
          reply (execute-with-credentials (runtime-with-inspect (temp-dir) inspect)
                                          short-deadline-ms "true")]
      (is (= process/timeout-exit-code (get-in reply [:data :exit-code])) (pr-str reply))
      (is (< (:elapsed-ms reply) sut/host-grace-ms)))))

(deftest ^{:stratum 2} a-slow-credential-lookup-comes-out-of-the-command-budget-test
  (testing "given a credential lookup most of the way to the deadline → the command gets only what is left"
    (let [dir (temp-dir)
          written (io/file dir "written")
          inspect (str "/bin/sleep " slow-lookup-seconds "; exit 0")
          reply (execute-with-credentials (runtime-with-inspect dir inspect) lookup-deadline-ms
                                          (late-write-command written after-lookup-write-seconds))]
      (is (= process/timeout-exit-code (get-in reply [:data :exit-code])) (pr-str reply))
      (is (not (.exists written)) "the write due past the caller's deadline never happened"))))

(deftest ^{:stratum 2} exported-shell-options-change-nothing-test
  (testing "given sh is bash and the caller exports SHELLOPTS → statuses and the deadline hold"
    (let [dir (temp-dir)
          env {"PATH" (path-with-bash-as-sh dir) "SHELLOPTS" caller-shell-options}]
      (is (= 0 (:exit (run-supervised dir roomy-deadline-ms ["true"] env))))
      (is (= 3 (:exit (run-supervised dir roomy-deadline-ms ["sh" "-c" "exit 3"] env))))
      (is (= process/timeout-exit-code
             (:exit (run-supervised dir short-deadline-ms ["sleep" (str outliving-seconds)] env)))))))

(deftest ^{:stratum 2} a-slow-pod-lookup-comes-out-of-the-command-budget-test
  (testing "given an uncached pod found most of the way to the deadline → the command gets only what is left"
    (let [dir (temp-dir)
          written (io/file dir "written")
          lookup (str "/bin/sleep " slow-lookup-seconds "; echo p; exit 0")
          reply (execute-on-uncached-pod (kubectl-with-lookup dir lookup) lookup-deadline-ms
                                         (late-write-command written after-lookup-write-seconds))]
      (is (= process/timeout-exit-code (:exit-code (:data reply))) (pr-str reply))
      (is (not (.exists written)) "the write due past the caller's deadline never happened"))))

(deftest ^{:stratum 2} exec-in-pod-caps-output-test
  (testing "output past the capture limit stops kubectl and says why"
    (let [overflow-bytes (+ subprocess/max-captured-bytes overflow-extra-bytes)
          reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host (temp-dir))) "ns" "p"
                                             (str "head -c " overflow-bytes " /dev/zero")
                                             {:timeout-ms roomy-deadline-ms} (System/nanoTime))]
      (is (result/ok? reply))
      (is (= process/output-limit-exit-code (:exit-code (:data reply))))
      (is (str/includes? (:stderr (:data reply)) "capture limit")))))

(deftest ^{:stratum 2} exec-in-pod-without-a-deadline-keeps-the-result-test
  (let [reply (kubernetes-exec/exec-in-pod (str (kubectl-running-on-host (temp-dir))) "ns" "p"
                                           "echo out; echo err >&2; exit 3" {} (System/nanoTime))]
    (is (= {:exit-code 3 :stdout "out\n" :stderr "err\n"}
           (select-keys (:data reply) [:exit-code :stdout :stderr])))))

(deftest ^{:stratum 2} exec-in-pod-runs-in-the-callers-workdir-test
  (let [dir     (temp-dir)
        cli     (str (kubectl-running-on-host dir))
        workdir (doto (io/file dir "checkout") .mkdirs)
        marker  (io/file dir "ran")
        ;; Long enough not to end a command that starts under load.
        deadline-ms 30000]
    (doseq [[label opts] [["a deadline" {:timeout-ms deadline-ms}] ["no deadline" {}]]]
      (testing (str "given a workdir and " label " → the command runs in it")
        (let [reply (kubernetes-exec/exec-in-pod cli "ns" "p" "pwd -P" (assoc opts :workdir (str workdir))
                                                 (System/nanoTime))]
          (is (= {:exit-code 0 :stdout (str (.getCanonicalPath workdir) "\n")}
                 (select-keys (:data reply) [:exit-code :stdout]))))))
    (testing "given a missing workdir → exit 1, and the command does not run"
      (let [reply (kubernetes-exec/exec-in-pod cli "ns" "p" (str "touch '" marker "'")
                                               {:timeout-ms deadline-ms :workdir (str (io/file dir "missing"))}
                                               (System/nanoTime))]
        (is (= 1 (:exit-code (:data reply))))
        (is (not (.exists marker)))))))

(comment
  (run-supervised (temp-dir) short-deadline-ms ["sleep" "5"]))
