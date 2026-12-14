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
(ns ai.miniforge.llm.proxy-tls-integration-test
  "The probe's connection to an `https://` proxy, whose certificate must be
   trusted and name it. keytool makes the certificate, which takes too long
   for the component's own tests."
  (:require
   [ai.miniforge.llm.network-health :as sut]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io BufferedReader File IOException)
   (java.net InetAddress)
   (java.security KeyStore)
   (javax.net.ssl KeyManagerFactory SSLContext TrustManagerFactory)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private probe-url "https://api.anthropic.com/")

(def ^{:stratum 0} ^:private certified-name
  "The only name in the proxy's certificate."
  "localhost")

(def ^{:stratum 0} ^:private store-password "Of a key store that a test makes and deletes." "test-store")

(defn- ^{:stratum 0} open-tunnel!
  "Answer the one CONNECT that `server` accepts; nil when the client ends
   the handshake."
  [server]
  (try
    (with-open [socket (.accept ^java.net.ServerSocket server)]
      (let [in ^BufferedReader (io/reader (.getInputStream socket))]
        (dorun (take-while seq (repeatedly #(.readLine in)))))
      (doto (.getOutputStream socket)
        (.write (.getBytes "HTTP/1.1 200 Connection established\r\n\r\n"))
        (.flush)))
    (catch IOException _ nil)))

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
  (with-open [server (.createServerSocket (.getServerSocketFactory context) 0 1 (InetAddress/getLoopbackAddress))]
    (let [served (future (open-tunnel! server))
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
