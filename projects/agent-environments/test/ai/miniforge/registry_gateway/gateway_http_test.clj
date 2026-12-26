;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.gateway-http-test
  "The gateway over HTTP, in front of a registry that takes one password."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-gateway.core :as core]
   [ai.miniforge.registry-gateway.forward :as forward]
   [ai.miniforge.registry-gateway.http-fixture :as http]
   [ai.miniforge.registry-gateway.image-fixture :as image]
   [ai.miniforge.registry-gateway.registry-stub :as stub]
   [ai.miniforge.registry-gateway.server :as server]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
   [java.io ByteArrayInputStream ByteArrayOutputStream InputStream IOException]
   [java.net InetSocketAddress Socket SocketTimeoutException URI]
   [java.time Instant]
   [java.util Arrays]
   [java.util.concurrent Executors]
   [java.util.zip GZIPOutputStream]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} layer-bytes
  "The size of a layer that does not fit in one buffer."
  (* 3 1024 1024))

(def ^{:private true :stratum 0} hang-ms
  "How long nothing may come before a test calls it hung: past every
   timeout the tests set for a gateway they wait out."
  10000)

(def ^{:private true :stratum 0} end-wait-ms
  "How long to wait for a client that itself gives up after `hang-ms`."
  15000)

(def ^{:private true :stratum 0} copy-ms
  "How long a copy to a client that reads nothing gets."
  200)

(defn- ^{:stratum 0} scope []
  {:scope/tenant-id (random-uuid)
   :scope/run-id (random-uuid)
   :scope/expires-at (.plusSeconds (Instant/now) 60)})

(defn- ^{:stratum 0} header [answer header-name]
  (.orElse (.firstValue (.headers answer) header-name) nil))

(defn- ^{:stratum 0} options [registry]
  {:registry/url (:url registry) :registry/authorization stub/password})

(defn- ^{:stratum 0} await-expiry!
  "Set `later`, the clock's milliseconds ahead, to when `credential` expires."
  [later {:credential/keys [expires-at]}]
  (reset! later (- (.toEpochMilli ^Instant expires-at) (.toEpochMilli (Instant/now)))))

(defn- ^{:stratum 0} seed!
  "Push an image to `repository` as its owner, at the registry `behind` names for its host."
  [behind repository]
  (let [[host path] (str/split repository #"/" 2)]
    (image/push! stub/owner (str (behind host) "/" path))))

(defn- ^{:stratum 0} manifest-uri
  "Where the manifest `tag` of the repository `app`, which `credential` reaches, is."
  [{:credential/keys [prefix]} tag]
  (str (http/uri-of (str prefix "app")) "/manifests/" tag))

(defn- ^{:stratum 0} gzipped ^bytes [text]
  (let [out (ByteArrayOutputStream.)]
    (with-open [gzip (GZIPOutputStream. out)]
      (.write gzip (.getBytes ^String text "UTF-8")))
    (.toByteArray out)))

(def ^{:private true :stratum 0} carriers
  "How many platform threads carry virtual ones, as the JDK counts them."
  (Integer/getInteger "jdk.virtualThreadScheduler.parallelism" (.availableProcessors (Runtime/getRuntime))))

(defn- ^{:stratum 0} endless
  "A body that never ends. A proxy takes every arity of `read` from one fn,
   so each is given."
  ^InputStream []
  (proxy [InputStream] []
    (read ([] 0) ([^bytes buffer] (alength buffer)) ([_ _ length] length))))

(defn- ^{:stratum 0} narrow
  "A connection to `address` over a socket that holds almost nothing."
  ^Socket [^InetSocketAddress address]
  (doto (Socket.) (.setReceiveBufferSize 1024) (.connect address)))

(def ^{:private true :stratum 0} unsent-head
  "A request whose head never ends."
  "GET /v2/ HTTP/1.1\r\nHost: he")

(def ^{:private true :stratum 0} unsent-body
  "A request with no credential that declares a body it never sends."
  "POST /v2/app/blobs/uploads/ HTTP/1.1\r\nHost: here\r\nContent-Length: 10\r\n\r\n")

(defn- ^{:stratum 0} gateway-first
  "Start a gateway before any test's registry. The registry is a JDK server
   too, and a process's first one reads the cap on connections for all."
  [run-tests]
  (core/stop! (core/start! {:registry/url "http://127.0.0.1"} #(Instant/now)))
  (run-tests))

(defn- ^{:stratum 0} connected
  "A connection to the gateway at `host` that has sent nothing."
  ^Socket [host]
  (let [[address port] (str/split host #":")]
    (Socket. ^String address (int (parse-long port)))))

(defn- ^{:stratum 0} open?
  "True when the far end of `socket`, which has sent nothing, has not
   closed it."
  [^Socket socket]
  (.setSoTimeout socket 1)
  (try+ (.read (.getInputStream socket)) false
        (catch SocketTimeoutException _ true)
        (catch IOException _ false)))

(defn- ^{:stratum 0} token-refused
  [host scope]
  (http/outcome (http/send! nil "GET" (str "http://" host "/v2/token?scope=" (:scope/run-id scope)))))

(defn- ^{:stratum 0} status-or-refused
  "The status of a request with no credential to the gateway at `host`, or
   nil when its connection is closed, as while every place is taken."
  [host]
  (try+ (.statusCode (http/send! nil "GET" (str "http://" host "/v2/")))
        (catch IOException _ (Thread/sleep 20) nil)))

(def ^{:private true :stratum 0} undelivered
  "The header that declares a body, for a request that never sends it."
  "Content-Length: 10\r\n")

(defn- ^{:stratum 0} request-head
  "The head of a request with `credential` for `uri`, with any `more`
   headers."
  [credential method uri & more]
  (str method " " (.getRawPath (URI/create uri)) " HTTP/1.1\r\nHost: here\r\n"
       "Authorization: " (http/authorization credential) "\r\n" (str/join more) "\r\n"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} never-reading!
  "A client of `server` that asks for its root and reads none of the answer."
  ^Socket [^HttpServer server]
  (let [socket (narrow (.getAddress server))]
    (.write (.getOutputStream socket) (.getBytes "GET / HTTP/1.1\r\nHost: here\r\n\r\n" "UTF-8"))
    socket))

(defn- ^{:stratum 1} next-status
  "The status of the first request the gateway at `host` answers, of 100."
  [host]
  (first (drop-while nil? (repeatedly 100 #(status-or-refused host)))))

(defn- ^{:stratum 1} taking-one-byte!
  "A client of the gateway at `host` that sends `request`, reads the first
   byte of its answer, and then no more."
  ^Socket [host ^String request]
  (let [[address port] (str/split host #":")
        socket (doto (narrow (InetSocketAddress. ^String address (int (parse-long port)))) (.setSoTimeout hang-ms))]
    (.write (.getOutputStream socket) (.getBytes request "UTF-8"))
    (.read (.getInputStream socket))
    socket))

(defn- ^{:stratum 1} stalling!
  "A client of the gateway at `host` that sends `request`, delivers
   `answered` at the first byte back, and reads to the end, or to a reset.
   The future gives what it read and when it ended, or `:hung` if nothing
   comes for `hang-ms`."
  [host ^String request answered]
  (let [socket (doto (connected host) (.setSoTimeout hang-ms))
        read (ByteArrayOutputStream.)
        ended #(hash-map :answer (str read) :ended (System/nanoTime))]
    (future
      (with-open [socket socket]
        (try+
          (.write (.getOutputStream socket) (.getBytes request "UTF-8"))
          (let [in (.getInputStream socket)]
            (loop [b (.read in)]
              (when-not (neg? b)
                (deliver answered true) (.write read b) (recur (.read in)))))
          (ended)
          (catch SocketTimeoutException _ :hung)
          (catch IOException _ (ended)))))))

(defn- ^{:stratum 1} with-gateway
  "`(f gateway registry)` with both running, the gateway's options with any
   `changes`."
  ([f] (with-gateway {} f))
  ([changes f]
   (let [registry (stub/registry!)
         gateway (core/start! (merge (options registry) changes) #(Instant/now))]
     (try
       (f gateway registry)
       (finally (core/stop! gateway) ((:stop! registry)))))))

(defn- ^{:stratum 1} target
  "A target for one conformance check. `running` gets what stops it."
  [running]
  (let [[registry other-registry] (repeatedly 2 stub/registry!)
        later (atom 0)
        gateway (core/start! (options registry) #(.plusMillis (Instant/now) @later))
        other (core/start! (options other-registry) #(Instant/now))]
    (swap! running into [(partial core/stop! gateway) (partial core/stop! other) (:stop! registry) (:stop! other-registry)])
    {:registry gateway
     :push! image/push!
     :pull image/pull
     :other-host (:host other)
     :seed! (partial seed! {(:host gateway) (:host registry) (:host other) (:host other-registry)})
     :await-expiry! (partial await-expiry! later)
     :disconnect! (partial core/stop! gateway)
     :issue-as-other! (partial token-refused (:host gateway))}))

(defn- ^{:stratum 1} stopped
  [registry]
  ((:stop! registry))
  (options registry))

(defn- ^{:stratum 1} taking-another-password
  [registry]
  (assoc (options registry) :registry/authorization "Basic b3RoZXI="))

(defn- ^{:stratum 1} copied-into!
  "How a copy of an endless body into `exchange`, as an answer of
   `stub/unread-bytes`, ends: `:cut-off` at the timeout, `:whole`, or the
   test's own error."
  [timer ^HttpExchange exchange]
  (.sendResponseHeaders exchange 200 stub/unread-bytes)
  (try+
    (forward/within! timer copy-ms #(io/copy (endless) (.getResponseBody exchange)))
    :whole
    (catch IOException _ :cut-off)
    ;; Returned, so the assertion shows it, where a throw would read as hung.
    (catch Throwable e e)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-answer-that-stalls-ends-at-the-answer-timeout-test
  (testing "given a registry that sends its headers and then nothing → the client gets an error once the answer timeout passes"
    (with-gateway {:registry/answer-timeout-ms 500}
      (fn [gateway _]
        (let [credential (protocol/issue! gateway (scope))
              uri (manifest-uri credential stub/stalled)
              pulled (future (try+ (http/send! credential "GET" uri) :whole (catch IOException _ :broken)))]
          (is (= :broken (deref pulled hang-ms :hung))))))))

(deftest ^{:stratum 2} requests-whose-bodies-never-come-end-at-the-timeout-test
  (testing "given more clients than carriers of virtual threads that send no credential and declare a body they never send → each is refused, its connection closed at the timeout for the gateway's own answers, and a request in the meantime is answered first"
    (with-gateway {:gateway/own-answer-timeout-ms 1000 :gateway/max-requests (+ 2 carriers)}
      (fn [gateway _]
        (let [answered (vec (repeatedly (inc carriers) promise))
              clients (mapv (partial stalling! (:host gateway) unsent-body) answered)
              _ (run! #(deref % hang-ms nil) answered)
              asked (http/send! nil "GET" (str "http://" (:host gateway) "/v2/"))
              meanwhile (System/nanoTime)
              ends (mapv #(deref % end-wait-ms :hung) clients)]
          (is (not-any? #{:hung} ends))
          (is (every? #(str/starts-with? (str (:answer %)) "HTTP/1.1 401") ends))
          (is (every? #(str/includes? (str (:answer %)) "Connection: close") ends))
          (is (= 401 (.statusCode asked)))
          (is (every? #(< meanwhile (get % :ended Long/MIN_VALUE)) ends)))))))

(deftest ^{:stratum 2} an-admitted-upload-whose-body-never-comes-ends-test
  (testing "given a credential and a declared body that never comes, to a registry that waits for it → the connection closed unanswered once the answer timeout passes"
    (with-gateway {:registry/answer-timeout-ms 1000}
      (fn [gateway _]
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              ended (deref (stalling! (:host gateway) (request-head credential "POST" (str (http/uri-of (str prefix "app")) "/blobs/uploads/") undelivered) (promise)) end-wait-ms :hung)]
          (is (= "" (:answer ended))))))))

(deftest ^{:stratum 2} requests-past-the-limit-are-closed-unanswered-test
  (testing "given as many held requests as the gateway serves at once → one more connection is closed unanswered while they are held"
    (with-gateway {:gateway/max-requests 2 :gateway/own-answer-timeout-ms 30000}
      (fn [gateway _]
        (let [answered (vec (repeatedly 2 promise))
              held (mapv (partial stalling! (:host gateway) unsent-body) answered)
              _ (run! #(deref % hang-ms nil) answered)
              past (deref (stalling! (:host gateway) unsent-body (promise)) end-wait-ms :hung)]
          (is (= "" (:answer past)))
          (is (not-any? realized? held)))))))

(deftest ^{:stratum 2} connections-past-the-cap-are-closed-unanswered-test
  (testing "given as many connections that send nothing as the server holds → one more is closed unanswered while they stay open"
    (with-gateway
      (fn [{:keys [host]} _]
        (let [held (vec (repeatedly server/most-connections #(connected host)))]
          (try
            (is (= "" (:answer (deref (stalling! host unsent-body (promise)) end-wait-ms :hung))))
            (is (every? open? held))
            (finally (run! #(.close ^Socket %) held))))))))

(deftest ^{:stratum 2} a-request-whose-head-never-ends-frees-its-place-test
  (testing "given a gateway that serves one request at once, held by a request whose head never ends → its connection closed unanswered at the head's timeout, and the next request answered"
    (with-gateway {:gateway/max-requests 1 :gateway/head-timeout-ms 500}
      (fn [gateway _]
        (is (= "" (:answer (deref (stalling! (:host gateway) unsent-head (promise)) end-wait-ms :hung))))
        (is (= 401 (next-status (:host gateway))))))))

(deftest ^{:stratum 2} an-answer-its-client-stops-taking-frees-its-place-test
  (doseq [[length tag] {"unstated" stub/endless "stated" stub/huge}]
    (testing (str "given a gateway that serves one request at once, held by a client that stops reading an answer of " length " length → the next request answered once the answer timeout passes")
      (with-gateway {:gateway/max-requests 1 :registry/answer-timeout-ms 500}
        (fn [gateway _]
          (let [credential (protocol/issue! gateway (scope))
                request (request-head credential "GET" (manifest-uri credential tag))]
            (with-open [_ (taking-one-byte! (:host gateway) request)]
              (is (= 401 (next-status (:host gateway)))))))))))

(deftest ^{:stratum 2} a-registry-that-sends-no-headers-is-reported-test
  (testing "given a registry that never answers a request whose body is whole → 502 once the answer timeout passes, though the head's has too"
    (with-gateway {:registry/answer-timeout-ms 500 :gateway/head-timeout-ms 100}
      (fn [gateway _]
        (let [credential (protocol/issue! gateway (scope))
              uri (manifest-uri credential stub/silent)]
          (is (= 502 (.statusCode (http/send! credential "GET" uri)))))))))

(deftest ^{:stratum 2} writes-to-clients-that-read-nothing-end-at-the-timeout-test
  (testing "given more clients that read none of an answer of stated length than there are carriers of virtual threads, over real sockets → each copy ends at the timeout, as its thread is interrupted"
    (let [timer (forward/timer)
          executor (Executors/newVirtualThreadPerTaskExecutor)
          copies (vec (repeatedly (inc carriers) promise))
          served (atom -1)
          server (doto (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
                   (.createContext "/" (reify HttpHandler
                                         (handle [_ exchange] (deliver (copies (swap! served inc)) (copied-into! timer exchange)))))
                   (.setExecutor executor)
                   (.start))
          sockets (mapv (fn [_] (never-reading! server)) copies)
          until (+ (System/currentTimeMillis) hang-ms)]
      (try
        (is (= (repeat (count copies) :cut-off)
               (mapv #(deref % (max 0 (- until (System/currentTimeMillis))) :hung) copies)))
        (finally (run! #(.close ^Socket %) sockets) (.stop server 0) (.shutdownNow executor) (.shutdownNow timer))))))

(deftest ^{:stratum 2} a-registry-that-does-not-answer-is-reported-test
  (doseq [[situation break!] {"stopped" stopped "taking another password" taking-another-password}]
    (testing (str "given a registry " situation " → unavailable, and 502 to the client")
      (let [registry (stub/registry!)
            gateway (core/start! (break! registry) #(Instant/now))]
        (try
          (is (= :unavailable (:anomaly/type (protocol/probe gateway))))
          (is (= [:status 502] (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))]
                                 (image/push! credential (str prefix "app")))))
          (finally (core/stop! gateway) ((:stop! registry))))))))

(deftest ^{:stratum 2} checks-of-the-port-pass-test
  (testing "given the gateway in front of a registry → every check of the port passes"
    (let [running (atom [])]
      (try
        (is (= [] (remove (comp #{:check/passed} :check/outcome)
                          (registry-scope/run-conformance {:make-target (partial target running)}))))
        (finally (run! #(%) @running))))))

(deftest ^{:stratum 2} layers-arrive-whole-test
  (with-gateway
    (fn [gateway registry]
      (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
            content (byte-array (take layer-bytes (cycle (range -100 100))))
            uploaded (image/upload! credential (str prefix "app") content)
            blob (str "http://" (:host gateway) (header uploaded "Location"))]
        (testing "given a layer → it is stored whole, and its address is on the gateway"
          (is (= 201 (.statusCode uploaded)))
          (is (Arrays/equals content ^bytes (.body (http/send! credential "GET" blob)))))
        (testing "given a HEAD request → the layer's length, and no body"
          (let [answer (http/send! credential "HEAD" blob)]
            (is (= [200 (str layer-bytes) 0]
                   [(.statusCode answer) (header answer "Content-Length") (count (.body answer))]))))
        (testing "given a run's requests → the registry sees the gateway's password alone"
          (is (= #{[stub/password]} (set (map #(vec (get % "authorization")) @(:seen registry))))))))))

(deftest ^{:stratum 2} layers-of-unstated-length-arrive-test
  (testing "given a layer sent in chunks, as image clients do, then finished → it is stored"
    (with-gateway
      (fn [gateway _]
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              content (.getBytes "chunked layer" "UTF-8")
              uri (http/uri-of (str prefix "app"))
              next-of (fn [answer] (str "http://" (:host gateway) (header answer "Location")))
              begun (http/send! credential "POST" (str uri "/blobs/uploads/"))
              sent (http/send! credential "PATCH" (next-of begun) (ByteArrayInputStream. content))
              ended (http/send! credential "PUT" (str (next-of sent) "&digest=" (http/digest-of content)))]
          (is (= [202 202 201] (map #(.statusCode %) [begun sent ended])))
          (is (Arrays/equals content ^bytes (.body (http/send! credential "GET" (next-of ended))))))))))

(deftest ^{:stratum 2} manifest-types-pass-both-ways-test
  (testing "given a manifest's type, and the types a client takes → each reaches the other side"
    (with-gateway
      (fn [gateway registry]
        (let [credential (protocol/issue! gateway (scope))
              uri (manifest-uri credential "latest")
              pushed (http/send! credential "PUT" uri (.getBytes "{}") [["Content-Type" "application/a+json"]])
              pulled (http/send! credential "GET" uri nil [["Accept" "application/a+json"] ["Accept" "application/b+json"]])]
          (is (= [201 "application/a+json"] [(.statusCode pushed) (header pulled "Content-Type")]))
          (is (= ["application/a+json" "application/b+json"] (vec (get (peek @(:seen registry)) "accept")))))))))

(deftest ^{:stratum 2} an-encoded-manifest-stays-encoded-and-says-so-test
  (testing "given a compressed manifest → the client gets the same bytes, and the header that says how to read them"
    (with-gateway
      (fn [gateway _]
        (let [credential (protocol/issue! gateway (scope))
              uri (manifest-uri credential "latest")
              compressed (gzipped "{}")
              _ (http/send! credential "PUT" uri compressed [["Content-Type" "application/a+json"] ["Content-Encoding" "gzip"]])
              pulled (http/send! credential "GET" uri)]
          (is (= "gzip" (header pulled "Content-Encoding")))
          (is (Arrays/equals ^bytes compressed ^bytes (.body pulled))))))))

(deftest ^{:stratum 2} a-busy-registry-says-how-long-to-wait-test
  (testing "given a registry that had too many requests → the client learns that, how long to wait, and the registry's warning"
    (with-gateway
      (fn [gateway _]
        (let [credential (protocol/issue! gateway (scope))
              answer (http/send! credential "GET" (manifest-uri credential stub/busy))]
          (is (= 429 (.statusCode answer)))
          (is (= stub/waiting (into {} (map (juxt identity (partial header answer))) (keys stub/waiting)))))))))

(deftest ^{:stratum 2} an-answer-that-breaks-off-is-not-whole-test
  (testing "given a registry that stops half way → the client gets an error"
    (with-gateway
      (fn [gateway _]
        (let [credential (protocol/issue! gateway (scope))
              uri (manifest-uri credential stub/broken-off)]
          (is (thrown? IOException (http/send! credential "GET" uri))))))))

(deftest ^{:stratum 2} an-address-in-use-is-an-anomaly-test
  (testing "given a port another gateway serves → an anomaly"
    (with-gateway
      (fn [{:keys [host]} registry]
        (is (anomaly/anomaly? (core/start! (assoc (options registry) :gateway/port (parse-long (re-find #"\d+$" host)))
                                           #(Instant/now))))))))

(deftest ^{:stratum 2} a-stopped-gateway-issues-nothing-test
  (testing "given a gateway that has stopped → no credential, and no probe"
    (with-gateway
      (fn [gateway _]
        (core/stop! gateway)
        (is (= [:unavailable :unavailable]
               (map :anomaly/type [(protocol/issue! gateway (scope)) (protocol/probe gateway)])))))))

(use-fixtures :once gateway-first)
