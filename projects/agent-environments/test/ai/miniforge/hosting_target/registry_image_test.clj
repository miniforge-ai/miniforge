;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-image-test
  "What the suite's registry client makes of answers that a registry should
   not give, or gives only in part. Project tests: they wait on servers."
  (:require
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.hosting-target.registry-image :as sut]
   [ai.miniforge.registry-gateway.registry-stub :as stub]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [com.sun.net.httpserver HttpHandler HttpServer]
   [java.net InetSocketAddress]
   [java.util.concurrent TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} short-deadline
  "Limits under which a client soon gives up on an answer."
  (delay {:registry-client/deadline-ms 200}))

(def ^{:private true :stratum 0} oci-manifest
  "The header that says a body is an OCI manifest."
  ["Content-Type" "application/vnd.oci.image.manifest.v1+json"])

(defn- ^{:stratum 0} with-registry
  "Call `f` with a stand-in registry, then stop it."
  [f]
  (let [{:keys [stop!] :as registry} (stub/registry!)]
    (try (f registry) (finally (stop!)))))

(defn- ^{:stratum 0} with-uploads-at
  "Call `f` with the URL of a server that begins every upload with a place
   at `location`, then stop it."
  [location f]
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)]
    (.createContext server "/" (reify HttpHandler
                                 (handle [_ exchange]
                                   (.set (.getResponseHeaders exchange) "Location" location)
                                   (.sendResponseHeaders exchange 202 -1)
                                   (.close exchange))))
    (.start server)
    (try (f (str "http://127.0.0.1:" (.getPort (.getAddress server))))
         (finally (.stop server 0)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} another-origin-gets-no-login-test
  (testing "given a registry that takes uploads at another origin → the content goes there as bytes, without the login"
    (with-registry
      (fn [{:keys [url seen]}]
        (with-uploads-at (str url "/v2/app/blobs/uploads/1")
          (fn [front]
            (is (= registry-scope/access-refused (sut/push-at! stub/owner (http/uri-at front "app"))))
            (is (= [[nil ["application/octet-stream"]]] (map (juxt #(get % "authorization") #(get % "content-type")) @seen)))))))))

(deftest ^{:stratum 1} other-bytes-are-no-image-test
  (doseq [[given path headers] [["manifest" "/manifests/latest" [oci-manifest]]
                                ["blob" (str "/blobs/" (http/digest-of (.getBytes "{}"))) nil]]]
    (testing (str "given a registry that answers 200 with another " given " than was pushed → the pull is neither allowed nor refused")
      (with-registry
        (fn [{:keys [host url]}]
          (let [repository (str host "/app")]
            (is (= [registry-scope/access-granted registry-scope/access-granted]
                   [(sut/push! stub/owner repository) (sut/pull stub/owner repository)]))
            (http/send! stub/owner "PUT" (str (http/uri-at url "app") path) (.getBytes "other") headers)
            (is (= :other-content (sut/pull stub/owner repository)))))))))

(deftest ^{:stratum 1} an-answer-that-does-not-come-is-given-up-test
  (doseq [[given manifest] [["never answers" stub/silent] ["stops in the middle of an answer" stub/stalled]]]
    (testing (str "given a registry that " given " → the request throws once its deadline has passed")
      (with-registry
        (fn [{:keys [url]}]
          (with-redefs [http/limits short-deadline]
            (is (thrown? TimeoutException (http/send! stub/owner "GET" (str (http/uri-at url "app") "/manifests/" manifest))))))))))

(use-fixtures :once stub/gateway-first)
