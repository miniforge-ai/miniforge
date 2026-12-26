;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.registry-stub
  "A registry that keeps what it is given, for whoever has its password."
  (:require
   [ai.miniforge.registry-gateway.interface :as gateway]
   [clojure.string :as str])
  (:import
   [com.sun.net.httpserver Headers HttpExchange HttpHandler HttpServer]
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

(def ^{:stratum 0} silent
  "The name of a manifest whose request the registry never answers, as a
   registry that hangs before its headers does."
  "silent")

(def ^{:stratum 0} endless
  "The name of a manifest whose answer states no length, and goes on until
   the client is gone."
  "endless")

(def ^{:stratum 0} huge
  "The name of a manifest whose answer states a length of `unread-bytes`."
  "huge")

(def ^{:stratum 0} unread-bytes
  "The stated length of an answer that its client reads none of: past what
   any connection holds in flight."
  (* 1024 1024 1024))

(def ^{:private true :stratum 0} unstated
  "What the JDK's server takes as the length of an answer that states none."
  0)

(def ^{:stratum 0} busy
  "The name of a manifest whose answer is that there were too many requests."
  "busy")

(def ^{:stratum 0} waiting
  "What a `busy` answer tells the client: how long to wait, and why."
  {"Retry-After" "7" "Warning" "299 - \"Too many pulls\""})

(def ^{:private true :stratum 0} stall-ms
  "How long a stalled answer sends nothing: past any gateway's test timeout."
  60000)

(defn ^{:stratum 0} gateway-first
  "Start a gateway before the first `registry!`, as a fixture of every
   namespace that starts one. The registry is a JDK server too, and a
   process's first one reads the cap on connections for all."
  [run-tests]
  (gateway/stop! (gateway/start! {:registry/url "http://127.0.0.1"}))
  (run-tests))

(defn- ^{:stratum 0} pour!
  "Answer with `length`, and write until the client is gone, which throws."
  [^HttpExchange exchange length]
  (.sendResponseHeaders exchange 200 length)
  (let [body (.getResponseBody exchange)]
    (while true (.write body 0))))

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
  "Keep `content` at `path`, with the `headers` that say what its bytes are."
  [held path content ^Headers headers]
  (let [described (into {} (for [header ["Content-Type" "Content-Encoding"], value (.get headers header)] [header value]))]
    (swap! held assoc path content (str path " described") described))
  {:status 201})

(defn- ^{:stratum 0} held-answer
  "The answer for what is kept at `path`, described as it was put, or as
   bytes. An OCI manifest is 404 to a client whose `headers` do not accept
   its type by name, as registry:3 has it."
  [held path ^Headers headers]
  (let [{content-type "Content-Type" :as described} (get @held (str path " described"))
        oci? (some-> content-type (str/starts-with? "application/vnd.oci.image."))]
    (if (and oci? (not-any? #(str/includes? % content-type) (.get headers "Accept")))
      {:status 404}
      {:status 200 :content (get @held path)
       :headers (merge {"Content-Type" "application/octet-stream"} described)})))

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
      (str/ends-with? path endless) (pour! exchange unstated)
      (str/ends-with? path huge) (pour! exchange unread-bytes)
      (str/ends-with? path busy) {:status 429 :headers waiting}
      (str/ends-with? path silent) (do (Thread/sleep (long stall-ms)) {:status 404})
      (str/ends-with? path "/blobs/uploads/") (upload! held here (str path (random-uuid)) nil content)
      (str/includes? path "/blobs/uploads/")
      (upload! held here path (second (re-find #"digest=(.+)$" (.getQuery uri))) content)
      (= "PUT" (.getRequestMethod exchange)) (stored! held path content headers)
      (contains? @held path) (held-answer held path headers)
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
