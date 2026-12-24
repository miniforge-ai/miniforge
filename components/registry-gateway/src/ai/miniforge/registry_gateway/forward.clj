;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.forward
  "Passing an admitted request to the registry and its answer back. Bodies
   are streamed, so an image layer is never held in memory."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [com.sun.net.httpserver Headers HttpExchange]
   [java.io IOException InputStream]
   [java.net URI]
   [java.net.http HttpClient HttpClient$Redirect HttpClient$Version HttpRequest HttpRequest$BodyPublisher
    HttpRequest$BodyPublishers HttpResponse HttpResponse$BodyHandlers]
   [java.time Duration]
   [java.util.concurrent ScheduledExecutorService ScheduledThreadPoolExecutor TimeUnit]
   [java.util.function Supplier]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} request-headers
  "The client's headers that reach the registry. Its credential does not."
  ["Accept" "Content-Range" "Content-Type" "Range"])

(def ^{:private true :stratum 0} answer-headers
  "The registry's headers that reach the client as they are. `Link` and
   `Location` name addresses, which reach it as `on-gateway` gives them."
  ["Accept-Ranges" "Content-Range" "Content-Type" "Docker-Content-Digest" "Docker-Distribution-Api-Version"
   "Docker-Upload-UUID" "ETag" "OCI-Chunk-Min-Length" "OCI-Filters-Applied" "OCI-Subject" "Range"])

(def ^{:private true :stratum 0} bodiless
  "Statuses whose answers have no body."
  #{204 304})

(def ^{:private true :stratum 0} gateway-refused
  "Statuses that say the registry refused the gateway itself."
  #{401 403})

(defn- ^{:stratum 0} body-of
  "The body of the client's request, for the registry to read as it comes."
  ^HttpRequest$BodyPublisher [^HttpExchange exchange]
  (let [headers (.getRequestHeaders exchange)
        length (some-> (.getFirst headers "Content-Length") parse-long)
        body (HttpRequest$BodyPublishers/ofInputStream (reify Supplier (get [_] (.getRequestBody exchange))))]
    (cond
      (.containsKey headers "Transfer-Encoding") body
      (pos? (or length 0)) (HttpRequest$BodyPublishers/fromPublisher body length)
      :else (HttpRequest$BodyPublishers/noBody))))

(defn- ^{:stratum 0} on-gateway
  "`location`, an address on the registry, as the client reaches it here."
  [location]
  (let [uri (URI/create location)]
    (str (.getRawPath uri) (some->> (.getRawQuery uri) (str "?")))))

(defn ^{:stratum 0} client
  "The HTTP client a gateway reaches its registry with. It follows no
   redirect: where one leads was not checked."
  ^HttpClient [{:registry/keys [connect-timeout-ms]}]
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.followRedirects HttpClient$Redirect/NEVER)
      (.connectTimeout (Duration/ofMillis connect-timeout-ms))
      (.build)))

(defn ^{:stratum 0} timer
  "What closes a body the registry stops sending: one daemon thread, so a
   gateway never stopped does not keep the JVM up, and a close that is
   called off is dropped. It is a platform thread: on JDK 21 a virtual
   thread blocked in the HTTP server's synchronized write holds its
   carrier, and enough clients that stop reading would leave none."
  ^ScheduledThreadPoolExecutor []
  (doto (ScheduledThreadPoolExecutor. 1 (.factory (.daemon (Thread/ofPlatform) true))) (.setRemoveOnCancelPolicy true)))

(defn ^{:stratum 0} copy-within!
  "Copy `body` to `out`. A copy not ended `ms` from now is stopped, which
   ends it with an IOException: the answer timeout stops once the
   registry's headers arrive, so it cannot end a body that stalls. `body`
   is closed, which ends a read, and `abort!` runs on a daemon platform
   thread of its own, as the timer does, to end a write to a client that
   stopped taking the body."
  [^ScheduledExecutorService timer ms ^InputStream body out abort!]
  (let [expire (fn [] (.close body) (.start (.daemon (Thread/ofPlatform) true) ^Runnable abort!))
        closing (.schedule timer ^Runnable expire (long ms) TimeUnit/MILLISECONDS)]
    (try (io/copy body out) (finally (.cancel closing false)))))

(defn- ^{:stratum 0} abort-of
  "What ends a write to `exchange`'s client that stopped taking a body of
   `length`. Closing the exchange closes the connection while a body of
   known length is unfinished. A chunked body's close waits for the stuck
   write instead, so for one nothing is done."
  [^HttpExchange exchange length]
  (if (pos? length) #(.close exchange) (constantly nil)))

(defn ^{:stratum 0} request-to
  "A request for `target` of the registry at `url`, sent with the gateway's
   own `authorization` when it has one, answered within `answer-timeout-ms`."
  ^HttpRequest [{:registry/keys [url authorization answer-timeout-ms]} method target body headers]
  (let [builder (HttpRequest/newBuilder (URI/create (str url target)))
        sent (cond-> headers authorization (conj ["Authorization" authorization]))]
    (.timeout builder (Duration/ofMillis answer-timeout-ms))
    (.method builder method body)
    (doseq [[header value] sent]
      (.header builder header value))
    (.build builder)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} links-on-gateway
  "A `Link` header's value with each address in it as `on-gateway` gives it,
   so a page of tags or referrers leads back through the gateway."
  [value]
  (str/replace value #"<([^>]*)>" (fn [[_ address]] (str "<" (on-gateway address) ">"))))

(defn- ^{:stratum 1} forwarded
  [^Headers headers]
  (vec (for [header request-headers, value (.get headers header)] [header value])))

(defn ^{:stratum 1} ask!
  "The registry's answer to `request`, or nil when it gave none, or would
   not take the gateway's own credential."
  ^HttpResponse [^HttpClient client request]
  (try
    (let [^HttpResponse answer (.send client request (HttpResponse$BodyHandlers/ofInputStream))]
      (if (contains? gateway-refused (.statusCode answer))
        (do (.close ^InputStream (.body answer)) nil)
        answer))
    (catch IOException _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} relay!
  "Send the registry's `answer` to the client, its body within the
   registry's answer timeout, closed by `timer` past it. One that breaks off
   throws, and the server then closes the connection, so the client does not
   take the part it got for the whole."
  [timer {:registry/keys [answer-timeout-ms]} ^HttpExchange exchange ^HttpResponse answer]
  (let [from (.headers answer)
        to (.getResponseHeaders exchange)
        status (.statusCode answer)
        length (.orElse (.firstValueAsLong from "Content-Length") -1)
        head? (= "HEAD" (.getRequestMethod exchange))]
    (doseq [header answer-headers, value (.allValues from header)]
      (.add to header value))
    (some->> (.orElse (.firstValue from "Location") nil) on-gateway (.set to "Location"))
    (doseq [value (.allValues from "Link")]
      (.add to "Link" (links-on-gateway value)))
    (when (and head? (nat-int? length))
      (.set to "Content-Length" (str length)))
    (with-open [^InputStream body (.body answer)]
      (if (or head? (zero? length) (contains? bodiless status))
        (.sendResponseHeaders exchange status -1)
        (do (.sendResponseHeaders exchange status (max 0 length))
            (copy-within! timer answer-timeout-ms body (.getResponseBody exchange) (abort-of exchange length)))))
    (.close exchange)))

(defn ^{:stratum 2} pass-on!
  "Ask the registry for `target` on the client's behalf, and return its
   answer, or nil."
  [client registry ^HttpExchange exchange target]
  (let [headers (forwarded (.getRequestHeaders exchange))
        method (.getRequestMethod exchange)]
    (ask! client (request-to registry method target (body-of exchange) headers))))
