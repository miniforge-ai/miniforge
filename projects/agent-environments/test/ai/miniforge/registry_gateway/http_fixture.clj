;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.http-fixture
  "A client that pushes and pulls through a gateway over HTTP."
  (:require
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.string :as str])
  (:import
   [java.net URI]
   [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse HttpResponse$BodyHandlers]
   [java.security MessageDigest]
   [java.util Base64 HexFormat]
   [java.util.function Supplier]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} digest-of
  "The OCI digest of `content`, bytes."
  [^bytes content]
  (str "sha256:" (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") content))))

(defn ^{:stratum 0} uri-of
  "Where `repository`, which names its host, is served."
  [repository]
  (let [[host path] (str/split repository #"/" 2)]
    (str "http://" host "/v2/" path)))

(defn- ^{:stratum 0} publisher
  "A request body: none, `content`'s bytes, or an InputStream read as it is
   sent."
  [content]
  (cond
    (nil? content) (HttpRequest$BodyPublishers/noBody)
    (bytes? content) (HttpRequest$BodyPublishers/ofByteArray content)
    :else (HttpRequest$BodyPublishers/ofInputStream (reify Supplier (get [_] content)))))

(defn ^{:stratum 0} outcome
  "What an answer's status says about the attempt."
  [^HttpResponse answer]
  (let [status (.statusCode answer)]
    (cond
      (<= 200 status 299) registry-scope/access-granted
      (contains? #{401 403} status) registry-scope/access-refused
      :else [:status status])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} send!
  "The answer, with its body as bytes, to a request to `uri`. `content` is
   bytes, or an InputStream, whose length the request does not state.
   `headers` are pairs."
  ^HttpResponse [{:credential/keys [username secret]} method uri & [content headers]]
  (let [login (.encodeToString (Base64/getEncoder) (.getBytes (str username ":" secret) "UTF-8"))
        builder (.method (HttpRequest/newBuilder (URI/create uri)) method (publisher content))]
    (doseq [[header value] (conj (vec headers) ["Authorization" (str "Basic " login)])]
      (.header builder header value))
    (with-open [client (HttpClient/newHttpClient)]
      (.send client (.build builder) (HttpResponse$BodyHandlers/ofByteArray)))))
