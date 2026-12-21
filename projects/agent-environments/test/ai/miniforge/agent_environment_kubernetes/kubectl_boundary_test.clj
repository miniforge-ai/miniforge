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
(ns ai.miniforge.agent-environment-kubernetes.kubectl-boundary-test
  "The kubectl boundary against real processes standing in for kubectl:
   the argument vector, stdin, a binary that cannot start, the deadline,
   the output limit, an interrupted caller, and a stand-in that ignores
   SIGTERM. No cluster is involved."
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.kubectl :as kubectl]
   [ai.miniforge.agent-environment-kubernetes.boundary.process :as process]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context "kind-boundary-test")

(def ^{:stratum 0} kubeconfig "/nonexistent/kubeconfig")

(def ^{:stratum 0} server "https://pinned.cluster.example:6443")

(def ^{:stratum 0} generous-deadline-ms
  "Long enough for `echo` or `cat` to start and exit on a loaded CI runner."
  10000)

(def ^{:stratum 0} short-deadline-ms
  "A deadline every sleeping stand-in is certain to outlive."
  300)

(def ^{:stratum 0} small-output-bytes
  "An output limit `yes` passes at once."
  4096)

(def ^{:stratum 0} ample-output-bytes
  "An output limit no well-behaved stand-in comes near."
  1048576)

(def ^{:stratum 0} stdin-echo
  "A stand-in that ignores its arguments and copies stdin to stdout."
  "cat")

(def ^{:stratum 0} test-grace-ms
  "SIGTERM grace for the stand-ins: longer than `short-deadline-ms`, so a
   stop still running at the deadline is exercised."
  1000)

(def ^{:stratum 0} overflow-deadline-ms
  "Long enough for a stand-in to start and pass the output limit on a busy
   runner, shorter than `overflow-grace-ms`."
  1500)

(def ^{:stratum 0} overflow-grace-ms
  "A SIGTERM grace that outlasts `overflow-deadline-ms`, so the stop the
   overflow starts is still running at the deadline."
  3000)

(def ^{:stratum 0} stubborn-writer
  "A stand-in that ignores SIGTERM and prints without end."
  "trap '' TERM\nexec yes")

(def ^{:stratum 0} endless-writer
  "A stand-in that ignores its arguments and prints without end. GNU `yes`
   itself would reject kubectl's `--context` and exit."
  "exec yes")

(def ^{:stratum 0} unread-stdin
  "Far more than a pipe buffer: the feeder blocks on a stand-in that never reads."
  (apply str (repeat (* 4 1024 1024) "x")))

(def ^{:stratum 0} hang-ms
  "Past the deadline and both stop grace periods: a call still running then has hung."
  15000)

(defn- ^{:stratum 0} stand-in
  "An executable shell script running `body`, deleted when the JVM exits."
  [body]
  (let [file (.toFile (Files/createTempFile "kubectl-stand-in" ".sh" (make-array FileAttribute 0)))]
    (spit file (str "#!/bin/sh\n" body "\n"))
    (.setExecutable file true)
    (.deleteOnExit file)
    (.getPath file)))

(defn- ^{:stratum 0} pid-file []
  (.toFile (Files/createTempFile "kubectl-stand-in" ".pid" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} recording
  "A stand-in body that records its pid in `file`, then runs `then`."
  [file then]
  (str "echo $$ > " (.getPath ^java.io.File file) "\n" then))

(defn- ^{:stratum 0} alive?
  "True while the pid recorded in `file` names a live process."
  [file]
  (let [recorded (some-> (slurp file) str/trim not-empty parse-long)]
    (boolean (and recorded (.isPresent (.filter (ProcessHandle/of recorded)
                                                (reify java.util.function.Predicate
                                                  (test [_ handle] (.isAlive ^ProcessHandle handle)))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settings
  "Boundary settings with `binary` standing in for kubectl."
  [binary deadline-ms]
  {:kubernetes/kubectl binary
   :kubernetes/context context
   :kubernetes/command-timeout-ms deadline-ms
   :kubernetes/max-output-bytes ample-output-bytes
   :kubernetes/stop-grace-ms test-grace-ms})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-call-names-the-configured-context
  (testing "given no kubeconfig → --context, then the call's arguments"
    (let [result (kubectl/run (settings "echo" generous-deadline-ms) ["get" "namespace"] nil)]
      (is (= 0 (:kubectl/exit result)))
      (is (= (str "--context " context " get namespace") (str/trim (:kubectl/out result))))))
  (testing "given a kubeconfig → --kubeconfig before --context"
    (let [result (kubectl/run (assoc (settings "echo" generous-deadline-ms) :kubernetes/kubeconfig kubeconfig) ["version"] nil)]
      (is (= (str "--kubeconfig " kubeconfig " --context " context " version") (str/trim (:kubectl/out result))))))
  (testing "given a pinned API server → --server after --context"
    (let [result (kubectl/run (assoc (settings "echo" generous-deadline-ms) :kubernetes/server server) ["version"] nil)]
      (is (= (str "--context " context " --server " server " version") (str/trim (:kubectl/out result))))))
  (testing "given a forwarded server → pin its certificate hostname along with the address"
    (let [forwarded "https://127.0.0.1:9443"
          tls-name "sandbox.example.invalid"
          pinned (assoc (settings "echo" generous-deadline-ms)
                        :kubernetes/server forwarded :kubernetes/tls-server-name tls-name)
          result (kubectl/run pinned ["version"] nil)]
      (is (= (str "--context " context " --server " forwarded " --tls-server-name " tls-name " version")
             (str/trim (:kubectl/out result)))))))

(deftest ^{:stratum 2} test-stdin-reaches-the-process
  (let [result (kubectl/run (settings (stand-in stdin-echo) generous-deadline-ms) ["apply" "-f" "-"] "manifest body")]
    (is (= "manifest body" (:kubectl/out result)))))

(deftest ^{:stratum 2} test-a-binary-that-cannot-start-is-unavailable
  (let [result (kubectl/run (settings "/nonexistent/kubectl" generous-deadline-ms) ["get" "namespace"] nil)]
    (is (anomaly/anomaly? result))
    (is (= :unavailable (:anomaly/type result)))
    (is (= :anomalies.agent-environment-kubernetes/kubectl-unavailable (anomaly/subtype result)))))

(deftest ^{:stratum 2} test-a-call-past-its-deadline-times-out-and-is-stopped
  (let [pids (pid-file)
        result (kubectl/run (settings (stand-in (recording pids "exec sleep 30")) short-deadline-ms) ["get" "namespace"] nil)]
    (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout (anomaly/subtype result)))
    (is (not (alive? pids)))))

(deftest ^{:stratum 2} test-a-stand-in-ignoring-sigterm-is-killed-at-its-deadline
  (let [pids (pid-file)
        result (kubectl/run (settings (stand-in (recording pids "trap '' TERM\nsleep 30")) short-deadline-ms) ["get" "namespace"] nil)]
    (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout (anomaly/subtype result)))
    (is (not (alive? pids)))))

(deftest ^{:stratum 2} test-output-past-the-limit-stops-the-call
  (let [result (kubectl/run (assoc (settings (stand-in endless-writer) generous-deadline-ms) :kubernetes/max-output-bytes small-output-bytes)
                            ["get" "namespace"] nil)]
    (is (= :anomalies.agent-environment-kubernetes/output-limit-exceeded (anomaly/subtype result)))
    (is (= :exhausted (:anomaly/type result)))))

(deftest ^{:stratum 2} test-an-interrupted-caller-stops-the-call-and-keeps-its-interrupt
  (let [pids (pid-file)
        _ (.interrupt (Thread/currentThread))
        result (kubectl/run (settings (stand-in (recording pids "exec sleep 30")) generous-deadline-ms) ["get" "namespace"] nil)
        still-interrupted? (Thread/interrupted)]
    (is (= :anomalies.agent-environment-kubernetes/kubectl-interrupted (anomaly/subtype result)))
    (is (true? still-interrupted?))
    (is (not (alive? pids)))))

(deftest ^{:stratum 2} test-unread-stdin-never-holds-up-a-timed-out-call
  (let [pids (pid-file)
        call (future (kubectl/run (settings (stand-in (recording pids "trap '' TERM\nexec sleep 30")) short-deadline-ms)
                                  ["apply" "-f" "-"] unread-stdin))
        result (deref call hang-ms ::hung)]
    (testing "given 4 MiB of stdin to a stand-in that ignores SIGTERM and never reads → timed out and killed, no hang"
      (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout (anomaly/subtype result)))
      (is (not (alive? pids))))))

(deftest ^{:stratum 2} test-an-overflow-is-reported-even-when-its-stop-outlasts-the-deadline
  (let [limits {:kubernetes/max-output-bytes small-output-bytes :kubernetes/stop-grace-ms overflow-grace-ms}
        result (kubectl/run (merge (settings (stand-in stubborn-writer) overflow-deadline-ms) limits) ["get" "namespace"] nil)]
    (testing "given output past the limit from a stand-in ignoring SIGTERM, under a deadline shorter than its stop → output-limit-exceeded"
      (is (= :anomalies.agent-environment-kubernetes/output-limit-exceeded (anomaly/subtype result))))))

(deftest ^{:stratum 2} test-a-call-gets-only-what-is-left-of-its-operations-deadline
  (testing "given the operation's deadline already passed → refused, and kubectl never starts"
    (let [pids (pid-file)
          passed (assoc (settings (stand-in (recording pids "true")) generous-deadline-ms) :kubernetes/deadline-nanos (kubectl/deadline-in 0))
          result (kubectl/run passed ["get" "namespace"] nil)]
      (is (= :anomalies.agent-environment-kubernetes/operation-deadline-passed (anomaly/subtype result)))
      (is (str/blank? (slurp pids)))))
  (testing "given a deadline nearer than the call's timeout → the call is stopped at the deadline, well before its timeout"
    (let [pids (pid-file)
          near (assoc (settings (stand-in (recording pids "exec sleep 30")) generous-deadline-ms) :kubernetes/deadline-nanos (kubectl/deadline-in short-deadline-ms))
          started (System/nanoTime)
          result (kubectl/run near ["get" "namespace"] nil)
          elapsed-ms (quot (- (System/nanoTime) started) process/nanos-per-ms)]
      (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout (anomaly/subtype result)))
      (is (< elapsed-ms (quot generous-deadline-ms 2)) (str "ended after " elapsed-ms " ms"))
      (is (not (alive? pids))))))
