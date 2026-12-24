;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.interface-test
  "What a gateway is started with, and how it names the registry's
   addresses, without serving: HTTP runs are agent-environments project
   tests."
  (:require
   [ai.miniforge.registry-gateway.forward :as forward]
   [ai.miniforge.registry-gateway.interface :as sut]
   [ai.miniforge.registry-gateway.options :as options]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.net.http HttpRequest HttpRequest$BodyPublishers]
   [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} asked
  "The request `options` would send for `target`."
  ^HttpRequest [options target]
  (forward/request-to (options/resolved options) "GET" target (HttpRequest$BodyPublishers/noBody) []))

(deftest ^{:stratum 0} options-that-are-not-valid-start-nothing-test
  (doseq [[given options] [["no registry" {}]
                           ["a registry with no scheme" {:registry/url "127.0.0.1:5000"}]
                           ["a timeout that is not a count" {:registry/url "http://127.0.0.1:5000" :registry/answer-timeout-ms 0}]
                           ["a port no host has" {:registry/url "http://127.0.0.1:5000" :gateway/port 70000}]]]
    (testing (str "given " given " → an invalid-input anomaly, before anything is served")
      (is (= :invalid-input (:anomaly/type (sut/start! options)))))))

(deftest ^{:stratum 0} a-page-link-leads-back-through-the-gateway-test
  (testing "given a Link to the next page on the registry's own address → the same page on the gateway"
    (is (= "</v2/app/tags/list?last=b&n=2>; rel=\"next\""
           (forward/links-on-gateway "<http://127.0.0.1:5000/v2/app/tags/list?last=b&n=2>; rel=\"next\""))))
  (testing "given a Link the gateway already serves → it is unchanged"
    (is (= "</v2/app/referrers/sha256:ab?n=1>; rel=\"next\""
           (forward/links-on-gateway "</v2/app/referrers/sha256:ab?n=1>; rel=\"next\"")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-registry-is-asked-at-its-own-root-test
  (testing "given a registry URL ending in a slash → the request names /v2/, not //v2/"
    (is (= "http://127.0.0.1:5000/v2/" (str (.uri (asked {:registry/url "http://127.0.0.1:5000/"} "/v2/"))))))
  (testing "given no timeouts → the shipped ones; given one → it replaces the shipped one"
    (is (= (Duration/ofMinutes 15) (.get (.timeout (asked {:registry/url "http://127.0.0.1:5000"} "/v2/")))))
    (is (= (Duration/ofSeconds 2)
           (.get (.timeout (asked {:registry/url "http://127.0.0.1:5000" :registry/answer-timeout-ms 2000} "/v2/")))))))
