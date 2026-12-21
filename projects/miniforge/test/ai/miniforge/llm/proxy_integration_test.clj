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
(ns ai.miniforge.llm.proxy-integration-test
  "The probe's connections to proxies, where they take longer than the
   component's own tests may: TLS, which the JVM sets up on first use, and
   http-kit's first request. An `https://` proxy's certificate must be
   trusted and name it; keytool makes the one these tests use."
  (:require
   [ai.miniforge.llm.network-health :as sut]
   [ai.miniforge.llm.proxy-connect :as proxy-connect]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io BufferedReader File InputStream IOException)
   (java.net InetAddress ServerSocket)
   (java.security KeyStore)
   (javax.net.ssl KeyManagerFactory SSLContext SSLException TrustManagerFactory)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private probe-url "https://api.anthropic.com/")

(def ^{:stratum 0} ^:private http-probe-url
  "A plain-http probe endpoint (the :ollama backend's)."
  "http://localhost:11434/api/version")

(def ^{:stratum 0} ^:private tunnel-target-url
  "A CONNECT target as `proxy-request-opts` gives it: the port named."
  "https://api.anthropic.com:443/")

(def ^{:stratum 0} ^:private tls-handshake-record
  "The first byte a TLS client sends."
  22)

(def ^{:stratum 0} ^:private tunnel-opened
  "A proxy's answer to a CONNECT it carries out."
  "HTTP/1.1 200 Connection established\r\n\r\n")

(def ^{:stratum 0} ^:private plain-ok
  "A bodiless answer that tells the client to close the connection."
  "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")

(def ^{:stratum 0} ^:private certified-name
  "The only name in the proxy's certificate."
  "localhost")

(def ^{:stratum 0} ^:private store-password "Of a key store that a test makes and deletes." "test-store")

(defn- ^{:stratum 0} request-head
  "The request line and headers read from `in`."
  [^InputStream in]
  (let [lines ^BufferedReader (io/reader in)]
    (vec (take-while seq (repeatedly #(.readLine lines))))))

(defn- ^{:stratum 0} first-byte [^InputStream in] (.read in))

(defn- ^{:stratum 0} answer-once!
  "Accept one connection on `server`, take what `read-request` reads from
   it, send `reply` and return what was read; nil when the client goes
   away first, as it does when it ends a TLS handshake."
  [^ServerSocket server read-request ^String reply]
  (try
    (with-open [socket (.accept server)]
      (let [request (read-request (.getInputStream socket))]
        (doto (.getOutputStream socket)
          (.write (.getBytes reply))
          (.flush))
        request))
    (catch IOException _ nil)))

(defn- ^{:stratum 0} loopback-server
  "A plain server on a free port of 127.0.0.1."
  ^ServerSocket []
  (ServerSocket. 0 1 (InetAddress/getByName "127.0.0.1")))

(defn- ^{:stratum 0} trusting
  "Call `f` while `context` is what a TLS client uses by default."
  [context f]
  (let [before (SSLContext/getDefault)]
    (SSLContext/setDefault context)
    (try (f)
         (finally (SSLContext/setDefault before)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} make-certificate!
  "Write a self-signed certificate for `certified-name`, and its key, to the
   key store `file`."
  [^File file]
  (let [{:keys [exit] :as result}
        (shell/sh (str (io/file (System/getProperty "java.home") "bin" "keytool")) "-genkeypair"
                  "-alias" "proxy" "-keyalg" "EC" "-dname" (str "CN=" certified-name)
                  "-ext" (str "san=dns:" certified-name) "-validity" "2"
                  "-storetype" "PKCS12" "-keystore" (str file) "-storepass" store-password)]
    (assert (zero? exit) result)))

(defn- ^{:stratum 1} context-of
  "A TLS context that serves the certificate in the key store `file`, and
   trusts it alone."
  ^SSLContext [^File file]
  (let [password (.toCharArray ^String store-password)
        store (KeyStore/getInstance file password)
        keys (doto (KeyManagerFactory/getInstance (KeyManagerFactory/getDefaultAlgorithm)) (.init store password))
        trust (doto (TrustManagerFactory/getInstance (TrustManagerFactory/getDefaultAlgorithm)) (.init store))]
    (doto (SSLContext/getInstance "TLS")
      (.init (.getKeyManagers keys) (.getTrustManagers trust) nil))))

(defn- ^{:stratum 1} probe-through
  "The probe's verdict through a TLS proxy with the certificate of `context`,
   asked for under the name `host`."
  [^SSLContext context host]
  (with-open [server (.createServerSocket (.getServerSocketFactory context) 0 1 (InetAddress/getByName host))]
    (let [served (future (answer-once! server request-head tunnel-opened))
          verdict (sut/probe-network probe-url {:env {"HTTPS_PROXY" (str "https://" host ":" (.getLocalPort server))}})]
      (deref served sut/default-probe-timeout-ms nil)
      verdict)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-https-proxy-must-show-a-trusted-certificate-of-its-own-test
  (let [file (File/createTempFile "proxy-certificate" ".p12")]
    (try
      (io/delete-file file)
      (make-certificate! file)
      (let [context (context-of file)]
        (testing "given a trusted certificate that names the proxy → the tunnel opens"
          (is (= :healthy (trusting context #(probe-through context certified-name)))))
        (testing "given a certificate that is not trusted → the probe cannot tell"
          (is (= :probe-untrusted (probe-through context certified-name))))
        (testing "given a trusted certificate for another name → the probe cannot tell"
          (is (= :probe-untrusted (trusting context #(probe-through context "127.0.0.1"))))))
      (finally (io/delete-file file true)))))

(deftest ^{:stratum 2} an-http-probe-asks-the-proxy-for-its-url-test
  (with-open [server (loopback-server)]
    (let [served (future (answer-once! server request-head plain-ok))
          verdict (sut/probe-network http-probe-url {:env {"HTTP_PROXY" (str "http://127.0.0.1:" (.getLocalPort server))}})]
      (is (= :healthy verdict))
      (is (= (str "HEAD " http-probe-url " HTTP/1.1") (first (deref served sut/default-probe-timeout-ms nil)))
          "the proxy is asked for the URL itself, with no tunnel"))))

(deftest ^{:stratum 2} an-https-proxy-is-asked-over-tls-test
  (with-open [server (loopback-server)]
    (let [served (future (answer-once! server first-byte plain-ok))
          response @(proxy-connect/request {:url tunnel-target-url
                                            :proxy-url (str "HTTPS://127.0.0.1:" (.getLocalPort server))
                                            :timeout sut/default-probe-timeout-ms})]
      (is (= tls-handshake-record (deref served sut/default-probe-timeout-ms nil)) "nothing is sent in the clear")
      (is (instance? SSLException (:error response)) "an answer that is not TLS is refused"))))
