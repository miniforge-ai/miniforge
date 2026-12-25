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
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
   [java.io ByteArrayInputStream ByteArrayOutputStream InputStream IOException]
   [java.net InetSocketAddress Socket SocketTimeoutException URI]
   [java.time Instant]
   [java.util Arrays]
   [java.util.concurrent Executors]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} layer-bytes
  "The size of a layer that does not fit in one buffer."
  (* 3 1024 1024))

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

(def ^{:private true :stratum 0} carriers
  "How many platform threads carry virtual ones, as the JDK counts them."
  (Integer/getInteger "jdk.virtualThreadScheduler.parallelism" (.availableProcessors (Runtime/getRuntime))))

(def ^{:private true :stratum 0} unread-bytes
  "The stated length of an answer that its client reads none of: past what
   any connection holds in flight."
  (* 1024 1024 1024))

(defn- ^{:stratum 0} endless
  "A body that never ends. A proxy takes every arity of `read` from one fn,
   so each is given."
  ^InputStream []
  (proxy [InputStream] []
    (read ([] 0) ([^bytes buffer] (alength buffer)) ([_ _ length] length))))

(defn- ^{:stratum 0} never-reading!
  "A client of `server` that asks for its root over a socket that holds
   almost nothing, and reads none of the answer."
  ^Socket [^HttpServer server]
  (let [socket (doto (Socket.) (.setReceiveBufferSize 1024) (.connect (.getAddress server)))]
    (doto (.getOutputStream socket) (.write (.getBytes "GET / HTTP/1.1\r\nHost: here\r\n\r\n" "UTF-8")) (.flush))
    socket))

(def ^{:private true :stratum 0} unsent-head
  "A request whose head never ends."
  "GET /v2/ HTTP/1.1\r\nHost: he")

(def ^{:private true :stratum 0} unsent-body
  "A request with no credential that declares a body it never sends."
  "POST /v2/app/blobs/uploads/ HTTP/1.1\r\nHost: here\r\nContent-Length: 10\r\n\r\n")

(defn- ^{:stratum 0} token-refused
  [host scope]
  (http/outcome (http/send! nil "GET" (str "http://" host "/v2/token?scope=" (:scope/run-id scope)))))

(defn- ^{:stratum 0} stalling!
  "A client of the gateway at `host` that sends `request`, delivers
   `answered` at the first byte back, and reads to the end, or to a reset.
   The future gives what it read and when it ended, or `:hung` if nothing
   comes for 10 s."
  [host ^String request answered]
  (let [[address port] (str/split host #":")
        socket (doto (Socket. ^String address (int (parse-long port))) (.setSoTimeout 10000))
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

(defn- ^{:stratum 0} status-or-refused
  "The status of a request with no credential to the gateway at `host`, or
   nil when its connection is closed, as while every place is taken."
  [host]
  (try+ (.statusCode (http/send! nil "GET" (str "http://" host "/v2/")))
        (catch IOException _ (Thread/sleep 20) nil)))

(defn- ^{:stratum 0} upload-request
  "A request with `credential` that begins an upload to `repository` and
   declares a body it never sends."
  [credential repository]
  (str "POST " (.getRawPath (URI/create (str (http/uri-of repository) "/blobs/uploads/"))) " HTTP/1.1\r\nHost: here\r\n"
       "Authorization: " (http/authorization credential) "\r\nContent-Length: 10\r\n\r\n"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-gateway
  "`(f gateway registry)` with both running."
  [f]
  (let [registry (stub/registry!)
        gateway (core/start! (options registry) #(Instant/now))]
    (try
      (f gateway registry)
      (finally (core/stop! gateway) ((:stop! registry))))))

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

(deftest ^{:stratum 1} an-answer-that-stalls-ends-at-the-answer-timeout-test
  (testing "given a registry that sends its headers and then nothing → the client gets an error once the answer timeout passes"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :registry/answer-timeout-ms 500) #(Instant/now))]
      (try
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              uri (str (http/uri-of (str prefix "app")) "/manifests/" stub/stalled)
              pulled (future (try+ (http/send! credential "GET" uri) :whole (catch IOException _ :broken)))]
          (is (= :broken (deref pulled 10000 :hung))))
        (finally (core/stop! gateway) ((:stop! registry)))))))

(defn- ^{:stratum 1} copied-into!
  "How a copy of an endless body into `exchange`, as an answer of
   `unread-bytes`, ends: `:cut-off` at the timeout, `:whole`, or the
   test's own error. It is stopped as the gateway stops one."
  [timer ^HttpExchange exchange]
  (.sendResponseHeaders exchange 200 unread-bytes)
  (try+
    (forward/within! timer 200 #(io/copy (endless) (.getResponseBody exchange)) (partial forward/abort! exchange))
    :whole
    (catch IOException _ :cut-off)
    ;; Returned, so the assertion shows it, where a throw would read as hung.
    (catch Throwable e e)))

(deftest ^{:stratum 1} requests-whose-bodies-never-come-end-at-the-timeout-test
  (testing "given more clients than carriers of virtual threads that send no credential and declare a body they never send → each is refused, its connection closed at the answer timeout, and a request in the meantime is answered first"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :registry/answer-timeout-ms 1000 :gateway/max-requests (+ 2 carriers))
                               #(Instant/now))]
      (try
        (let [answered (vec (repeatedly (inc carriers) promise))
              clients (mapv (partial stalling! (:host gateway) unsent-body) answered)
              _ (run! #(deref % 10000 nil) answered)
              asked (http/send! nil "GET" (str "http://" (:host gateway) "/v2/"))
              meanwhile (System/nanoTime)
              ends (mapv #(deref % 15000 :hung) clients)]
          (is (not-any? #{:hung} ends))
          (is (every? #(str/starts-with? (str (:answer %)) "HTTP/1.1 401") ends))
          (is (every? #(str/includes? (str (:answer %)) "Connection: close") ends))
          (is (= 401 (.statusCode asked)))
          (is (every? #(< meanwhile (get % :ended Long/MIN_VALUE)) ends)))
        (finally (core/stop! gateway) ((:stop! registry)))))))

(deftest ^{:stratum 1} an-admitted-upload-whose-body-never-comes-ends-test
  (testing "given a credential and a declared body that never comes, to a registry that waits for it → the connection closed unanswered once the answer timeout passes"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :registry/answer-timeout-ms 1000) #(Instant/now))]
      (try
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              ended (deref (stalling! (:host gateway) (upload-request credential (str prefix "app")) (promise)) 15000 :hung)]
          (is (= "" (:answer ended))))
        (finally (core/stop! gateway) ((:stop! registry)))))))

(deftest ^{:stratum 1} requests-past-the-limit-are-closed-unanswered-test
  (testing "given as many held requests as the gateway serves at once → one more connection is closed unanswered while they are held"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :gateway/max-requests 2 :registry/answer-timeout-ms 30000) #(Instant/now))]
      (try
        (let [answered (vec (repeatedly 2 promise))
              held (mapv (partial stalling! (:host gateway) unsent-body) answered)
              _ (run! #(deref % 10000 nil) answered)
              past (deref (stalling! (:host gateway) unsent-body (promise)) 15000 :hung)]
          (is (= "" (:answer past)))
          (is (not-any? realized? held)))
        (finally (core/stop! gateway) ((:stop! registry)))))))

(deftest ^{:stratum 1} a-request-whose-head-never-ends-frees-its-place-test
  (testing "given a gateway that serves one request at once, held by a request whose head never ends → its connection closed unanswered at the head's timeout, and the next request answered"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :gateway/max-requests 1 :gateway/head-timeout-ms 500) #(Instant/now))]
      (try
        (is (= "" (:answer (deref (stalling! (:host gateway) unsent-head (promise)) 15000 :hung))))
        (is (= 401 (first (drop-while nil? (repeatedly 100 #(status-or-refused (:host gateway)))))))
        (finally (core/stop! gateway) ((:stop! registry)))))))

(deftest ^{:stratum 1} a-registry-that-sends-no-headers-is-reported-test
  (testing "given a registry that never answers a request whose body is whole → 502 once the answer timeout passes, though the head's has too"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :registry/answer-timeout-ms 500 :gateway/head-timeout-ms 100) #(Instant/now))]
      (try
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              uri (str (http/uri-of (str prefix "app")) "/manifests/" stub/silent)]
          (is (= 502 (.statusCode (http/send! credential "GET" uri)))))
        (finally (core/stop! gateway) ((:stop! registry)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} writes-to-clients-that-read-nothing-end-at-the-timeout-test
  (testing "given more clients that read none of an answer of stated length than there are carriers of virtual threads, over real sockets → each copy ends at the timeout, as the exchange is closed"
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
          until (+ (System/currentTimeMillis) 10000)]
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
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              uri (str (http/uri-of (str prefix "app")) "/manifests/latest")
              pushed (http/send! credential "PUT" uri (.getBytes "{}") [["Content-Type" "application/a+json"]])
              pulled (http/send! credential "GET" uri nil [["Accept" "application/a+json"] ["Accept" "application/b+json"]])]
          (is (= [201 "application/a+json"] [(.statusCode pushed) (header pulled "Content-Type")]))
          (is (= ["application/a+json" "application/b+json"] (vec (get (peek @(:seen registry)) "accept")))))))))

(deftest ^{:stratum 2} an-answer-that-breaks-off-is-not-whole-test
  (testing "given a registry that stops half way → the client gets an error"
    (with-gateway
      (fn [gateway _]
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))
              uri (str (http/uri-of (str prefix "app")) "/manifests/" stub/broken-off)]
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
