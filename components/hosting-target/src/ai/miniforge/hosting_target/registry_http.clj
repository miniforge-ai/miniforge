;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-http
  "Requests to an image registry over HTTP, as one of its clients."
  (:require
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [java.net URI]
   [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse HttpResponse$BodyHandlers]
   [java.security MessageDigest]
   [java.util Base64 HexFormat]
   [java.util.concurrent ExecutionException TimeUnit]
   [java.util.function Supplier]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} limits
  "How long the registry's checks wait, in milliseconds."
  (delay (edn/read-string (slurp (io/resource "config/hosting-target/registry.edn")))))

(def ^{:private true :stratum 0} default-ports
  "The port of an address that names none."
  {"http" 80 "https" 443})

(defn ^{:stratum 0} digest-of
  [^bytes content]
  (str "sha256:" (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") content))))

(defn ^{:stratum 0} uri-at
  "Where the registry whose root is `root` serves the repository `path`."
  [root path]
  (str root "/v2/" path))

(defn ^{:stratum 0} host-and-path
  "The host that `repository` names, and its path there."
  [repository]
  (str/split repository #"/" 2))

(defn ^{:stratum 0} upload-uri
  "Where a client that began an upload at `uri` finishes it as `digest`.
   The registry gave `location` for it, with a query or without one."
  [uri ^String location digest]
  (let [place (.resolve (URI/create uri) location)]
    (str place (if (.getRawQuery place) "&" "?") "digest=" digest)))

(defn- ^{:stratum 0} publisher
  "A request body: none, `content`'s bytes, or an InputStream read as it is
   sent."
  [content]
  (cond
    (nil? content) (HttpRequest$BodyPublishers/noBody)
    (bytes? content) (HttpRequest$BodyPublishers/ofByteArray content)
    :else (HttpRequest$BodyPublishers/ofInputStream (reify Supplier (get [_] content)))))

(defn ^{:stratum 0} authorization
  "The header value a client sends `credential` in."
  ^String [{:credential/keys [username secret]}]
  (str "Basic " (.encodeToString (Base64/getEncoder) (.getBytes (str username ":" secret) "UTF-8"))))

(defn ^{:stratum 0} outcome
  [^HttpResponse answer]
  (let [status (.statusCode answer)]
    (cond
      (<= 200 status 299) registry-scope/access-granted
      (contains? #{401 403} status) registry-scope/access-refused
      :else [:status status])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} origin
  "The scheme, host and port that `uri` is served at."
  [uri]
  (let [address (URI/create uri)
        scheme (str/lower-case (.getScheme address))
        port (.getPort address)]
    [scheme (str/lower-case (.getHost address)) (if (neg? port) (get default-ports scheme) port)]))

(defn ^{:stratum 1} uri-of
  "Where `repository`, which names its host, is served without TLS."
  [repository]
  (let [[host path] (host-and-path repository)]
    (uri-at (str "http://" host) path)))

(defn ^{:stratum 1} send!
  "The answer, with its body as bytes, to a request to `uri`. `content` is
   bytes, or an InputStream, whose length the request does not state.
   `headers` are pairs. A nil `credential` sends none. Throws when the
   whole answer has not come within the deadline that `limits` gives."
  ^HttpResponse [credential method uri & [content headers]]
  (let [builder (.method (HttpRequest/newBuilder (URI/create uri)) method (publisher content))
        client (HttpClient/newHttpClient)
        deadline-ms (long (:registry-client/deadline-ms @limits))]
    (doseq [[header value] (cond-> (vec headers) credential (conj ["Authorization" (authorization credential)]))]
      (.header builder header value))
    ;; Plain try (dewey 211, exemption 1): this component has no slingshot
    ;; dependency. The client is not closed, which waits for a request under way.
    (try
      (.get (.sendAsync client (.build builder) (HttpResponse$BodyHandlers/ofByteArray)) deadline-ms TimeUnit/MILLISECONDS)
      (catch ExecutionException e (throw (ex-cause e)))
      (finally (.shutdownNow client)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} credential-at
  "`credential`, which is for the registry at `uri`, for a request to
   `other`: nil when that is served at another origin."
  [credential uri other]
  (when (= (origin uri) (origin other))
    credential))

;------------------------------------------------------------------------------ Rich Comment
(comment (uri-of "127.0.0.1:5000/team/app"))
