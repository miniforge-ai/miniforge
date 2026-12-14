;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.llm.protocols.impl.llm-client.governed
  "Governed clients (N11 §6.1, §7.2) start their agent CLI only through a
   task-capsule exec function. The mark is a config key, so a client derived
   with `assoc` or `assoc-in` (a role's model, a usage recorder) keeps it."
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

(defn- ^{:stratum 0} cli-backend?
  "True when `backend` runs an agent CLI; an HTTP backend starts no process."
  [backend]
  (not= "http" (get-in backend-registry/backends [backend :cmd])))

(defn- ^{:stratum 0} exec-paths
  "The exec functions a call on `client` may start its CLI with. A call
   always may use the capture exec function: a backend that does not stream
   uses only it, and a stream that ends empty is retried through it. A
   streaming call on a streaming backend also uses the stream exec
   function, which is nil when the client runs the host default. With the
   retry off the capture function still counts: its capsule mark places
   the system prompt (`llm-client/call-with-system-prompt`)."
  [client streaming?]
  (let [backend-config (get backend-registry/backends (get-in client [:config :backend]))]
    (cond-> [(:exec-fn client)]
      (and streaming? (:streaming? backend-config)) (conj (:stream-exec-fn client)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} host-exec-refusal
  "The failed response for a call a governed client must not make, or nil.
   A governed client's call on a CLI backend is refused when any exec
   function it may use (`exec-paths`) is not a task-capsule one
   (`completion/capsule-exec?`); `exec-paths` says why each counts. nil
   for a client that is not governed, an HTTP backend, or a call whose
   every exec function runs in the capsule.
   Callers check before the call, so a refused call starts no process,
   writes no system-prompt file and adds nothing to the usage ledger."
  [client streaming?]
  (let [backend (get-in client [:config :backend])]
    (when (and (governed? client)
               (cli-backend? backend)
               (not-every? completion/capsule-exec? (exec-paths client streaming?)))
      (responses/llm-error :anomalies.llm/host-exec-refused
                           "host_exec_refused"
                           (msg/t :client.system/host-exec-refused
                                  {:backend (name backend)})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (governed? (governed-client {:config {:backend :claude}}))
  ;; => true

  (host-exec-refusal (governed-client {:config {:backend :claude}}) true)
  ;; => {:success false :error {:type "host_exec_refused" ...} :anomaly {...}}

  :leave-this-here)
