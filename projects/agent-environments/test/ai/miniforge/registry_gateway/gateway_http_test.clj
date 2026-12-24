;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.gateway-http-test
  "The gateway over HTTP, in front of a registry that takes one password."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-gateway.core :as core]
   [ai.miniforge.registry-gateway.http-fixture :as http]
   [ai.miniforge.registry-gateway.image-fixture :as image]
   [ai.miniforge.registry-gateway.registry-stub :as stub]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io ByteArrayInputStream IOException]
   [java.net InetSocketAddress Socket SocketTimeoutException URI]
   [java.time Instant]
   [java.util Arrays Base64]))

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

(defn- ^{:stratum 0} read-after-pause
  "What a client gets that asks for `uri` as `credential` and reads nothing
   for `ms`: `:whole` for the whole answer, `:cut-off` for less, and
   `:hung` when nothing ends it. Its socket takes almost nothing in flight."
  [uri {:credential/keys [username secret]} ms]
  (let [at (URI/create uri)
        login (.encodeToString (Base64/getEncoder) (.getBytes (str username ":" secret) "UTF-8"))
        request (str "GET " (.getPath at) " HTTP/1.1\r\nHost: " (.getHost at) ":" (.getPort at)
                     "\r\nAuthorization: Basic " login "\r\nConnection: close\r\n\r\n")]
    (with-open [socket (doto (Socket.) (.setReceiveBufferSize 1024) (.setSoTimeout 10000)
                         (.connect (InetSocketAddress. (.getHost at) (.getPort at))))]
      (doto (.getOutputStream socket) (.write (.getBytes request "UTF-8")) (.flush))
      (Thread/sleep (long ms))
      (try+
        (if (< (count (.readAllBytes (.getInputStream socket))) stub/large-bytes) :cut-off :whole)
        (catch SocketTimeoutException _ :hung)
        (catch IOException _ :cut-off)))))

(defn- ^{:stratum 0} token-refused
  [host scope]
  (http/outcome (http/send! nil "GET" (str "http://" host "/v2/token?scope=" (:scope/run-id scope)))))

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

(deftest ^{:stratum 1} a-client-that-stops-reading-is-cut-off-test
  (testing "given a client that stops reading a large answer → the gateway closes its connection once the answer timeout passes"
    (let [registry (stub/registry!)
          gateway (core/start! (assoc (options registry) :registry/answer-timeout-ms 500) #(Instant/now))]
      (try
        (let [{:credential/keys [prefix] :as credential} (protocol/issue! gateway (scope))]
          (is (= :cut-off (read-after-pause (str (http/uri-of (str prefix "app")) "/manifests/" stub/large) credential 2000))))
        (finally (core/stop! gateway) ((:stop! registry)))))))

;------------------------------------------------------------------------------ Layer 2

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
