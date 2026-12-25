;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.server
  "The HTTP server clients push to and pull from."
  (:require
   [ai.miniforge.registry-admission.interface :as admission]
   [ai.miniforge.registry-gateway.forward :as forward])
  (:import
   [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
   [java.net InetSocketAddress URI]
   [java.nio.charset StandardCharsets]
   [java.util.concurrent Executor ExecutorService ScheduledExecutorService SynchronousQueue ThreadPoolExecutor TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} default-backlog
  "Tells the server to let the system choose how many connections may wait."
  0)

(def ^{:stratum 0} most-connections
  "How many connections the server holds open, those that have sent nothing
   included. The server closes one that stays silent, but only after 30 s."
  512)

(def ^{:private true :stratum 0} connections-property
  "The JDK's cap on the open connections of each of its servers. Without it
   there is none. It is read once, when a process makes its first server."
  "jdk.httpserver.maxConnections")

(def ^{:private true :stratum 0} idle-seconds
  "How long a worker with no request waits for one before it ends."
  60)

(def ^{:private true :dynamic true :stratum 0} *head-read!*
  "Calls off the deadline on reading a request's head. The handler calls it
   first, on the thread that read the head."
  (constantly nil))

(defn- ^{:stratum 0} stop-serving!
  [^HttpServer server ^ExecutorService executor]
  (.stop server 0)
  (.shutdownNow executor))

(defn- ^{:stratum 0} asked
  [^HttpExchange exchange]
  (let [^URI uri (.getRequestURI exchange)]
    {:request/method (.getRequestMethod exchange)
     :request/path (or (.getRawPath uri) "")
     :request/query (.getRawQuery uri)
     :request/authorization (.getFirst (.getRequestHeaders exchange) "Authorization")}))

(defn- ^{:stratum 0} send-json!
  [^HttpExchange exchange {:answer/keys [status headers ^String body]}]
  (let [bytes (.getBytes body StandardCharsets/UTF_8)
        head? (= "HEAD" (.getRequestMethod exchange))]
    (doseq [[header value] (assoc headers "Content-Type" "application/json")]
      (.set (.getResponseHeaders exchange) header value))
    (.sendResponseHeaders exchange status (if head? -1 (count bytes)))
    (when-not head?
      (.write (.getResponseBody exchange) bytes))
    (.close exchange)))

(defn- ^{:stratum 0} reading-within!
  "Run `serve!`, the server's work for one connection: it reads a request's
   head, then calls the handler on the same thread. If the handler has not
   called `*head-read!*` within `ms`, the thread is interrupted, which
   closes the connection it reads. The lock keeps an interrupt off a
   handler that has begun and off the thread's next connection."
  [^ScheduledExecutorService timer ms ^Runnable serve!]
  (let [reading? (atom true)
        worker (Thread/currentThread)
        read! #(locking reading? (reset! reading? false))
        late! #(locking reading? (when @reading? (.interrupt worker)))
        deadline (.schedule timer ^Runnable late! (long ms) TimeUnit/MILLISECONDS)]
    (binding [*head-read!* read!]
      (try (.run serve!)
           (finally (read!) (.cancel deadline false))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cap-connections!
  "Cap the connections of the process's JDK servers, unless it has its own
   cap: each holds a file descriptor of the process, and one that has sent
   nothing has no worker, so neither limit on requests reaches it."
  []
  (when-not (System/getProperty connections-property)
    (System/setProperty connections-property (str most-connections))))

(defn- ^{:stratum 1} workers
  "At most `most` daemon platform threads, one per request. Past that the
   executor refuses a request, and the server then closes its connection
   unread."
  ^ExecutorService [most]
  (ThreadPoolExecutor. 0 (int most) (long idle-seconds) TimeUnit/SECONDS (SynchronousQueue.)
                       (.factory (.daemon (Thread/ofPlatform) true))))

(defn- ^{:stratum 1} answer!
  "Answer `exchange`, then close its connection, so a client cannot pile up
   answers it does not read. An answer the gateway gives itself is sent
   within the registry's answer timeout too, its close included: the
   server's close reads the rest of a request's body, which a client may
   declare and never send."
  [{:keys [issued clock client registry timer]} ^HttpExchange exchange]
  (*head-read!*)
  (.set (.getResponseHeaders exchange) "Connection" "close")
  (let [{:admission/keys [target answer]} (admission/admit issued (asked exchange) (clock))
        from-registry (when-not answer (forward/pass-on! timer client registry exchange target))]
    (if from-registry
      (forward/relay! timer registry exchange from-registry)
      (forward/within! timer (:registry/answer-timeout-ms registry)
                       (partial send-json! exchange (or answer (admission/refusal :refusal/unreachable)))
                       (partial forward/abort! exchange)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} listen!
  "Serve `address` and `port`, any free one for 0, and return the port and
   a function that stops serving. Throws when it cannot bind. Each request
   gets a daemon platform thread: on JDK 21 a virtual thread blocked in the
   server's synchronized streams holds its carrier, so a few stuck clients
   would stall every other request. At most `max-requests` are served at
   once, so clients that hold requests open cannot use up the machine's
   threads; a connection past that is closed unanswered. So is one whose
   request's head has not come within `head-timeout-ms`: the server reads
   it on the request's thread, before any handler."
  [address port {:gateway/keys [max-requests head-timeout-ms]} {:keys [timer] :as context}]
  (cap-connections!)
  (let [server (HttpServer/create (InetSocketAddress. ^String address (int port)) default-backlog)
        pool (workers max-requests)]
    (doto server
      (.createContext "/" (reify HttpHandler (handle [_ exchange] (answer! context exchange))))
      (.setExecutor (reify Executor (execute [_ serve!] (.execute pool #(reading-within! timer head-timeout-ms serve!)))))
      (.start))
    {:server/port (.getPort (.getAddress server))
     :server/stop! (partial stop-serving! server pool)}))
