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
(ns ai.miniforge.agent-environment-kubernetes.settings-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unpinned-image "docker.io/library/busybox:latest")

(def ^{:stratum 0} trailing-newline
  "A pinned reference followed by a newline, which a `$`-anchored pattern accepts."
  "\n")

(def ^{:stratum 0} digest
  "A well-formed sha256 digest suffix."
  (str "@sha256:" (apply str (repeat 64 "0"))))

(defn- ^{:stratum 0} reason [settings] (anomaly/subtype (kubernetes/settings-failure settings)))

(deftest ^{:stratum 0} test-node-selector-values-may-be-empty
  (let [role-only {"node-role.kubernetes.io/worker" ""}]
    (is (nil? (kubernetes/settings-failure (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/node-selector] role-only))))
    (is (some? (kubernetes/settings-failure (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/node-selector] {"" "x"}))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-settings-name-a-context-and-a-pinned-image
  (testing "given a context and the shipped pinned image → valid"
    (is (nil? (kubernetes/settings-failure (fx/settings)))))
  (testing "given the shipped defaults, which name no context → invalid"
    (is (= :anomalies.agent-environment-kubernetes/invalid-settings (reason (kubernetes/default-settings)))))
  (testing "given an image not pinned to a digest → invalid"
    (is (= :anomalies.agent-environment-kubernetes/invalid-settings
           (reason (assoc (fx/settings) :kubernetes/image unpinned-image)))))
  (testing "given a pinned image followed by a newline → invalid"
    (is (= :anomalies.agent-environment-kubernetes/invalid-settings
           (reason (update (fx/settings) :kubernetes/image str trailing-newline))))))

(deftest ^{:stratum 1} test-an-image-names-its-registry
  (let [with-image #(kubernetes/settings-failure (assoc (fx/settings) :kubernetes/image (str % digest)))]
    (testing "given no registry, only a repository namespace → invalid"
      (is (some? (with-image "library/busybox"))))
    (testing "given a registry host with a dot, a port, or localhost → valid"
      (is (nil? (with-image "registry.example.com/team/tool")))
      (is (nil? (with-image "registry:5000/tool")))
      (is (nil? (with-image "localhost/tool"))))
    (testing "given a tag before the digest → valid; a malformed tag → invalid"
      (is (nil? (with-image "docker.io/library/busybox:1.37")))
      (is (some? (with-image "docker.io/library/busybox:-bad"))))
    (testing "given several path components, `__` or `-` inside one, or a registry port → valid"
      (doseq [path ["ghcr.io/org/team/tool" "ghcr.io/org/my__tool" "registry.example.com:5000/my-org/tool.cli_v2"]]
        (is (nil? (with-image path)) path)))
    (testing "given an empty component, a trailing slash, or a separator at a component's edge → invalid"
      (doseq [path ["docker.io//busybox" "ghcr.io/org//tool" "ghcr.io/org/tool/" "ghcr.io/org/-tool" "ghcr.io/org/tool."
                    "ghcr.io/org/_tool"]]
        (is (some? (with-image path)) path)))
    (testing "given a hyphen inside a host label → valid; at either end of one → invalid"
      (doseq [image ["my-registry.example.com/team/tool" "reg-1:5000/tool"]]
        (is (nil? (with-image image)) image))
      (doseq [image ["-docker.io/library/busybox" "docker-.io/library/busybox" "reg-:5000/tool"]]
        (is (some? (with-image image)) image)))))

(deftest ^{:stratum 1} test-a-dedicated-kernel-always-names-a-runtime-class
  (is (= :anomalies.agent-environment-kubernetes/invalid-settings
         (reason (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/class] nil)))))

(deftest ^{:stratum 1} test-scale-from-zero-requires-an-explicit-node-selector
  (let [path [:kubernetes/runtimes :isolation/dedicated-kernel]
        enabled (assoc-in (fx/settings) (conj path :runtime/allow-scale-from-zero?) true)
        unscoped (assoc-in enabled (conj path :runtime/node-selector) {})]
    (is (nil? (reason enabled)))
    (is (some? (reason unscoped)))
    (is (some? (reason (assoc-in enabled (conj path :runtime/node-selector) 1))))
    (is (nil? (reason (assoc-in unscoped (conj path :runtime/allow-scale-from-zero?) false))))
    (is (some? (reason (assoc-in enabled (conj path :runtime/allow-scale-from-zero?) "true"))))))

(deftest ^{:stratum 1} test-tolerations-require-an-exact-no-schedule-match
  (let [path [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/tolerations]
        accepted fx/workload-pool-toleration
        with-toleration #(reason (assoc-in (fx/settings) path [%]))]
    (is (nil? (with-toleration accepted)))
    (is (some? (with-toleration (assoc accepted :operator "Exists"))))
    (is (some? (with-toleration (assoc accepted :effect "NoExecute"))))))

(deftest ^{:stratum 1} test-the-new-timing-settings-are-required
  (testing "given settings without the ready timeout or either probe timing → invalid"
    (doseq [k [:kubernetes/ready-timeout-seconds :kubernetes/probe-period-seconds :kubernetes/probe-timeout-seconds]]
      (is (= :anomalies.agent-environment-kubernetes/invalid-settings (reason (dissoc (fx/settings) k))) (str k)))))

(deftest ^{:stratum 1} test-readiness-settings-are-required-and-checked
  (doseq [bad [(dissoc (fx/settings) :kubernetes/cluster-domain) (assoc (fx/settings) :kubernetes/cluster-domain "Cluster.Local")
               (dissoc (fx/settings) :kubernetes/check-grace-ms) (assoc (fx/settings) :kubernetes/check-grace-ms 0)]]
    (is (= :anomalies.agent-environment-kubernetes/invalid-settings (reason bad))))
  (is (nil? (reason (fx/settings)))))

(deftest ^{:stratum 1} test-check-pod-settings-are-required-and-a-bad-one-is-named
  (let [named-in (fn [bad] (set (map (comp first :in) (get-in (kubernetes/settings-failure bad) [:anomaly/data :explain :errors]))))
        keys-checked [:kubernetes/check-image :kubernetes/check-limits :kubernetes/check-start-ms :kubernetes/check-poll-ms]]
    (doseq [k keys-checked
            :let [missing (dissoc (fx/settings) k)]]
      (is (= [:anomalies.agent-environment-kubernetes/invalid-settings true] [(reason missing) (contains? (named-in missing) k)])
          (str "missing " k)))
    (doseq [[k value] [[:kubernetes/check-image "busybox:latest"]
                       [:kubernetes/check-limits {:limits/cpu-millicores 100 :limits/memory-mib 32}]
                       [:kubernetes/check-start-ms 0]
                       [:kubernetes/check-poll-ms -1]]
            :let [bad (assoc (fx/settings) k value)]]
      (is (= [:anomalies.agent-environment-kubernetes/invalid-settings true] [(reason bad) (contains? (named-in bad) k)])
          (str "bad " k)))))

(deftest ^{:stratum 1} test-declared-services-are-pinned-probed-and-distinct
  (let [with-services #(kubernetes/settings-failure (assoc (fx/settings) :kubernetes/services %))
        db (first fx/services)]
    (testing "given services with a command probe and a TCP probe → valid"
      (is (nil? (with-services fx/services))))
    (testing "given a service named as the workload, two with one name, or a name too long for its /tmp volume → invalid"
      (is (some? (with-services [(assoc db :service/name "workload")])))
      (is (some? (with-services [db db])))
      (is (some? (with-services [(assoc db :service/name (apply str (repeat 60 "a")))]))))
    (testing "given an environment variable name Kubernetes refuses → invalid before any cluster call"
      (doseq [bad ["1STARTS_WITH_DIGIT" "HAS SPACE" "HAS=EQUALS"]]
        (is (some? (with-services [(assoc db :service/env {bad "x"})])) bad)))
    (testing "given an unpinned image, no probe, or a probe naming both a command and a port → invalid"
      (is (some? (with-services [(assoc db :service/image unpinned-image)])))
      (is (some? (with-services [(dissoc db :service/ready)])))
      (is (some? (with-services [(assoc db :service/ready {:probe/exec ["true"] :probe/tcp-port 1})]))))))
