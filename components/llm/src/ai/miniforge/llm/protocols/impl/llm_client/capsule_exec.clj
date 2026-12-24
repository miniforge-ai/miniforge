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
   stdin. The opts' `:capsule-files` ({capsule-path content}, the system
   prompt file) are written in the capsule before the call and removed
   after it. The executor comes in a `capsule` map, so this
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

(def ^{:stratum 0} removal-timeout-ms
  "The most time `remove-files!` waits for the capsule's `rm`."
  30000)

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
  "The stream's most total time: its progress monitor's, else the default,
   also for a nil or non-positive :max-total-ms, which
   `capsule-stream-exec-fn` then sets on the monitor, so the host stops the
   stream when the capsule's supervisor ends the CLI."
  [progress-monitor]
  (let [ms (some-> progress-monitor deref :max-total-ms)]
    (if (pos-int? ms) ms (stream-exec/default-max-total-ms))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} capsule-command
  "The command that runs `cmd` in `workdir`, reading `prompt-path` on stdin
   when one is given."
  [workdir prompt-path cmd]
  (if prompt-path
    (into ["sh" "-c" run-in-workdir-reading "sh" workdir prompt-path] cmd)
    (into ["sh" "-c" run-in-workdir "sh" workdir] cmd)))

(defn ^{:stratum 1} copy-files!
  "Copy each [path content] of `files` to its path in the capsule, in
   order, through a host file only this user can read, removed afterwards.
   nil when all were copied (or there are none), else the first failed exec
   result, also when a host file cannot be made or written (a full temporary
   directory); the files before it stay, for `remove-files!`."
  [{:keys [executor env-id copy-to!]} files]
  (some (fn [[path content]]
          (try+
            (let [local (Files/createTempFile "miniforge-prompt-" ".txt" (make-array FileAttribute 0))]
              (try+
                (spit (.toFile local) content)
                (let [copied (copy-to! executor env-id (str local) path)]
                  (when-not (:ok? copied)
                    (failure :capsule/prompt-copy-failed {:reason (get-in copied [:error :message] (pr-str copied))})))
                (finally
                  (Files/deleteIfExists local))))
            (catch java.io.IOException e
              (failure :capsule/prompt-copy-failed {:reason (str e)}))))
        files))

(defn ^{:stratum 1} remove-files!
  "Remove `paths` from the capsule. A failed removal is ignored: the files
   are under the capsule's /tmp, which goes with the capsule. An interrupt
   is passed on (the thread's flag set again), and an Error is rethrown."
  [{:keys [executor env-id execute!]} paths]
  (when (seq paths)
    (try+
      (execute! executor env-id (into ["rm" "-f" "--"] paths) {:timeout-ms removal-timeout-ms})
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        nil)
      (catch Error e
        (throw e))
      ;; Object, not Exception: try+ hands a thrown ex-info's data map to
      ;; the selectors, which an Exception selector does not match.
      (catch Object _ nil))))

(defn ^{:stratum 1} env-refusal
  "The failed result for a call whose opts carry `env` entries, or nil. An
   OpenCode call's inline config holds its permissions and can hold provider
   keys; no executor passes it safely, and dropping it drops the permissions."
  [env]
  (when (seq env)
    (failure :capsule/env-refused {:names (vec (sort (keys env)))})))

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
     ([cmd {:keys [env stdin capsule-files]}]
      (let [path (prompt-path stdin)]
        (or (env-refusal env)
            (try+
              (or (copy-files! capsule (cond-> (vec capsule-files) path (conj [path stdin])))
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
                (remove-files! capsule (keys capsule-files))))))))
   capsule-meta))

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
     ([cmd on-line {:keys [env stdin progress-monitor capsule-files] :as opts}]
      (let [path     (prompt-path stdin)
            deadline (stream-deadline-ms progress-monitor)
            argv     (when-not (seq env)
                       (exec-argv executor env-id (capsule-command workdir path cmd) {:timeout-ms deadline}))]
        (or (env-refusal env)
            (when-not (:ok? argv)
              (failure :capsule/exec-argv-failed {:reason (get-in argv [:error :message] (pr-str argv))}))
            (try+
              (or (copy-files! capsule (cond-> (vec capsule-files) path (conj [path stdin])))
                  (let [argv (get-in argv [:data :argv])]
                    ;; Only a missing or non-positive limit changes; the start
                    ;; time and progress stay.
                    (some-> progress-monitor (swap! assoc :max-total-ms deadline))
                    (stream-exec/stream-exec-fn argv on-line
                                                (-> opts
                                                    (dissoc :workdir :stdin :env :backend-key :network-monitor-opts
                                                            :capsule-files)
                                                    (assoc :runtime-exec (first argv))))))
              (finally
                (remove-files! capsule (keys capsule-files))))))))
   capsule-meta))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (capsule-command "/workspace" "/tmp/miniforge-prompt-1.txt" ["codex" "exec" "-"])
  :leave-this-here)
