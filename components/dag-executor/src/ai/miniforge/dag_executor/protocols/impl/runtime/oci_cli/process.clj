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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
  "Runtime CLI invocation for the OCI-CLI executor: the command line for a
   descriptor, timed runs of it, and the default timeouts."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-input :as input]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-stop-timeout
  "Minimum graceful-stop timeout (seconds). Also the floor for the timeout
   computed from an execution plan's :time-limit-ms — `--stop-timeout`
   never goes below this."
  5)

(def ^{:stratum 0} default-exec-timeout-ms
  "Ceiling on a single `docker exec` invocation (`execute!`). Five minutes
   covers long-running agent commands while still bounding a hung pty or
   container-namespace teardown. Companion follow-up to the 2026-05-16
   dogfood fix: `acquire-environment!` was bounded by PR #895;
   `execute!`, `release-environment!`, `copy-to!`, and `copy-from!`
   are bounded here."
  300000)

(def ^{:stratum 0} default-copy-timeout-ms
  "Ceiling on a `docker exec`-based file-copy operation (`copy-to!` /
   `copy-from!`). Two minutes accommodates large workspace transfers
   while preventing an indefinite hang if Docker stalls mid-pipe."
  120000)

(def ^{:stratum 0} default-release-timeout-ms
  "Ceiling on container stop + remove during `release-environment!`.
   Two minutes bounds the stop/rm sequence that can hang on pty orphans
   or container-namespace teardown."
  120000)

;; ============================================================================
;; Helper Functions
;; ============================================================================
(defn ^{:stratum 0} runtime-cmd
  "Build a runtime CLI invocation vector for the given descriptor."
  [descriptor & args]
  (apply vector (descriptor/executable descriptor) args))

(defn ^{:stratum 0} shell-quote
  "Single-quote a shell argument."
  [s]
  (str "'" (str/replace s "'" "'\"'\"'") "'"))

(defn ^{:stratum 0} stopping-drains
  "Drains for `process`'s stdout and stderr. A stream that passes the
   capture limit stops the runtime CLI's process tree, since output cut
   short is not a result a runtime call can return. A command it runs
   inside a container is not in that tree: it runs on until its deadline
   there (`env-deadline/supervised-argv`), or until the container is
   released when it has none."
  [^Process process]
  (let [opts {:on-overflow (partial runtime-process/destroy-process-tree! process)}]
    [(runtime-process/drain-stream (.getInputStream process) opts)
     (runtime-process/drain-stream (.getErrorStream process) opts)]))

(defn ^{:stratum 0} polling-drains
  "Drains for a strict call's `process` (`run-runtime-timed`). They never
   wait inside a read, and `cancel-poll!` ends them without closing a
   stream, so a descendant that keeps a pipe full after the CLI exits,
   while the JDK holds the stream, cannot hold the call past its
   deadline. A stream that passes the capture limit forces STOP, the
   call's one strict stop, not `destroy-process-tree!`."
  [^Process process stop]
  (let [exited? #(not (.isAlive process))
        opts    {:on-overflow #(force stop)}]
    [(runtime-process/drain-until-exit (.getInputStream process) exited? opts)
     (runtime-process/drain-until-exit (.getErrorStream process) exited? opts)]))

(defn ^{:stratum 0} exited-text-result
  "Result of a runtime call whose process has exited. A process stopped for
   passing the capture limit is a failure, and its cut output is dropped."
  [^Process process [stdout stderr :as drains]]
  (if-let [cut (first (filter runtime-process/overflowed? drains))]
    (let [err (messages/t :oci/output-limit {:bytes (runtime-process/capture-limit cut)})]
      {:exit runtime-process/output-limit-exit-code
       :out  ""
       :err  err})
    {:exit (.exitValue process)
     :out  (runtime-process/drained-text stdout)
     :err  (runtime-process/drained-text stderr)}))

(defn ^{:stratum 0} exited-bytes-result
  "`exited-text-result` with the raw bytes of each stream as well."
  [^Process process [stdout stderr :as drains]]
  (if-let [cut (first (filter runtime-process/overflowed? drains))]
    (let [err (messages/t :oci/output-limit {:bytes (runtime-process/capture-limit cut)})]
      {:exit      runtime-process/output-limit-exit-code
       :out       ""
       :out-bytes (byte-array 0)
       :err       err
       :err-bytes (byte-array 0)})
    (let [stdout-bytes (runtime-process/drained-bytes stdout)
          stderr-bytes (runtime-process/drained-bytes stderr)]
      {:exit      (.exitValue process)
       :out-bytes stdout-bytes
       :err-bytes stderr-bytes
       :out       (String. ^bytes stdout-bytes "UTF-8")
       :err       (String. ^bytes stderr-bytes "UTF-8")})))

(defn ^{:stratum 0} await-output!
  "After a runtime process exits: wait for its `drain-stream` handles to
   finish, until `deadline-ns` when one is given (`settle-drains!`, which
   stops any still open then), else to end-of-stream. True when every
   drain finished, so the output is whole. With a strict call's CANCEL!
   (`run-runtime-timed`), the reads end at the deadline, with no least
   wait after the exit, and CANCEL! stops them."
  ([drains deadline-ns] (await-output! drains deadline-ns nil))
  ([drains deadline-ns cancel!]
   (cond
     (nil? deadline-ns) (do (doseq [{f :future} drains] @f)
                            true)
     cancel!            (runtime-process/settle-drains! drains deadline-ns 0 cancel!)
     :else              (runtime-process/settle-drains! drains deadline-ns))))

(defn ^{:stratum 0} start-stdin!
  "Write `stdin-bytes` to `process` and close its stdin, or hold it open
   until `close-stdin-at`. Nil, leaving stdin alone, without either."
  [^Process process stdin-bytes close-stdin-at]
  (cond
    stdin-bytes    (let [s (.getOutputStream process)]
                     (future
                       (try
                         (.write s ^bytes stdin-bytes)
                         (finally (.close s)))))
    close-stdin-at (input/hold! process close-stdin-at)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} exec-deadline
  "Where the deadline of an exec that began at `started` falls
   (System/nanoTime units): `(:timeout-ms opts)`, else
   `default-exec-timeout-ms`, after it. nil when that sets none."
  [started opts]
  (env-deadline/call-deadline started (get opts :timeout-ms default-exec-timeout-ms)))

(defn ^{:stratum 1} run-runtime-timed
  "Execute a runtime CLI command with an optional deadline over the whole
   call: the process's exit and the reads of its stdout and stderr.

   When `timeout-ms` is nil or <= 0 the call is unbounded (identical to the
   pre-fix behaviour). On timeout the process tree is destroyed forcibly and
   {:exit 124 :out \"\" :err <message>} is returned; callers that check
   `(zero? :exit)` surface this as a command failure without special-casing.
   The deadline covers reading stdout and stderr to end-of-stream as well
   (`await-output!`): a child the CLI left holding either open cannot hold
   the call past it, and the call times out rather than return output that
   may be incomplete (`image-env` reads the image's ENV from it).

   BOUND is `timeout-ms`, or {:timeout-ms n :strict? true} for a timed
   call that must end at its deadline. Its reads stop at the deadline, not
   up to `graceful-shutdown-ms` past an exit near it, and the wait after
   SIGTERM is what is left, but at least the bound's :term-grace-ms (0
   when not given; `destroy-process-tree-by!`), so one stopped at the
   deadline is sent SIGKILL after that. Its drains are `polling-drains`,
   which a pipe the JDK holds cannot hold, and a stream past the capture
   limit gets that same stop. Worktree provisioning
   uses it, since it holds the worktree lock (`worktree/deadline`)."
  [bound descriptor & args]
  (try
    (let [{:keys [timeout-ms strict? term-grace-ms] :or {term-grace-ms 0}} (if (map? bound) bound {:timeout-ms bound})
          pb       (ProcessBuilder. (into-array String (apply runtime-cmd descriptor args)))
          timed?   (and timeout-ms (pos? timeout-ms))
          deadline (when timed? (+ (System/nanoTime) (* timeout-ms 1000000)))
          strict-call? (boolean (and strict? deadline))
          process  (.start pb)
          ;; One stop, shared with an overflowing drain, which starts it.
          stop     (delay (if strict-call?
                            (runtime-process/destroy-process-tree-by! deadline term-grace-ms process)
                            (runtime-process/destroy-process-tree! process)))
          drains   (if strict-call? (polling-drains process stop) (stopping-drains process))
          cancel!  (if strict-call? runtime-process/cancel-poll! runtime-process/cancel-drain!)]
      (try
        (let [completed? (and (if timed?
                                (.waitFor process timeout-ms java.util.concurrent.TimeUnit/MILLISECONDS)
                                (do (.waitFor process) true))
                              (await-output! drains deadline (when strict-call? cancel!)))]
          (if-not completed?
            (do
              (force stop)
              (run! cancel! drains)
              (binding [*out* *err*]
                (println (messages/t :oci/command-timeout-log {:ms timeout-ms})))
              {:exit 124
               :out  ""
               :err  (messages/t :oci/command-timeout {:ms timeout-ms})})
            (exited-text-result process drains)))
        (catch InterruptedException e
          (force stop)
          (run! cancel! drains)
          (.interrupt (Thread/currentThread))
          {:exit 130 :err (or (ex-message e) (messages/t :oci/command-interrupted)) :out ""})))
    (catch Exception e
      {:exit 1 :err (.getMessage e) :out ""})))

(defn ^{:stratum 1} run-runtime-process-timed
  "Execute a runtime CLI command with optional stdin bytes and an optional
   deadline over the whole call, as `run-runtime-timed` does.

   When `timeout-ms` is nil or <= 0 the call is unbounded. On timeout,
   including output still open at the deadline, the process tree is
   destroyed forcibly and a result with :exit 124 is returned so callers
   that check `(zero? :exit)` surface it as a command failure. With
   `close-stdin-at` (System/nanoTime units) and no `stdin-bytes`, the
   CLI's stdin stays open, nothing written, until then."
  [timeout-ms descriptor args & {:keys [stdin-bytes close-stdin-at]}]
  (try
    (let [pb       (ProcessBuilder. (into-array String (apply runtime-cmd descriptor args)))
          timed?   (and timeout-ms (pos? timeout-ms))
          deadline (when timed? (+ (System/nanoTime) (* timeout-ms 1000000)))
          process  (.start pb)
          drains   (stopping-drains process)
          stdin-fut (start-stdin! process stdin-bytes close-stdin-at)]
      (try
        (let [completed? (and (if timed?
                                (.waitFor process timeout-ms java.util.concurrent.TimeUnit/MILLISECONDS)
                                (do (.waitFor process) true))
                              (await-output! drains deadline))]
          (if-not completed?
            (do
              (runtime-process/destroy-process-tree! process)
              (run! runtime-process/cancel-drain! drains)
              (binding [*out* *err*]
                (println (messages/t :oci/command-timeout-log {:ms timeout-ms})))
              {:exit      124
               :out       ""
               :out-bytes (byte-array 0)
               :err       (messages/t :oci/command-timeout {:ms timeout-ms})
               :err-bytes (byte-array 0)})
            (exited-bytes-result process drains)))
        (catch InterruptedException e
          (runtime-process/destroy-process-tree! process)
          (run! runtime-process/cancel-drain! drains)
          (.interrupt (Thread/currentThread))
          {:exit      130
           :err       (or (ex-message e) (messages/t :oci/command-interrupted))
           :out       ""
           :out-bytes (byte-array 0)
           :err-bytes (byte-array 0)})
        (finally (when stdin-fut (future-cancel stdin-fut)))))
    (catch Exception e
      {:exit 1 :err (.getMessage e) :out "" :out-bytes (byte-array 0) :err-bytes (byte-array 0)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-runtime
  "Execute a runtime CLI command and return the result.
   Internal callers that need a bounded deadline use `run-runtime-timed`
   directly; this public entry point preserves the unbounded signature
   for backward-compatibility with call sites already covered by an outer
   `with-acquisition-timeout` guard."
  [descriptor & args]
  (apply run-runtime-timed nil descriptor args))

(defn ^{:stratum 2} run-runtime-process
  "Execute a runtime CLI command with optional stdin bytes.
   Internal callers that need a bounded deadline use `run-runtime-process-timed`
   directly; this public entry point is unbounded for backward-compatibility."
  [descriptor args & {:keys [stdin-bytes]}]
  (run-runtime-process-timed nil descriptor args :stdin-bytes stdin-bytes))

(defn ^{:stratum 2} run-runtime-process-until
  "`run-runtime-process-timed` for a call whose deadline is `close-at`
   (System/nanoTime units; nil for none). The CLI's stdin closes then. Past
   it, the CLI is not started, and the result is a timeout's."
  [close-at timeout-ms descriptor args]
  (if (and close-at (deadline/expired? close-at))
    {:exit      124
     :out       ""
     :out-bytes (byte-array 0)
     :err       (messages/t :oci/command-timeout {:ms timeout-ms})
     :err-bytes (byte-array 0)}
    (run-runtime-process-timed timeout-ms descriptor args :close-stdin-at close-at)))
