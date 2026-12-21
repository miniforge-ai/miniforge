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
   [java.util.concurrent ExecutorService Executors]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} default-backlog
  "Tells the server to let the system choose how many connections may wait."
  0)

(defn- ^{:stratum 0} stop-serving!
  "Stop `server` at once, and the threads of its requests."
  [^HttpServer server ^ExecutorService executor]
  (.stop server 0)
  (.shutdownNow executor))

(defn- ^{:stratum 0} asked
  "What the client's request holds that decides whether it is admitted."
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} answer!
  [{:keys [issued clock client registry]} exchange]
  (let [{:admission/keys [target answer]} (admission/admit issued (asked exchange) (clock))]
    (if answer
      (send-json! exchange answer)
      (if-let [from-registry (forward/pass-on! client registry exchange target)]
        (forward/relay! exchange from-registry)
        (send-json! exchange (admission/refusal :refusal/unreachable))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} listen!
  "Serve `address` and `port`, any free one for 0, and return the port and
   a function that stops serving. Throws when it cannot bind."
  [address port context]
  (let [server (HttpServer/create (InetSocketAddress. ^String address (int port)) default-backlog)
        ^ExecutorService executor (Executors/newVirtualThreadPerTaskExecutor)]
    (doto server
      (.createContext "/" (reify HttpHandler (handle [_ exchange] (answer! context exchange))))
      (.setExecutor executor)
      (.start))
    {:server/port (.getPort (.getAddress server))
     :server/stop! (partial stop-serving! server executor)}))
