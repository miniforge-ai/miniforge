;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology-test
  "The model gateway's networks per profile (N11-delta-2 §5.8.2), its
   refusals, and the capabilities each profile needs (§8.1)."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology :as topology]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} attempt "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")

(defn- ^{:stratum 0} code [r] (get-in r [:error :code]))

(deftest ^{:stratum 0} test-a-governed-launch-with-no-profile-is-standard
  (is (= :standard (topology/launch-profile {})))
  (is (= :restricted (topology/launch-profile {:network-profile :restricted}))))

(deftest ^{:stratum 0} test-release-looks-for-every-name-a-gateway-can-have
  (is (= ["c-gateway" "c-net"] (topology/expected-names "c"))))

(deftest ^{:stratum 0} test-an-attempt-is-25-base-36-characters-that-keep-every-bit
  (let [zero "00000000-0000-0000-0000-000000000000"
        ones "ffffffff-ffff-ffff-ffff-ffffffffffff"
        a    "0f1e2d3c-4b5a-4978-8796-a5b4c3d2e1f0"
        b    "0f1e2d3c-4b5a-4978-8796-a5b4c3d2e1f1"]
    (testing "given the zero and the all-ones UUID → 25 characters each, the zero one all zeros"
      (is (= (apply str (repeat 25 "0")) (oci-ctr/attempt-slug zero)))
      (is (= "f5lxx1zz5pnorynqglhzmsp33" (oci-ctr/attempt-slug ones))))
    (testing "given any attempt → only [0-9a-z], and it reads back as the UUID's 128 bits"
      (doseq [u [zero ones a b]]
        (is (re-matches #"[0-9a-z]{25}" (oci-ctr/attempt-slug u)) u)
        (is (= (BigInteger. ^String (str/replace u "-" "") 16) (BigInteger. ^String (oci-ctr/attempt-slug u) 36)) u)))
    (testing "given two attempts that differ in one bit → two strings, and two capsule names"
      (is (not= (oci-ctr/attempt-slug a) (oci-ctr/attempt-slug b)))
      (is (not= (oci-ctr/container-name-for a a) (oci-ctr/container-name-for a b))))))

(deftest ^{:stratum 0} test-every-name-is-a-dns-label-each-runtime-accepts
  (doseq [uuid ["0f1e2d3c-4b5a-4978-8796-a5b4c3d2e1f0" "ffffffff-ffff-ffff-ffff-ffffffffffff"
                "00000000-0000-0000-0000-000000000000"]
          :let [capsule (oci-ctr/container-name-for uuid uuid)
                names   (cons capsule (topology/expected-names capsule))]]
    (testing "given a task id and an attempt → the capsule's and its gateway's names, the longest the sidecar's"
      (is (= [49 57 53] (map count names)) uuid))
    (testing "given those names → each a DNS label of at most 63 characters, as the base URL's host must be"
      (is (every? #(re-matches #"[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?" %) names) uuid))
    (testing "given those names → each matches Docker's, Podman's and nerdctl's name pattern"
      (is (every? #(re-matches #"[a-zA-Z0-9][a-zA-Z0-9_.-]+" %) names) uuid))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-standard-keeps-the-capsule-on-the-default-network
  (is (= {:networks         [{:name   "c-net" :bridge "mfg0f1e2d3c4b"
                              :create [:isolated-network-create :gateway-route-metric]}]
          :sidecar-networks ["c-net"]
          :capsule-attach   ["c-net"]}
         (:data (topology/topology :standard "c" attempt :claude)))))

(deftest ^{:stratum 1} test-none-and-full-are-refused
  (let [none (topology/topology :none "c" attempt :claude)]
    (is (= :egress/gateway-needs-network (code none)))
    (is (str/includes? (get-in none [:error :message]) ":none network profile allows no network")))
  (is (= :egress/profile-forbidden (code (topology/topology :full "c" attempt :claude))))
  (is (= :egress/profile-forbidden (code (topology/topology :other "c" attempt :claude)))))

(deftest ^{:stratum 1} test-every-option-a-topology-names-is-in-podmans-registry
  (doseq [k (mapcat :create (:networks (:data (topology/topology :standard "c" attempt :claude))))]
    (is (vector? (get-in (registry/entry :podman) [:flags k])) (str k))))

(deftest ^{:stratum 1} test-each-profile-checks-its-capabilities
  (is (:ok? (topology/check-capabilities podman :standard)))
  (testing "a :restricted gateway launch fails closed: no runtime advertises internal networks yet"
    (let [r (topology/check-capabilities podman :restricted)]
      (is (= :egress/capability-missing (code r)))
      (is (= :network-modes/internal (get-in r [:error :data :capability])))
      (is (str/includes? (get-in r [:error :message]) ":restricted"))))
  (let [r (topology/check-capabilities (update podman :runtime/capabilities disj :network-attach) :standard)]
    (is (= :network-attach (get-in r [:error :data :capability])))
    (is (str/includes? (get-in r [:error :message]) "network-attach"))))
