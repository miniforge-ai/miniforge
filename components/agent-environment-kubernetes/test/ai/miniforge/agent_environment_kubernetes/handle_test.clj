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
(ns ai.miniforge.agent-environment-kubernetes.handle-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} other-image
  "A digest-pinned image other than the fixture default."
  "registry.example.com/workload@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")

(defn- ^{:stratum 0} recorded
  "A namespace identity recording `isolation` and `profile`."
  [isolation profile]
  {:namespace/isolation isolation :namespace/profile profile})

(deftest ^{:stratum 0} test-an-environment-uid-names-its-cluster-and-namespace
  (testing "given a joined UID → both parts back"
    (is (= {:handle/cluster-uid fx/cluster-uid :handle/namespace-uid fx/uid}
           (handle/parts (handle/environment-uid fx/cluster-uid fx/uid)))))
  (testing "given no UID, a bare namespace UID, or an extra or empty part → names no cluster"
    (doseq [uid [nil "" fx/uid (str fx/cluster-uid "/") (str "/" fx/uid) (str fx/cluster-uid "/" fx/uid "/x")]]
      (is (nil? (handle/parts uid)) (pr-str uid)))))

(deftest ^{:stratum 0} test-the-profile-hash-records-runtime-tolerations
  (let [settings (fx/settings)
        level :isolation/dedicated-kernel
        with-tolerations #(assoc-in settings [:kubernetes/runtimes level :runtime/tolerations] %)
        other (assoc fx/workload-pool-toleration :key "sandbox.example/team")
        pair [fx/workload-pool-toleration other]
        hashed #(handle/profile-hash % level)]
    (is (= (hashed settings) (hashed (with-tolerations []))))
    (is (not= (hashed settings) (hashed (with-tolerations pair))))
    (is (= (hashed (with-tolerations pair)) (hashed (with-tolerations (vec (reverse pair))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-profile-hash-covers-what-shapes-the-pod
  (let [settings (fx/settings)
        hashed #(handle/profile-hash % :isolation/dedicated-kernel)]
    (testing "given the same settings with the node selector's keys in another order → the same hash"
      (is (= (hashed (assoc-in settings [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/node-selector] {"b" "2" "a" "1"}))
             (hashed (assoc-in settings [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/node-selector] (array-map "a" "1" "b" "2"))))))
    (testing "given another image, keep-alive, RuntimeClass or node selector → another hash"
      (doseq [changed [(assoc settings :kubernetes/image other-image)
                       (assoc settings :kubernetes/keep-alive ["sleep" "1"])
                       (assoc-in settings [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/class] "gvisor")
                       (assoc-in settings [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/node-selector] {})]]
        (is (not= (hashed settings) (hashed changed)))))
    (testing "given a change to another isolation level or a call timeout → the same hash"
      (is (= (hashed settings) (hashed (assoc-in settings [:kubernetes/runtimes :isolation/shared-kernel :runtime/class] "other"))))
      (is (= (hashed settings) (hashed (assoc settings :kubernetes/command-timeout-ms 1)))))
    (testing "given no services, an empty list, or the same services in another order → the same hash"
      (is (= (hashed settings) (hashed (assoc settings :kubernetes/services []))))
      (is (= (hashed (assoc settings :kubernetes/services fx/services))
             (hashed (assoc settings :kubernetes/services (vec (reverse fx/services)))))))
    (testing "given a service added, or one with another image, probe or variable → another hash"
      (let [with-services (hashed (assoc settings :kubernetes/services fx/services))]
        (is (not= (hashed settings) with-services))
        (doseq [changed [(assoc-in fx/services [0 :service/image] other-image)
                         (assoc-in fx/services [1 :service/ready] {:probe/tcp-port 1})
                         (assoc-in fx/services [0 :service/env "A_USER"] "other")]]
          (is (not= with-services (hashed (assoc settings :kubernetes/services changed)))))))
    (testing "given another probe period or timeout → another hash with services declared, the same without"
      (let [serviced (assoc settings :kubernetes/services fx/services)]
        (doseq [timing [:kubernetes/probe-period-seconds :kubernetes/probe-timeout-seconds]]
          (is (not= (hashed serviced) (hashed (update serviced timing inc))) (str timing))
          (is (= (hashed settings) (hashed (update settings timing inc))) (str timing)))))
    (testing "given an unmapped level → no hash"
      (is (nil? (handle/profile-hash (update settings :kubernetes/runtimes dissoc :isolation/dedicated-kernel) :isolation/dedicated-kernel))))))

(deftest ^{:stratum 1} test-a-profile-is-current-only-when-recorded-for-a-mapped-level
  (let [settings (fx/settings)
        current (handle/profile-hash settings :isolation/dedicated-kernel)]
    (is (true? (handle/current-profile? settings (recorded "dedicated-kernel" current))))
    (is (false? (handle/current-profile? settings (recorded "dedicated-kernel" fx/stale-profile))))
    (is (false? (handle/current-profile? settings (recorded nil current))))
    (is (false? (handle/current-profile? settings (recorded "unmapped" nil))))))
