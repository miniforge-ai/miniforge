;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.memory-test
  (:require
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.memory :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} start
  "Not at the start of a millisecond."
  (Instant/ofEpochSecond 1765000000 500))

(def ^{:stratum 0} lifetime-seconds 60)

(defn- ^{:stratum 0} uses?
  "Whether `registry` lets `credential` use `image` under its own prefix."
  [registry credential image]
  (sut/allows? registry credential (str (:credential/prefix credential) image)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scope []
  {:scope/tenant-id (random-uuid)
   :scope/run-id (random-uuid)
   :scope/expires-at (.plusSeconds ^Instant start lifetime-seconds)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-credential-works-under-its-prefix-only-test
  (let [registry (sut/create (constantly start))
        [own another] (repeatedly 2 #(protocol/issue! registry (scope)))
        other (assoc another :credential/expires-at start)]
    (is (uses? registry own "app"))
    (is (uses? registry own "group/tool"))
    (is (not (sut/allows? registry own (str (:credential/prefix other) "app"))))
    (testing "given any part of the credential changed → refused"
      (doseq [k (keys own)]
        (is (not (uses? registry (assoc own k (get other k)) "app")) (str k))))))

(deftest ^{:stratum 2} a-credential-ends-at-its-expiry-test
  (let [now (atom start)
        registry (sut/create #(deref now))
        credential (protocol/issue! registry (scope))]
    (reset! now (.minusNanos ^Instant (:credential/expires-at credential) 1))
    (is (uses? registry credential "app"))
    (reset! now (:credential/expires-at credential))
    (is (not (uses? registry credential "app")))))

(deftest ^{:stratum 2} a-revoked-credential-ends-and-no-other-test
  (let [registry (sut/create (constantly start))
        run (scope)
        [own twin] (repeatedly 2 #(protocol/issue! registry run))]
    (dotimes [_ 2]
      (is (= {:revocation/status :applied} (protocol/revoke! registry (:credential/id own))))
      (is (not (uses? registry own "app"))))
    (is (uses? registry twin "app"))))

(deftest ^{:stratum 2} a-scope-it-cannot-use-is-refused-test
  (let [registry (sut/create (constantly start))]
    (doseq [change [#(dissoc % :scope/run-id) #(assoc % :scope/tenant-id "a/b")
                    #(dissoc % :scope/expires-at) #(assoc % :scope/expires-at start)
                    #(update % :scope/expires-at (fn [at] (Date/from at)))]]
      (is (= :invalid-input (:anomaly/type (protocol/issue! registry (change (scope)))))))))

(deftest ^{:stratum 2} a-cut-off-registry-confirms-nothing-test
  (let [registry (sut/create (constantly start))
        credential (protocol/issue! registry (scope))]
    (is (= {:registry/host sut/host} (protocol/probe registry)))
    (sut/disconnect! registry)
    (is (= :unavailable (:anomaly/type (protocol/probe registry))))
    (is (= :unavailable (:anomaly/type (protocol/issue! registry (scope)))))
    (is (= {:revocation/status :uncertain} (protocol/revoke! registry (:credential/id credential))))
    (is (uses? registry credential "app"))))
