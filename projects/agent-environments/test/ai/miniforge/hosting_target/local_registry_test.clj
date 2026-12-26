;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local-registry-test
  "The local registry adapter over HTTP, in front of a registry that takes
   one password."
  (:require
   [ai.miniforge.hosting-target.local-registry :as sut]
   [ai.miniforge.registry-gateway.interface :as gateway]
   [ai.miniforge.registry-gateway.registry-stub :as stub]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} soon-ms
  "How far off the expiry is that a test waits out."
  20)

(defn- ^{:stratum 0} with-registry
  "Call `f` with settings for a registry whose login is in a file, then
   stop it and every gateway started over it."
  [login f]
  (let [registry (stub/registry!)
        start! gateway/start!
        started (atom [])]
    (try
      (fs/with-temp-dir [directory {}]
        (let [file (str (fs/path directory "login"))]
          (spit file login)
          (with-redefs [gateway/start! #(let [started-one (start! %)] (swap! started conj started-one) started-one)]
            (f {:registry/url (str (:url registry) "/") :registry/login-file file}))))
      (finally (run! gateway/stop! @started) ((:stop! registry))))))

(defn- ^{:stratum 0} outcomes
  "The checks' results on the adapter with `settings`, by outcome. The
   target lacks its wait for an expiry, which takes half a minute."
  [settings]
  (let [{:keys [make-target]} (sut/image-registry settings nil)
        results (registry-scope/run-conformance {:make-target #(dissoc (make-target) :await-expiry!)})]
    (update-vals (group-by :check/outcome results) #(set (map :check/id %)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-gateway-passes-in-front-of-a-registry-test
  (testing "given the registry's login → every check passes but the one whose hook the test took away"
    (with-registry "gateway:only\n"
      (fn [settings]
        (let [{:check/keys [passed failed unrun]} (outcomes settings)]
          (is (nil? failed))
          (is (= #{:check/expired-credential-refused} unrun))
          (is (= 10 (count passed))))))))

(deftest ^{:stratum 1} a-registry-that-refuses-the-gateway-fails-test
  (testing "given a login the registry does not take → no credential reaches it, and those checks fail"
    (with-registry "gateway:other"
      (fn [settings]
        (let [failed (:check/failed (outcomes settings))]
          (is (every? failed [:check/probe-answers :check/own-prefix-allowed :check/revoked-credential-refused])))))))

(deftest ^{:stratum 1} an-expiry-is-waited-out-test
  (testing "given a credential about to expire, and one that has → the wait ends once each has"
    (with-registry "gateway:only"
      (fn [settings]
        (let [{:keys [await-expiry!]} ((:make-target (sut/image-registry settings nil)))]
          (doseq [ms [soon-ms (- soon-ms)]]
            (let [expires-at (.plusMillis (Instant/now) ms)]
              (await-expiry! {:credential/expires-at expires-at})
              (is (not (.isBefore (Instant/now) expires-at))))))))))

(use-fixtures :once stub/gateway-first)
