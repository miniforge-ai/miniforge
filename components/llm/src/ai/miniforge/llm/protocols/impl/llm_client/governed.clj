;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.llm.protocols.impl.llm-client.governed
  "Governed clients (N11 §6.1, §7.2). A client marked for a governed run
   starts its agent CLI only through a task-capsule exec function, never
   as a host process. The mark is a key in the client's config, so a client
   derived from a marked one with `assoc` or `assoc-in` (a role's model, a
   call's usage recorder) keeps it."
  (:require
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client.backend-registry :as backend-registry]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.responses :as responses]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} governed-client
  "`client` marked for a governed run. A value that is not a map (nil, or
   an LLMClient implemented outside this component, which starts no
   process of this component's) is returned unchanged."
  [client]
  (cond-> client
    (map? client) (assoc-in [:config :governed?] true)))

(defn ^{:stratum 0} governed?
  "True when `client` is marked for a governed run."
  [client]
  (true? (get-in client [:config :governed?])))

(defn ^{:stratum 0} config-requires-governed?
  "True when `client` was made under a user config that requires governed
   execution ([:execution :require-governed?]). Such a client refuses to
   start its agent CLI on the host, as a governed one does, also for a
   command that is not a run (`mf tui`, `mf web`, `mf scan --semantic`)."
  [client]
  (true? (get-in client [:config :require-governed?])))

(defn- ^{:stratum 0} cli-backend?
  "True when `backend` runs an agent CLI; an HTTP backend starts no process."
  [backend]
  (not= "http" (get-in backend-registry/backends [backend :cmd])))

(defn- ^{:stratum 0} exec-paths
  "The exec functions a call on `client` may start its CLI with. A call
   always may use the capture exec function: a backend that does not stream
   uses only it, and a stream that ends empty is retried through it. A
   streaming call on a streaming backend also uses the stream exec
   function, which is nil when the client runs the host default.
   The capture function counts even for a stream whose retry is off
   (`:empty-stream-fallback? false`): every call, streaming included,
   reads its capsule mark to place the system prompt
   (`llm-client/call-with-system-prompt`). With a host capture function, a
   Claude call's system prompt goes to a host temp file passed as
   `--system-prompt-file`, a path the capsule does not have."
  [client streaming?]
  (let [backend-config (get backend-registry/backends (get-in client [:config :backend]))]
    (cond-> [(:exec-fn client)]
      (and streaming? (:streaming? backend-config)) (conj (:stream-exec-fn client)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} host-exec-refusal
  "The failed response for a call a governed client must not make, or nil.
   A governed client's call on a CLI backend is refused when any exec
   function it may use (`exec-paths`) is not a task-capsule one
   (`completion/capsule-exec?`): that function would start the agent CLI
   as a host process, or, for a stream whose retry is off, put a Claude
   call's system prompt in a host file. A client made under a config that
   requires governed execution (`config-requires-governed?`) is refused
   the same way, with a message naming the config. nil for a client that
   is neither, an HTTP backend, or a call whose every exec function runs
   in the capsule.
   Callers check before the call, so a refused call starts no process,
   writes no system-prompt file and adds nothing to the usage ledger."
  [client streaming?]
  (let [backend     (get-in client [:config :backend])
        message-key (cond
                      (governed? client)                  :client.system/host-exec-refused
                      (config-requires-governed? client) :client.system/host-cli-config-refused)]
    (when (and message-key
               (cli-backend? backend)
               (not-every? completion/capsule-exec? (exec-paths client streaming?)))
      (responses/llm-error :anomalies.llm/host-exec-refused
                           "host_exec_refused"
                           (msg/t message-key {:backend (name backend)})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (governed? (governed-client {:config {:backend :claude}}))
  ;; => true

  (host-exec-refusal (governed-client {:config {:backend :claude}}) true)
  ;; => {:success false :error {:type "host_exec_refused" ...} :anomaly {...}}

  :leave-this-here)
