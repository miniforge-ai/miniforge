;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.forward
  "Passing an admitted request to the registry and its answer back. Bodies
   are streamed, so an image layer is never held in memory."
  (:require
   [clojure.java.io :as io])
  (:import
   [com.sun.net.httpserver Headers HttpExchange]
   [java.io IOException InputStream]
   [java.net URI]
   [java.net.http HttpClient HttpClient$Redirect HttpClient$Version HttpRequest HttpRequest$BodyPublisher
    HttpRequest$BodyPublishers HttpResponse HttpResponse$BodyHandlers]
   [java.time Duration]
   [java.util.function Supplier]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} connect-timeout
  "How long to wait for the registry to take a connection."
  (Duration/ofSeconds 5))

(def ^{:private true :stratum 0} answer-timeout
  "How long to wait for the registry's answer. It counts the upload of the
   request's body, so it allows for a large layer."
  (Duration/ofMinutes 15))

(def ^{:private true :stratum 0} request-headers
  "The client's headers that reach the registry. Its credential does not."
  ["Accept" "Content-Range" "Content-Type" "Range"])

(def ^{:private true :stratum 0} answer-headers
  "The registry's headers that reach the client."
  ["Accept-Ranges" "Content-Range" "Content-Type" "Docker-Content-Digest" "Docker-Distribution-Api-Version"
   "Docker-Upload-UUID" "ETag" "Link" "OCI-Chunk-Min-Length" "OCI-Filters-Applied" "OCI-Subject" "Range"])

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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} forwarded
  "The client's `headers` that reach the registry, as pairs."
  [^Headers headers]
  (vec (for [header request-headers, value (.get headers header)] [header value])))

(defn ^{:stratum 1} client
  "The HTTP client a gateway reaches its registry with. It follows no
   redirect: where one leads was not checked."
  ^HttpClient []
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.followRedirects HttpClient$Redirect/NEVER)
      (.connectTimeout connect-timeout)
      (.build)))

(defn ^{:stratum 1} request-to
  "A request for `target` of the registry at `url`, sent with the gateway's
   own `authorization` when it has one."
  ^HttpRequest [{:registry/keys [url authorization]} method target body headers]
  (let [builder (HttpRequest/newBuilder (URI/create (str url target)))
        sent (cond-> headers authorization (conj ["Authorization" authorization]))]
    (.timeout builder answer-timeout)
    (.method builder method body)
    (doseq [[header value] sent]
      (.header builder header value))
    (.build builder)))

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

(defn ^{:stratum 1} relay!
  "Send the registry's `answer` to the client. One that breaks off throws,
   and the server then closes the connection, so the client does not take
   the part it got for the whole."
  [^HttpExchange exchange ^HttpResponse answer]
  (let [from (.headers answer)
        to (.getResponseHeaders exchange)
        status (.statusCode answer)
        length (.orElse (.firstValueAsLong from "Content-Length") -1)
        head? (= "HEAD" (.getRequestMethod exchange))]
    (doseq [header answer-headers, value (.allValues from header)]
      (.add to header value))
    (some->> (.orElse (.firstValue from "Location") nil) on-gateway (.set to "Location"))
    (when (and head? (nat-int? length))
      (.set to "Content-Length" (str length)))
    (with-open [^InputStream body (.body answer)]
      (if (or head? (zero? length) (contains? bodiless status))
        (.sendResponseHeaders exchange status -1)
        (do (.sendResponseHeaders exchange status (max 0 length))
            (io/copy body (.getResponseBody exchange)))))
    (.close exchange)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pass-on!
  "Ask the registry for `target` on the client's behalf, and return its
   answer, or nil."
  [client registry ^HttpExchange exchange target]
  (let [headers (forwarded (.getRequestHeaders exchange))
        method (.getRequestMethod exchange)]
    (ask! client (request-to registry method target (body-of exchange) headers))))
