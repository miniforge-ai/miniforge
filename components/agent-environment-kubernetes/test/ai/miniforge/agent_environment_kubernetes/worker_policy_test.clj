;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.worker-policy-test
  (:require [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
            [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.agent-environment-kubernetes.worker-policy :as policy]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} endpoints
  {:gateway [{:ip "192.0.2.4" :port 8443}]
   :dns [{:ip "192.0.2.53" :port 53}]})

(defn- ^{:stratum 0} listed [item]
  {:kind "NetworkPolicyList"
   :apiVersion "networking.k8s.io/v1"
   :metadata {:resourceVersion "123"}
   :items [(assoc-in item [:metadata :uid] "policy-uid")]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-worker-destinations-are-closed
  (let [failure #(kubernetes/settings-failure (assoc (fx/settings) :kubernetes/worker-egress %))]
    (is (nil? (failure endpoints)))
    (doseq [bad [nil {} (dissoc endpoints :gateway) (assoc endpoints :dns []) (assoc endpoints :extra [])]]
      (is (some? (failure bad))))
    (doseq [ip ["0.0.0.0" "127.0.0.1" "169.254.169.254" "224.0.0.1" "192.0.2.0/24" "gateway.example" "010.0.0.1"]]
      (is (some? (failure (assoc-in endpoints [:gateway 0 :ip] ip)))))
    (doseq [port [nil 0 65536 "53"]]
      (is (some? (failure (assoc-in endpoints [:dns 0 :port] port)))))))

(deftest ^{:stratum 1} test-only-the-exact-policy-in-a-complete-list
  (let [settings (assoc (fx/settings) :kubernetes/worker-egress endpoints)
        expected (policy/manifest settings (assoc fx/placed :target/placement-id "placement"))
        answer (listed expected)
        verified? #(policy/verified? (constantly (fx/result 0 (json/generate-string %))) expected "policy-uid")]
    (is (= {:podSelector {}
            :policyTypes ["Egress"]
            :egress [{:to [{:ipBlock {:cidr "192.0.2.4/32"}}] :ports [{:protocol "TCP" :port 8443}]}
                     {:to [{:ipBlock {:cidr "192.0.2.53/32"}}] :ports [{:protocol "TCP" :port 53}]}
                     {:to [{:ipBlock {:cidr "192.0.2.53/32"}}] :ports [{:protocol "UDP" :port 53}]}]}
           (:spec expected)))
    (doseq [failure [nil fx/unsent fx/unreachable (fx/result 0 "not json")]]
      (is (not (policy/verified? (constantly failure) expected "policy-uid"))))
    (is (verified? answer))
    (is (verified? (update-in answer [:items 0] dissoc :apiVersion :kind)))
    (doseq [bad [nil {} (assoc answer :items []) (assoc-in answer [:metadata :continue] "more")
                 (update answer :items conj {:spec {:egress [{}]}})
                 (assoc-in answer [:items 0 :metadata :uid] "replacement")
                 (assoc-in answer [:items 0 :metadata :namespace] "foreign")
                 (assoc-in answer [:items 0 :metadata :ownerReferences 0 :uid] fx/other-uid)
                 (assoc-in answer [:items 0 :metadata :deletionTimestamp] fx/deleted-at)
                 (assoc-in answer [:items 0 :spec :podSelector] {:matchLabels {:a "b"}})
                 (assoc-in answer [:items 0 :spec :egress 0 :ports 0 :endPort] 9000)
                 (assoc-in answer [:items 0 :spec :egress 0 :to 0 :ipBlock :cidr] "0.0.0.0/0")]]
      (is (not (verified? bad))))))
