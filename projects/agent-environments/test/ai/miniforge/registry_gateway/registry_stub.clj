;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.registry-stub
  "A registry that keeps what it is given, for whoever has its password."
  (:require
   [clojure.string :as str])
  (:import
   [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
   [java.net InetSocketAddress]
   [java.util.concurrent ExecutorService Executors]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} password
  "The header the registry takes requests with."
  "Basic Z2F0ZXdheTpvbmx5")

(def ^{:stratum 0} owner
  "The login that `password` encodes, as a client's credential."
  {:credential/username "gateway" :credential/secret "only"})

(def ^{:stratum 0} broken-off
  "The name of a manifest whose answer ends before its stated length."
  "broken-off")

(def ^{:stratum 0} stalled
  "The name of a manifest whose answer stops before its stated length, and
   then sends nothing, as a registry that hangs does."
  "stalled")

(def ^{:stratum 0} large
  "The name of a manifest whose answer is longer than a connection holds
   in flight."
  "large")

(def ^{:stratum 0} large-bytes
  "The length of `large`'s answer: past what loopback buffers hold."
  (* 32 1024 1024))

(def ^{:private true :stratum 0} stall-ms
  "How long a stalled answer sends nothing: past any gateway's test timeout."
  60000)

(defn- ^{:stratum 0} upload!
  "Add `content` to the upload at `path`, or make it a blob when `digest`
   ends the upload. Locations name the registry's own address, `here`."
  [held here path digest content]
  (let [so-far (byte-array (concat (get @held path) content))
        blob (str (first (str/split path #"/blobs/uploads/")) "/blobs/" digest)]
    (swap! held assoc (if digest blob path) so-far)
    (if digest
      {:status 201 :headers {"Location" (str here blob)}}
      {:status 202 :headers {"Location" (str here path "?_state=s%3D")}})))

(defn- ^{:stratum 0} stored!
  [held path content content-type]
  (swap! held assoc path content (str path " type") content-type)
  {:status 201})

(defn- ^{:stratum 0} held-answer
  "The answer for what is kept at `path`, typed as it was put, or as bytes."
  [held path]
  (let [content (get @held path)
        content-type (or (get @held (str path " type")) "application/octet-stream")]
    {:status 200 :content content :headers {"Content-Type" content-type}}))

(defn- ^{:stratum 0} stop-serving!
  [^HttpServer server ^ExecutorService executor]
  (.stop server 0)
  (.shutdownNow executor))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reply!
  "Send an answer. One to a HEAD request states its length alone. One that
   is `:cut-short` stops before the length it stated, after `stall-ms` when
   it is `:stalls?`."
  [^HttpExchange exchange {:keys [status headers ^bytes content cut-short stalls?]}]
  (let [head? (= "HEAD" (.getRequestMethod exchange))
        length (count content)]
    (doseq [[header value] (cond-> headers head? (assoc "Content-Length" (str length)))]
      (.set (.getResponseHeaders exchange) header value))
    (.sendResponseHeaders exchange status (if (or head? (zero? length)) -1 (+ length (or cut-short 0))))
    (when (and (not head?) (pos? length))
      (.write (.getResponseBody exchange) content)
      (.flush (.getResponseBody exchange)))
    (when stalls?
      (Thread/sleep (long stall-ms)))
    (when cut-short
      (throw (ex-info "Broken off" {})))
    (.close exchange)))

(defn- ^{:stratum 1} answer!
  [{:keys [held seen]} ^HttpExchange exchange]
  (let [uri (.getRequestURI exchange)
        path (.getPath uri)
        headers (.getRequestHeaders exchange)
        here (str "http://" (.getFirst headers "Host"))
        content (.readAllBytes (.getRequestBody exchange))]
    (swap! seen conj (update-keys (into {} headers) str/lower-case))
    (cond
      (not= password (.getFirst headers "Authorization")) {:status 401}
      (= "/v2/" path) {:status 200}
      (str/ends-with? path broken-off) {:status 200 :content (.getBytes "part") :cut-short 10}
      (str/ends-with? path stalled) {:status 200 :content (.getBytes "part") :cut-short 10 :stalls? true}
      (str/ends-with? path large) {:status 200 :content (byte-array large-bytes)}
      (str/ends-with? path "/blobs/uploads/") (upload! held here (str path (random-uuid)) nil content)
      (str/includes? path "/blobs/uploads/")
      (upload! held here path (second (re-find #"digest=(.+)$" (.getQuery uri))) content)
      (= "PUT" (.getRequestMethod exchange)) (stored! held path content (.getFirst headers "Content-Type"))
      (contains? @held path) (held-answer held path)
      :else {:status 404})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} registry!
  "A registry on a free local port: its host and URL, the headers of each
   request it got, by lowercase name, and how to stop it."
  []
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        executor (Executors/newVirtualThreadPerTaskExecutor)
        state {:held (atom {}) :seen (atom [])}]
    (doto server
      (.createContext "/" (reify HttpHandler (handle [_ exchange] (reply! exchange (answer! state exchange)))))
      (.setExecutor executor)
      (.start))
    (let [host (str "127.0.0.1:" (.getPort (.getAddress server)))]
      {:host host
       :url (str "http://" host)
       :seen (:seen state)
       :stop! (partial stop-serving! server executor)})))
