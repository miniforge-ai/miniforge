;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.llm.proxy-connect
  "Asks an HTTP proxy for a CONNECT tunnel and reads its answer. The
   network probe cannot leave this to http-kit, which answers a
   `:tunnel? true` request with an error since 2.9.0."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io BufferedReader)
   (java.net InetSocketAddress Socket URI)
   (javax.net.ssl SSLSocket SSLSocketFactory)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private wire-charset
  "Charset of the CONNECT request and of the proxy's answer: HTTP/1 header
   lines are ASCII."
  "US-ASCII")

(def ^{:stratum 0} ^:private connect-request
  "The CONNECT request for a `host:port` target."
  "CONNECT %1$s HTTP/1.1\r\nHost: %1$s\r\nUser-Agent: miniforge\r\n\r\n")

(def ^{:stratum 0} ^:private max-answer-chars
  "How much of what a proxy sends is read in search of its final status.
   More than real headers need, and little enough to hold in memory."
  16384)

(defn ^{:stratum 0} port
  "The port `uri` names, or the one the JDK gives its scheme: 80 for http,
   443 for https. Throws for a scheme the JDK has no handler for."
  [^URI uri]
  (let [named (.getPort uri)]
    (if (neg? named)
      (.getDefaultPort (.toURL uri))
      named)))

(defn- ^{:stratum 0} complete-lines
  "The lines in the character codes `chars`, without their line ends, each
   read when asked for. One whose end does not come is left out."
  [chars]
  (lazy-seq
   (let [[line more] (split-with (complement #{(int \newline)}) chars)]
     (when (seq more)
       (cons (str/trim-newline (str/join (map char line)))
             (complete-lines (rest more)))))))

(defn- ^{:stratum 0} final-status
  "The status code of the first answer in `lines` that is not an interim
   (1xx) one; nil when that is not HTTP/1, or there is none."
  [lines]
  (let [status (some->> (first lines) (re-find #"^HTTP/1\.\d (\d{3})\b") second parse-long)]
    (if (and status (<= 100 status 199))
      (recur (rest (drop-while seq lines)))
      status)))

(defn- ^{:stratum 0} over-tls
  "A TLS connection to the proxy named `host` over the connected `socket`.
   Its certificate must be trusted and name `host`."
  ^SSLSocket [^Socket socket ^String host port]
  (let [factory ^SSLSocketFactory (SSLSocketFactory/getDefault)
        tls ^SSLSocket (.createSocket factory socket host (int port) true)
        parameters (.getSSLParameters tls)]
    (.setEndpointIdentificationAlgorithm parameters "HTTPS")
    (.setSSLParameters tls parameters)
    tls))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange
  "Connect `socket` to the proxy, ask for the tunnel and read the answer."
  [^Socket socket {:keys [url proxy-url timeout]}]
  (let [proxy (URI. proxy-url)
        scheme (str/lower-case (.getScheme proxy))
        host (.getHost proxy)
        proxy-port (port proxy)
        target (.getAuthority (URI. url))]
    (.connect socket (InetSocketAddress. host (int proxy-port)) (int timeout))
    (let [connection ^Socket (if (= "https" scheme) (over-tls socket host proxy-port) socket)
          answer ^BufferedReader (io/reader (.getInputStream connection) :encoding wire-charset)]
      (doto (.getOutputStream connection)
        (.write (.getBytes ^String (format connect-request target) ^String wire-charset))
        (.flush))
      (->> (repeatedly #(.read answer))
           (take max-answer-chars)
           (take-while nat-int?)
           complete-lines
           final-status
           (hash-map :status)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request
  "Ask the proxy at `:proxy-url` for a tunnel to the host and port in
   `:url`, on a connection of its own that is then closed. Returns a
   deref-able, as http-kit's `request` does, of `{:status code}` with the
   proxy's answer, or `{:error exception}`. There is no status when the
   answer is not HTTP, or not there `:timeout` ms after the deref: that
   covers looking the proxy up, connecting, TLS and the answer together.
   Credentials in `:proxy-url` are not sent."
  [{:keys [timeout] :as options}]
  (delay
    (with-open [socket (Socket.)]
      (deref (future (try+ (exchange socket options)
                           (catch Exception e {:error e})))
             timeout
             {}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  @(request {:url "https://api.anthropic.com:443/" :proxy-url "http://localhost:3128" :timeout 3000})
  :leave-this-here)
