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
(ns ai.miniforge.llm.protocols.impl.llm-client.capsule-exec
  "Exec functions that run the agent CLI in a task capsule instead of on
   the host (N11 §6.1, §6.2). `capsule-exec-fn` runs a buffered call
   through the executor's `execute!`. `capsule-stream-exec-fn` runs a
   streaming one: the host runs only the executor's exec argv (`podman
   exec`, `kubectl exec`) and reads its output. Either way the CLI runs in
   the capsule's checkout, and a prompt it reads on stdin goes into the
   capsule as a file first: the in-capsule supervisor gives the command an
   empty stdin, and the host process's stdin is the supervisor's deadline
   channel.

   The executor and its functions come in a `capsule` map, so this
   component does not depend on the executor's:
   {:executor e :env-id id :workdir path
    :execute!  (fn [executor env-id command opts]) -> result
    :copy-to!  (fn [executor env-id local-path remote-path]) -> result
    :exec-argv (fn [executor env-id command opts]) -> result with {:argv}}
   Results are {:ok? true :data ...} or {:ok? false :error {:message ...}}."
  (:require
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.stream-exec :as stream-exec]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-in-workdir
  "POSIX sh, run as `sh -c <script> sh <workdir> <argv>`: the argv in the
   workdir."
  "cd \"$1\" || exit 1; shift; exec \"$@\"")

(def ^{:stratum 0} run-in-workdir-reading
  "POSIX sh, run as `sh -c <script> sh <workdir> <prompt-file> <argv>`: the
   argv in the workdir, with the prompt file as its stdin. The file is
   removed once it is open, so no prompt stays in the capsule."
  "cd \"$1\" || exit 1; p=$2; shift 2; { rm -f \"$p\"; exec \"$@\"; } < \"$p\"")

(def ^{:stratum 0} capsule-meta
  "The metadata `completion/capsule-exec?` reads."
  {::completion/capsule-exec? true})

(defn ^{:stratum 0} failure
  "A failed exec result with catalog message `message-key`: nothing ran."
  [message-key params]
  {:out "" :err (msg/t message-key params) :exit 1})

(defn ^{:stratum 0} prompt-path
  "A capsule path for the prompt `stdin`, or nil when there is none."
  [stdin]
  (when (some? stdin)
    (str "/tmp/miniforge-prompt-" (random-uuid) ".txt")))

(defn ^{:stratum 0} stream-deadline-ms
  "The most total time the host stream gives a call: its progress
   monitor's, else the default. The capsule's supervisor ends the CLI at
   this deadline even if the host process is never stopped, so a monitor
   that holds a nil :max-total-ms gets the default too: `or`, not a get
   default."
  [progress-monitor]
  (or (some-> progress-monitor deref :max-total-ms) (stream-exec/default-max-total-ms)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} capsule-command
  "The command that runs `cmd` in `workdir`, reading `prompt-path` on stdin
   when one is given."
  [workdir prompt-path cmd]
  (if prompt-path
    (into ["sh" "-c" run-in-workdir-reading "sh" workdir prompt-path] cmd)
    (into ["sh" "-c" run-in-workdir "sh" workdir] cmd)))

(defn ^{:stratum 1} copy-prompt!
  "Copy `stdin` to `path` in the capsule through a host file only this user
   can read, removed afterwards. nil when it was copied (or there is no
   path), else the failed exec result."
  [{:keys [executor env-id copy-to!]} stdin path]
  (when path
    (let [local (Files/createTempFile "miniforge-prompt-" ".txt" (make-array FileAttribute 0))]
      (try+
        (spit (.toFile local) stdin)
        (let [copied (copy-to! executor env-id (str local) path)]
          (when-not (:ok? copied)
            (failure :capsule/prompt-copy-failed {:reason (get-in copied [:error :message] (pr-str copied))})))
        (finally
          (Files/deleteIfExists local))))))

(defn ^{:stratum 1} env-refusal
  "The failed result for a call whose opts carry `env` entries, or nil. An
   OpenCode call's inline config holds its permissions and can hold the
   operator's provider keys; the executors have no secret-safe way to pass
   it, and running without it would drop the call's permissions."
  [env]
  (when (seq env)
    (failure :capsule/env-refused {:names (vec (sort (keys env)))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} capsule-exec-fn
  "An exec function that runs each buffered CLI call in the `capsule` (see
   the namespace doc) through its `execute!`, in its `:workdir`, with the
   call's `:stdin` delivered as a prompt file. Its metadata marks it as a
   capsule exec function (`completion/capsule-exec?`): a file this process
   writes need not exist in the capsule, so a caller must not hand the CLI
   a path to one."
  [{:keys [executor env-id workdir execute!] :as capsule}]
  (with-meta
   (fn capsule-exec
     ([cmd] (capsule-exec cmd {}))
     ([cmd {:keys [env stdin]}]
      (let [path (prompt-path stdin)]
        (or (env-refusal env)
            (copy-prompt! capsule stdin path)
            (let [result (execute! executor env-id (capsule-command workdir path cmd) {})]
              (if (:ok? result)
                {:out (get-in result [:data :stdout] "")
                 :err (get-in result [:data :stderr] "")
                 :exit (get-in result [:data :exit-code] 0)}
                (failure :capsule/exec-failed {:reason (get-in result [:error :message] (pr-str result))})))))))
   capsule-meta))

(defn ^{:stratum 2} capsule-stream-exec-fn
  "A stream exec function that runs each streaming CLI call in the
   `capsule` (see the namespace doc). The host runs the executor's exec
   argv for the call through `stream-exec/stream-exec-fn`, which keeps its
   progress monitor, timeouts and process-tree kill, with no host working
   directory (the call's `:workdir` is a capsule path) and with its stdin
   held open: the in-capsule supervisor stops the CLI when that stdin
   closes, as it does when the host process is killed, and at the stream's
   most total time (`stream-deadline-ms`). The call's `:stdin` goes in as a prompt file. Marked
   as a capsule exec function, as `capsule-exec-fn` is."
  [{:keys [executor env-id workdir exec-argv] :as capsule}]
  (with-meta
   (fn capsule-stream
     ([cmd on-line] (capsule-stream cmd on-line {}))
     ([cmd on-line {:keys [env stdin progress-monitor] :as opts}]
      (let [path (prompt-path stdin)
            argv (when-not (seq env)
                   (exec-argv executor env-id (capsule-command workdir path cmd)
                              {:timeout-ms (stream-deadline-ms progress-monitor)}))]
        (or (env-refusal env)
            (when-not (:ok? argv)
              (failure :capsule/exec-argv-failed {:reason (get-in argv [:error :message] (pr-str argv))}))
            (copy-prompt! capsule stdin path)
            (stream-exec/stream-exec-fn (get-in argv [:data :argv]) on-line
                                        (-> opts
                                            (dissoc :workdir :stdin :env)
                                            (assoc :hold-stdin? true)))))))
   capsule-meta))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (capsule-command "/workspace" "/tmp/miniforge-prompt-1.txt" ["codex" "exec" "-"])
  :leave-this-here)
