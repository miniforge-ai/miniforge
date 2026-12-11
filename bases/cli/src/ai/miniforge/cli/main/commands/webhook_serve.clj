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
(ns ai.miniforge.cli.main.commands.webhook-serve
  "`mf webhook serve`: receive GitHub webhooks and start workflows from
   trigger rules. Runs until SIGINT or SIGTERM, then stops (stop-all!)
   and exits 130 or 143: 128 plus the signal's number.

   Listens on 127.0.0.1 (--host to change) for POST /webhooks/github,
   verifies each delivery against the webhook secret in the file
   --secret-file names (not a command-line value, which other users can
   read, nor an environment variable, which every subprocess of a
   triggered workflow would inherit),
   publishes the mapped events to an event stream, and runs
   workflow/create-event-trigger on that stream with the --triggers file:
   {:triggers [{:on :pr/ci-failed :repo \"owner/name\"
                :run {:workflow-id :some-workflow
                      :input-from-event {:branch :pr/branch}}}]}

   Each triggered run gets what `mf run` passes the pipeline, from the
   same functions: its own artifact store, closed when the run ends, the
   event stream, the workflow's LLM client, and the operator it acts for
   (refused when config requires one and none resolves). Not `mf run`'s
   per-run manifest or event drain. Each matching event starts its
   workflow at once; there is no limit on concurrent runs."
  (:require
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.commands.webhook-triggers :as triggers]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.webhook-intake.interface :as intake]
   [ai.miniforge.workflow.interface :as workflow]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-port
  "Port when --port is absent."
  8788)

(defn ^{:stratum 0} listening-url
  "The URL the intake serves GitHub deliveries on at `host` and `port`.
   An IPv6 literal (any host with a colon; hostnames and IPv4 addresses
   have none) goes in brackets, as URLs require (RFC 3986), so --host ::1
   prints http://[::1]:<port>/..., not http://::1:<port>/.... A zone ID's
   % is written %25 (RFC 6874): fe80::1%en0 prints [fe80::1%25en0]. A
   host already in brackets is left as given."
  [host port]
  (let [url-host (if (and (str/includes? host ":") (not (str/starts-with? host "[")))
                   (str "[" (str/replace host "%" "%25") "]")
                   host)]
    (str "http://" url-host ":" port intake/github-path)))

(defn ^{:stratum 0} read-file
  "Contents of the file at `path`, or nil when there is none, or it
   cannot be read (no read permission, an I/O error)."
  [path]
  (when (and (not (str/blank? path)) (.isFile (io/file path)))
    (try+ (slurp path) (catch java.io.IOException _ nil))))

(defn ^{:stratum 0} run-options
  "The options one triggered run of `workflow` gets: `opts` plus what
   `mf run` adds at its run boundary, from the same functions. That is
   the workflow's LLM client, the operator the run acts for (resolved as
   the run starts), :require-operator? when config sets
   [:tenancy :require-operator?], an event stream of the run's own, as
   `mf run` creates one for its run, and an artifact store of the run's
   own (release-run! closes it), so no store and its cache outlive the run.
   A stream keeps a sequence counter for each workflow id that publishes
   on it and never drops one, so runs on the server's stream would leave
   one counter each, and one per DAG sub-workflow, for the server's life;
   the run's own stream, with its counters, goes once nothing that could
   publish on it holds it. Its history is bounded as the server's is.
   Throws the :invalid-input anomaly that `mf run` throws when that is
   set and no operator resolves, or when the LLM backend is unknown, so
   the run never starts. The stream and the store open after every step
   that can throw, so a refused run leaves no store open."
  [workflow opts]
  (let [acting (context/resolve-acting false)
        llm-backend (context/create-llm-client workflow nil false)
        require-operator? (context/require-operator?)
        stream (es/create-event-stream {:retention es/bounded-retention})
        store (execution/create-artifact-store false)]
    (cond-> (assoc opts :llm-backend llm-backend :event-stream stream)
      acting (assoc :acting acting)
      require-operator? (assoc :require-operator? true)
      store (assoc :artifact-store store))))

(defn ^{:stratum 0} release-run!
  "Close the artifact store run-options opened for one run, once the run
   has ended, and return once the close has. The close runs on a thread
   of its own: stopping the trigger interrupts a run it cancels, also
   while this runs, and an interrupt reaching the close would end its
   bounded wait for queued writes at once, so the run would end, and the
   stop count it finished, with those writes still queued. An interrupt
   this thread gets before or during the close is set again once the
   close returns."
  [run-opts]
  (let [closing (future (execution/close-artifact-store (:artifact-store run-opts)))]
    (loop [interrupted? false]
      (if (try+ @closing true (catch InterruptedException _ false))
        (when interrupted? (.interrupt (Thread/currentThread)))
        (recur true)))))

(defn ^{:stratum 0} report-run-failure
  "Print why a triggered run of `run-spec`'s workflow did not start or
   failed; the server keeps receiving deliveries."
  [run-spec throwable]
  (display/print-error (messages/t :webhook/run-failed {:workflow-id (:workflow-id run-spec)
                                                        :reason (ex-message throwable)})))

(defn ^{:stratum 0} block-forever!
  "Park the calling thread until the process exits."
  []
  @(promise))

(defn ^{:stratum 0} add-shutdown-hook!
  "Run `f` when the JVM shuts down."
  [f]
  (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable f)))

(defn ^{:stratum 0} stop-all!
  "Stop the intake first, so no delivery is accepted with no trigger
   listening, then the trigger, which waits a bounded time for its runs
   to end (each closes its own artifact store). Prints the workflows of
   runs still running when that wait ended, rather than waiting longer."
  [listener trigger]
  ((:stop-fn listener))
  (when-let [unfinished (seq (workflow/stop-trigger! trigger))]
    (let [workflows (str/join ", " (map :workflow-id unfinished))]
      (display/print-error (messages/t :webhook/runs-unfinished {:count (count unfinished)
                                                                 :workflows workflows})))))

(defn ^{:stratum 0} announce-stop!
  "Print that the intake is stopping and run `stop-fn`."
  [stop-fn]
  (display/print-info (messages/t :webhook/stopping))
  (stop-fn))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start!
  "Subscribe the trigger to a new event stream, then start the intake
   publishing to it, so no delivery is accepted before a trigger
   listens. Returns {:host :port :stop-fn}; throws an :invalid-input anomaly,
   before any port is bound, when `secret` is blank or a config file fails its schema."
  [config secret {:keys [host port] :or {port default-port}}]
  (let [stream (es/create-event-stream {:retention es/bounded-retention})
        trigger (workflow/create-event-trigger stream config {:prepare-run-opts run-options
                                                              :release-run-opts release-run!
                                                              :on-run-failure report-run-failure})
        listener (try+
                   (intake/start! (cond-> {:secret secret :stream stream :port port}
                                    host (assoc :host host)))
                   (catch Object _
                     (workflow/stop-trigger! trigger)
                     (throw+)))]
    (assoc listener :stop-fn (partial stop-all! listener trigger))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} webhook-serve-cmd
  "Entry point for `mf webhook serve`. Exits 1 when it refuses to start;
   otherwise serves until SIGINT or SIGTERM, whose shutdown hook stops it
   (announce-stop!), and the process exits 130 or 143."
  [{:keys [triggers secret-file] :as opts}]
  (let [config (some-> (read-file triggers) triggers/trigger-config)
        secret (some-> (read-file secret-file) str/trim)]
    (cond
      (str/blank? triggers)
      (do (display/print-error (messages/t :webhook/triggers-required))
          (shared/exit! 1))

      (nil? config)
      (do (display/print-error (messages/t :webhook/triggers-invalid {:path triggers}))
          (shared/exit! 1))

      (str/blank? secret)
      (do (display/print-error (messages/t :webhook/secret-required))
          (shared/exit! 1))

      :else
      (try+
        (let [{:keys [host port stop-fn]} (start! config secret opts)]
          (add-shutdown-hook! (partial announce-stop! stop-fn))
          (display/print-info (messages/t :webhook/listening
                                          {:url (listening-url host port)
                                           :count (count (:triggers config))}))
          (block-forever!))
        (catch [:anomaly/type :invalid-input] refusal
          (display/print-error (messages/t :webhook/start-refused
                                           {:reason (:anomaly/message refusal)}))
          (shared/exit! 1))))))
