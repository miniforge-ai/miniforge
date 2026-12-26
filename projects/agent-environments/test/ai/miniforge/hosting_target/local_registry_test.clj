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
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.net ConnectException Socket]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} soon-ms
  "How far off the expiry is that a test waits out."
  20)

(defn- ^{:stratum 0} with-registry
  "Call `f` with an adapter in front of a registry, whose `login` is in a
   file, then close the adapter and stop the registry."
  [login f]
  (let [registry (stub/registry!)]
    (try
      (fs/with-temp-dir [directory {}]
        (let [file (str (fs/path directory "login"))
              _ (spit file login)
              {:keys [close!] :as adapter} (sut/image-registry {:registry/url (str (:url registry) "/") :registry/login-file file} nil)]
          (try (f adapter) (finally (close!)))))
      (finally ((:stop! registry))))))

(defn- ^{:stratum 0} outcomes
  "The checks' results on an adapter, by outcome. The target lacks its wait
   for an expiry, which takes half a minute."
  [{:keys [make-target]}]
  (let [results (registry-scope/run-conformance {:make-target #(dissoc (make-target) :await-expiry!)})]
    (update-vals (group-by :check/outcome results) #(set (map :check/id %)))))

(defn- ^{:stratum 0} listens?
  "Whether anything takes a connection at `host`."
  [host]
  (let [[address port] (str/split host #":")]
    (try+ (.close (Socket. ^String address (int (parse-long port)))) true
          (catch ConnectException _ false))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-gateway-passes-in-front-of-a-registry-test
  (testing "given the registry's login → every check passes but the one whose hook the test took away"
    (with-registry "gateway:only\r\n"
      (fn [adapter]
        (let [{:check/keys [passed failed unrun]} (outcomes adapter)]
          (is (nil? failed))
          (is (= #{:check/expired-credential-refused} unrun))
          (is (= 10 (count passed))))))))

(deftest ^{:stratum 1} a-registry-that-refuses-the-gateway-fails-test
  (doseq [[given login] [["another password" "gateway:other"] ["the password with a space after it" "gateway:only \n"]]]
    (testing (str "given " given ", which the registry does not take → no credential reaches it, and only the checks that ask it nothing pass")
      (with-registry login
        (fn [adapter]
          (let [{:check/keys [passed unrun]} (outcomes adapter)]
            (is (= #{:check/unconfirmed-revocation-is-uncertain :check/invalid-scope-refused :check/issue-refused-to-others} passed))
            (is (= #{:check/expired-credential-refused} unrun))))))))

(deftest ^{:stratum 1} a-check-leaves-no-gateway-of-the-last-test
  (testing "given an adapter that made two targets → the first one's gateways stopped for the second, whose own stop when it closes"
    (with-registry "gateway:only"
      (fn [{:keys [make-target close!]}]
        (let [[before after] (doall (repeatedly 2 make-target))
              serving? (fn [{:keys [registry other-host]}] (mapv listens? [(gateway/host registry) other-host]))]
          (is (= [[false false] [true true]] (map serving? [before after])))
          (close!)
          (is (= [false false] (serving? after))))))))

(deftest ^{:stratum 1} a-gateway-that-does-not-start-fails-the-check-test
  (testing "given no address of a registry → making a target throws, and every check fails"
    (is (= #{:check/failed} (set (keys (outcomes (sut/image-registry {} nil))))))))

(deftest ^{:stratum 1} an-expiry-is-waited-out-test
  (testing "given a credential about to expire, and one that has → the wait ends once each has"
    (with-registry "gateway:only"
      (fn [{:keys [make-target]}]
        (let [{:keys [await-expiry!]} (make-target)]
          (doseq [ms [soon-ms (- soon-ms)]]
            (let [expires-at (.plusMillis (Instant/now) ms)]
              (await-expiry! {:credential/expires-at expires-at})
              (is (not (.isBefore (Instant/now) expires-at))))))))))

(use-fixtures :once stub/gateway-first)
