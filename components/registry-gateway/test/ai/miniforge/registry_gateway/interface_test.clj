;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.interface-test
  "What a gateway is started with, and how it names the registry's
   addresses, without serving: HTTP runs are agent-environments project
   tests."
  (:require
   [ai.miniforge.registry-gateway.core :as core]
   [ai.miniforge.registry-gateway.forward :as forward]
   [ai.miniforge.registry-gateway.interface :as sut]
   [ai.miniforge.registry-gateway.options :as options]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io ByteArrayInputStream IOException OutputStream]
   [java.net.http HttpRequest HttpRequest$BodyPublishers]
   [java.time Duration]
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} asked
  "The request `options` would send for `target`."
  ^HttpRequest [options target]
  (forward/request-to (options/resolved options) "GET" target (HttpRequest$BodyPublishers/noBody) []))

(defn- ^{:stratum 0} not-taking
  "A client's stream that takes no more: each write waits until `released`
   counts down, then fails, as a write to a closed connection does."
  ^OutputStream [^CountDownLatch released]
  (proxy [OutputStream] []
    (write
      ([_] (.await released) (throw (IOException. "closed")))
      ([_ _ _] (.await released) (throw (IOException. "closed"))))))

(deftest ^{:stratum 0} options-that-are-not-valid-start-nothing-test
  (doseq [[given options] [["options that are not a map" :bad]
                           ["no registry" {}]
                           ["a registry with no scheme" {:registry/url "127.0.0.1:5000"}]
                           ["a timeout that is not a count" {:registry/url "http://127.0.0.1:5000" :registry/answer-timeout-ms 0}]
                           ["no time for a request's head" {:registry/url "http://127.0.0.1:5000" :gateway/head-timeout-ms 0}]
                           ["no request taken at once" {:registry/url "http://127.0.0.1:5000" :gateway/max-requests 0}]
                           ["more requests at once than a thread pool counts"
                            {:registry/url "http://127.0.0.1:5000" :gateway/max-requests (inc Integer/MAX_VALUE)}]
                           ["an empty address to listen on" {:registry/url "http://127.0.0.1:5000" :gateway/address ""}]
                           ["an empty host for clients" {:registry/url "http://127.0.0.1:5000" :gateway/host ""}]
                           ["a host for clients with a path" {:registry/url "http://127.0.0.1:5000" :gateway/host "gateway:5000/v2"}]
                           ["a host for clients with a slash after it" {:registry/url "http://127.0.0.1:5000" :gateway/host "gateway:5000/"}]
                           ["a host for clients that is not text" {:registry/url "http://127.0.0.1:5000" :gateway/host 5000}]
                           ["a port no host has" {:registry/url "http://127.0.0.1:5000" :gateway/port 70000}]
                           ["a registry host with a space in it" {:registry/url "http://host name"}]
                           ["a registry port that is not a number" {:registry/url "http://registry:bad"}]
                           ["a registry port no host has" {:registry/url "http://registry:70000"}]
                           ["a path under the registry's host, which the gateway does not serve" {:registry/url "http://registry/registry"}]
                           ["a login in the registry's URL" {:registry/url "http://user:secret@registry"}]
                           ["a registry login that ends in a line break, which no header carries"
                            {:registry/url "http://127.0.0.1:5000" :registry/authorization "Basic c2VjcmV0\n"}]]]
    (testing (str "given " given " → an invalid-input anomaly, before anything is served")
      (is (= :invalid-input (:anomaly/type (sut/start! options)))))))

(deftest ^{:stratum 0} a-host-for-clients-is-kept-as-given-test
  (doseq [host ["gateway.example" "gateway:5000" "[::1]:5000"]]
    (testing (str "given " host " → kept")
      (is (= host (:gateway/host (options/resolved {:registry/url "http://127.0.0.1:5000" :gateway/host host})))))))

(deftest ^{:stratum 0} an-address-is-advertised-as-a-client-names-it-test
  (testing "given an IPv6 address → in brackets; given one in brackets already, or an IPv4 one → as it is"
    (is (= ["[::1]:5000" "[::1]:5000" "127.0.0.1:5000"] (mapv #(core/advertised % 5000) ["::1" "[::1]" "127.0.0.1"])))))

(deftest ^{:stratum 0} a-page-link-leads-back-through-the-gateway-test
  (testing "given a Link to the next page on the registry's own address → the same page on the gateway"
    (is (= "</v2/app/tags/list?last=b&n=2>; rel=\"next\""
           (forward/links-on-gateway "<http://127.0.0.1:5000/v2/app/tags/list?last=b&n=2>; rel=\"next\""))))
  (testing "given a Link the gateway already serves → it is unchanged"
    (is (= "</v2/app/referrers/sha256:ab?n=1>; rel=\"next\""
           (forward/links-on-gateway "</v2/app/referrers/sha256:ab?n=1>; rel=\"next\"")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-client-that-stops-taking-a-body-is-cut-off-test
  (testing "given a client that takes nothing more → the copy ends at its timeout, as the write is aborted"
    (let [timer (forward/timer)
          released (CountDownLatch. 1)
          body (ByteArrayInputStream. (byte-array 65536))
          copied (future (try+ (forward/within! timer 20 #(io/copy body (not-taking released)) #(.countDown released))
                               :whole
                               (catch IOException _ :cut-off)))]
      (try
        (is (= :cut-off (deref copied 1000 :hung)))
        (finally (.countDown released) (.shutdownNow timer) (.awaitTermination timer 1 TimeUnit/SECONDS))))))

(deftest ^{:stratum 1} a-registry-is-asked-at-its-own-root-test
  (testing "given a registry URL ending in a slash → the request names /v2/, not //v2/"
    (is (= "http://127.0.0.1:5000/v2/" (str (.uri (asked {:registry/url "http://127.0.0.1:5000/"} "/v2/"))))))
  (testing "given no timeouts → the shipped ones; given one → it replaces the shipped one"
    (is (= (Duration/ofMinutes 15) (.get (.timeout (asked {:registry/url "http://127.0.0.1:5000"} "/v2/")))))
    (is (= (Duration/ofSeconds 2)
           (.get (.timeout (asked {:registry/url "http://127.0.0.1:5000" :registry/answer-timeout-ms 2000} "/v2/")))))))
