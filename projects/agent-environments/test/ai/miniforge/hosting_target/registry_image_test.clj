;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-image-test
  "What the suite's registry client makes of answers that a registry should
   not give, or gives only in part. Project tests: they wait on servers."
  (:require
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.hosting-target.registry-image :as sut]
   [ai.miniforge.hosting-target.registry-limits :as registry-limits]
   [ai.miniforge.registry-gateway.registry-stub :as stub]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
   [java.io IOException]
   [java.net InetSocketAddress]
   [java.util.concurrent TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} short-deadline
  "Limits under which a client soon gives up on an answer."
  {:registry-client/deadline-ms 200 :registry-client/answer-bytes 100})

(def ^{:private true :stratum 0} few-bytes
  "Limits under which a client takes four bytes, in time enough for more."
  {:registry-client/deadline-ms 20000 :registry-client/answer-bytes 4})

(def ^{:private true :stratum 0} oci-manifest
  "The header that says a body is an OCI manifest."
  ["Content-Type" "application/vnd.oci.image.manifest.v1+json"])

(defn- ^{:stratum 0} with-registry
  "Call `f` with a stand-in registry, then stop it."
  [f]
  (let [{:keys [stop!] :as registry} (stub/registry!)]
    (try (f registry) (finally (stop!)))))

(defn- ^{:stratum 0} asked
  "What a request to a registry asks it to do."
  [^HttpExchange exchange]
  (let [path (.getPath (.getRequestURI exchange))]
    [(keyword (str/lower-case (.getRequestMethod exchange))) (if (str/includes? path "/manifests/") :manifest :blob)]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-answers
  "Call `f` with the URL of a server that gives each request the status in
   `answers` for what it asks, and `location`, then stop it."
  [answers location f]
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)]
    (.createContext server "/" (reify HttpHandler
                                 (handle [_ exchange]
                                   (when location (.set (.getResponseHeaders exchange) "Location" location))
                                   (.sendResponseHeaders exchange (get answers (asked exchange)) -1)
                                   (.close exchange))))
    (.start server)
    (try (f (str "http://127.0.0.1:" (.getPort (.getAddress server))))
         (finally (.stop server 0)))))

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
            (is (= #{:other-content registry-scope/access-granted} (set (sut/pull stub/owner repository))))))))))

(deftest ^{:stratum 1} an-answer-that-does-not-come-is-given-up-test
  (doseq [[given manifest] [["never answers" stub/silent] ["stops in the middle of an answer" stub/stalled]]]
    (testing (str "given a registry that " given " → the request throws once its deadline has passed")
      (with-registry
        (fn [{:keys [url]}]
          (with-redefs [registry-limits/limits short-deadline]
            (is (thrown? TimeoutException (http/send! stub/owner "GET" (str (http/uri-at url "app") "/manifests/" manifest))))))))))

(deftest ^{:stratum 1} an-answer-that-is-too-long-is-given-up-test
  (with-registry
    (fn [{:keys [url]}]
      (let [manifest #(str (http/uri-at url "app") "/manifests/" %)]
        (http/send! stub/owner "PUT" (manifest "short") (.getBytes "four"))
        (with-redefs [registry-limits/limits few-bytes]
          (testing "given an answer as long as the client takes → it is read whole"
            (is (= "four" (String. ^bytes (.body (http/send! stub/owner "GET" (manifest "short")))))))
          (doseq [[given endless] [["states its length" stub/huge] ["states none" stub/endless]]]
            (testing (str "given a longer one that " given " → the request throws, long before its deadline")
              (is (thrown-with-msg? IOException #"longer than 4 bytes" (http/send! stub/owner "GET" (manifest endless)))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} another-origin-gets-no-login-test
  (doseq [[given begun received] [["says an upload began → the content goes there as bytes, without the login" 202 [[nil ["application/octet-stream"]]]]
                                  ["does not say so → nothing goes there" 200 []]]]
    (testing (str "given a registry that names a place for uploads at another origin, and " given)
      (with-registry
        (fn [{:keys [url seen]}]
          (with-answers {[:post :blob] begun [:put :manifest] 201} (str url "/v2/app/blobs/uploads/1")
            (fn [front]
              (sut/push-at! stub/owner (http/uri-at front "app"))
              (is (= received (map (juxt #(get % "authorization") #(get % "content-type")) @seen))))))))))

(deftest ^{:stratum 2} an-attempt-in-part-is-neither-allowed-nor-refused-test
  (let [refused registry-scope/access-refused
        pushes [["refuses it all" {[:post :blob] 403 [:put :manifest] 401} nil refused]
                ["does it all" {[:post :blob] 202 [:put :blob] 201 [:put :manifest] 201} "1" registry-scope/access-granted]
                ["refuses the manifest alone" {[:post :blob] 202 [:put :blob] 201 [:put :manifest] 403} "1" nil]
                ["refuses the blob alone" {[:post :blob] 403 [:put :manifest] 201} nil nil]
                ["refuses the blob once its upload began" {[:post :blob] 202 [:put :blob] 403 [:put :manifest] 403} "1" nil]
                ["gives no place for the upload" {[:post :blob] 202 [:put :manifest] 201} nil nil]
                ["gives a place, but not as an upload that began" {[:post :blob] 200 [:put :blob] 201 [:put :manifest] 201} "1" nil]
                ["does not say that it made the blob" {[:post :blob] 202 [:put :blob] 202 [:put :manifest] 201} "1" nil]
                ["does not say that it made the manifest" {[:post :blob] 202 [:put :blob] 201 [:put :manifest] 202} "1" nil]]
        pulls [["refuses it all" {[:get :manifest] 401 [:get :blob] 403} nil refused]
               ["refuses the manifest alone" {[:get :manifest] 403 [:get :blob] 200} nil nil]
               ["refuses the blob alone" {[:get :manifest] 200 [:get :blob] 403} nil nil]]]
    (doseq [[attempt! cases] [[sut/push! pushes] [sut/pull pulls]]
            [given answers location expected] cases]
      (testing (str "given a registry that " given " → that counts as " (or expected "neither"))
        (with-answers answers location
          (fn [url]
            (is (= expected (#{registry-scope/access-granted refused}
                             (attempt! nil (str (str/replace url "http://" "") "/app")))))))))))

(use-fixtures :once stub/gateway-first)
