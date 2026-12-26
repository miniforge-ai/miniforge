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
  "Exec functions that run the agent CLI in a task capsule, not on the host
   (N11 §6.1, §6.2): a buffered call through the executor's `execute!`, a
   streaming one by running only the executor's exec argv (`podman exec`,
   `kubectl exec`) on the host. The CLI runs in the capsule's checkout, with
   HOME a new empty directory for each call, so config one call's agent
   writes to HOME (`~/.codex/config.toml`, `~/.claude.json`,
   `~/.cursor/cli-config.json`) is not the next CLI's. A prompt on stdin
   goes in as a file: the in-capsule supervisor gives the command an empty
   stdin. The opts' `:capsule-session` ({:id :files}, the system prompt
   file) is written as the capsule's session files, read-only to the agent,
   before the call, and removed after it. A call refused or failed before
   its CLI could start is marked `:not-started?`, so the usage ledger does
   not count it. The executor comes in a `capsule`
   map, so this component does not depend on the executor's:
   {:executor e :env-id id :workdir path
    :execute!  (fn [executor env-id command opts]) -> result
    :copy-to!  (fn [executor env-id local-path remote-path]) -> result
    :exec-argv (fn [executor env-id command opts]) -> result with {:argv}
    :write-session-files!  (fn [executor env-id session-id files]) -> result with {:dir}
    :remove-session-files! (fn [executor env-id session-id]) -> result
    :session-dir (fn [session-id]) -> the session's directory in the capsule}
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
   workdir, its HOME a new empty directory under /tmp, removed when the argv
   exits. Its exit status is the argv's, taken in an `if`, so an exported
   errexit does not skip the removal. A run the supervisor stops (its
   process group is killed) leaves the directory, until the capsule goes."
  (str "h=$(mktemp -d /tmp/miniforge-home.XXXXXX) || exit 1; "
       "cd \"$1\" || { rm -rf \"$h\"; exit 1; }; shift; "
       "if HOME=$h \"$@\"; then s=0; else s=$?; fi; rm -rf \"$h\"; exit $s"))

(def ^{:stratum 0} run-in-workdir-reading
  "POSIX sh, run as `sh -c <script> sh <workdir> <prompt-file> <argv>`: as
   `run-in-workdir`, with the prompt file as the argv's stdin. The file is
   removed once it is open, or when the argv does not run. The redirection
   is in a subshell: one that fails ends only the subshell, so HOME is
   still removed."
  (str "p=$2; h=$(mktemp -d /tmp/miniforge-home.XXXXXX) || { rm -f \"$p\"; exit 1; }; "
       "cd \"$1\" || { rm -rf \"$p\" \"$h\"; exit 1; }; shift 2; "
       "if ( { rm -f \"$p\"; HOME=$h exec \"$@\"; } < \"$p\" ); then s=0; else s=$?; fi; "
       "rm -rf \"$p\" \"$h\"; exit $s"))

(defn ^{:stratum 0} capsule-meta
  "The metadata `completion/capsule-exec?` and `completion/capsule-session-dir`
   read for `capsule`'s exec functions."
  [capsule]
  {::completion/capsule-exec? true ::completion/session-dir (:session-dir capsule)})

(defn ^{:stratum 0} failure
  "A failed exec result with catalog message `message-key`, for a call
   whose CLI may have run: the executor's run failed or gave no exit code."
  [message-key params]
  {:out "" :err (msg/t message-key params) :exit 1})

(defn ^{:stratum 0} not-started
  "A failed exec result with catalog message `message-key`, for a call
   whose CLI never started, marked `:not-started?`: it spent nothing."
  [message-key params]
  {:out "" :err (msg/t message-key params) :exit 1 :not-started? true})

(defn ^{:stratum 0} prompt-path
  "A capsule path for the prompt `stdin`, or nil when there is none."
  [stdin]
  (when (some? stdin)
    (str "/tmp/miniforge-prompt-" (random-uuid) ".txt")))

(defn ^{:stratum 0} stream-deadline-ms
  "The stream's most total time: its progress monitor's, else the default,
   also for a nil or non-positive :max-total-ms, which
   `capsule-stream-exec-fn` then sets on the monitor, so the host stops the
   stream when the capsule's supervisor ends the CLI."
  [progress-monitor]
  (let [ms (some-> progress-monitor deref :max-total-ms)]
    (if (pos-int? ms) ms (stream-exec/default-max-total-ms))))

(defn ^{:stratum 0} remove-session!
  "Remove `session`'s files from the capsule. A failed removal is ignored:
   the capsule's release removes its session files. An interrupt is passed
   on (the thread's flag set again), and an Error is rethrown."
  [{:keys [executor env-id remove-session-files!]} session]
  (when session
    (try+
      (remove-session-files! executor env-id (:id session))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        nil)
      (catch Error e
        (throw e))
      ;; Object, not Exception: try+ hands a thrown ex-info's data map to
      ;; the selectors, which an Exception selector does not match.
      (catch Object _ nil))))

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
   path), else the failed exec result, also when the host file cannot be
   made or written (a full temporary directory)."
  [{:keys [executor env-id copy-to!]} stdin path]
  (when path
    (try+
      (let [local (Files/createTempFile "miniforge-prompt-" ".txt" (make-array FileAttribute 0))]
        (try+
          (spit (.toFile local) stdin)
          (let [copied (copy-to! executor env-id (str local) path)]
            (when-not (:ok? copied)
              (not-started :capsule/prompt-copy-failed {:reason (get-in copied [:error :message] (pr-str copied))})))
          (finally
            (Files/deleteIfExists local))))
      (catch java.io.IOException e
        (not-started :capsule/prompt-copy-failed {:reason (str e)})))))

(defn ^{:stratum 1} session-refusal
  "The failed result for a call with a `session` its `capsule` cannot write
   as read-only session files (no writer, remover or session directory), or
   nil. The call does not run: its system prompt has nowhere the agent
   cannot change it."
  [capsule session]
  (when (and session (not-every? capsule [:write-session-files! :remove-session-files! :session-dir]))
    (not-started :capsule/session-files-unavailable {})))

(defn ^{:stratum 1} write-session!
  "Write `session`'s files ({:id :files}) as the capsule's session files.
   nil when written in the session's directory (`:session-dir`), where the
   call's argv names them, or when there is no session; else the failed
   exec result."
  [{:keys [executor env-id write-session-files! session-dir]} {:keys [id files] :as session}]
  (when session
    (let [written (write-session-files! executor env-id id files)
          dir     (get-in written [:data :dir])]
      (cond
        (not (:ok? written))
        (not-started :capsule/session-files-failed {:reason (get-in written [:error :message] (pr-str written))})

        (not= (session-dir id) dir)
        (not-started :capsule/session-files-misplaced {:dir dir :expected (session-dir id)})))))

(defn ^{:stratum 1} env-refusal
  "The failed result for a call whose opts carry `env` entries, or nil. An
   OpenCode call's inline config holds its permissions and can hold provider
   keys; no executor passes it safely, and dropping it drops the permissions."
  [env]
  (when (seq env)
    (not-started :capsule/env-refused {:names (vec (sort (keys env)))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} capsule-exec-fn
  "An exec function that runs each buffered CLI call in the `capsule`
   through its `execute!`, in its `:workdir`, the `:stdin` as a prompt file,
   bounded by `completion/default-exec-timeout-ms` as the host call is. A
   result the executor reports as a success with no integer exit code is a
   failure.
   Marked (`completion/capsule-exec?`) so no caller hands the CLI a path to a
   host file, which need not exist in the capsule."
  [{:keys [executor env-id workdir execute!] :as capsule}]
  (with-meta
   (fn capsule-exec
     ([cmd] (capsule-exec cmd {}))
     ([cmd {:keys [env stdin capsule-session]}]
      (let [path (prompt-path stdin)]
        (or (env-refusal env)
            (session-refusal capsule capsule-session)
            (try+
              (or (write-session! capsule capsule-session)
                  (copy-prompt! capsule stdin path)
                  (let [result (execute! executor env-id (capsule-command workdir path cmd)
                                         {:timeout-ms (completion/default-exec-timeout-ms)})
                        exit (get-in result [:data :exit-code])]
                    (cond
                      (not (:ok? result))
                      (failure :capsule/exec-failed {:reason (get-in result [:error :message] (pr-str result))})

                      (not (int? exit))
                      (failure :capsule/exec-result-malformed {:result (pr-str result)})

                      :else
                      {:out (get-in result [:data :stdout] "") :err (get-in result [:data :stderr] "") :exit exit})))
              (finally
                (remove-session! capsule capsule-session)))))))
   (capsule-meta capsule)))

(defn ^{:stratum 2} capsule-stream-exec-fn
  "A stream exec function that runs each streaming CLI call in the
   `capsule`. The host runs the call's exec argv through
   `stream-exec/stream-exec-fn` (progress monitor, timeouts, process-tree
   kill) as the runtime's exec process, with no host working directory: the
   in-capsule supervisor stops the CLI when its held stdin closes and at
   `stream-deadline-ms`. The `:stdin` goes in as a prompt file. The host's
   network-drop monitor does not run (no `:backend-key`): it probes the
   provider from the host's network, not the capsule's. Marked as
   `capsule-exec-fn` is."
  [{:keys [executor env-id workdir exec-argv] :as capsule}]
  (with-meta
   (fn capsule-stream
     ([cmd on-line] (capsule-stream cmd on-line {}))
     ([cmd on-line {:keys [env stdin progress-monitor capsule-session] :as opts}]
      (let [path     (prompt-path stdin)
            deadline (stream-deadline-ms progress-monitor)]
        (or (env-refusal env)
            (session-refusal capsule capsule-session)
            (let [argv (exec-argv executor env-id (capsule-command workdir path cmd) {:timeout-ms deadline})]
              (if-not (:ok? argv)
                (not-started :capsule/exec-argv-failed {:reason (get-in argv [:error :message] (pr-str argv))})
                (try+
                  (or (write-session! capsule capsule-session)
                      (copy-prompt! capsule stdin path)
                      (let [argv (get-in argv [:data :argv])]
                        ;; Only a missing or non-positive limit changes; the start
                        ;; time and progress stay.
                        (some-> progress-monitor (swap! assoc :max-total-ms deadline))
                        (stream-exec/stream-exec-fn argv on-line
                                                    (-> opts
                                                        (dissoc :workdir :stdin :env :backend-key
                                                                :network-monitor-opts)
                                                        (assoc :runtime-exec (first argv))))))
                  (finally
                    (remove-session! capsule capsule-session)))))))))
   (capsule-meta capsule)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (capsule-command "/workspace" "/tmp/miniforge-prompt-1.txt" ["codex" "exec" "-"])
  :leave-this-here)
