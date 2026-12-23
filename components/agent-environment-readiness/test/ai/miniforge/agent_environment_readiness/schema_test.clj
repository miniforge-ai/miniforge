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
(ns ai.miniforge.agent-environment-readiness.schema-test
  (:require
   [ai.miniforge.agent-environment-readiness.fixtures :as fx]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused? [declaration] (not (m/validate readiness/Declaration declaration)))

(defn- ^{:stratum 0} on-check
  "The fixture declaration with check `i` (0, 1 HTTP; 2 TCP; 3 command; 4 image) changed by `f`."
  [i f & args]
  (apply update-in fx/declaration [:declaration/checks i] f args))

(deftest ^{:stratum 0} test-fixture-declaration-is-valid
  (is (m/validate readiness/Declaration fx/declaration)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-check-targets-are-named-services-only
  (testing "a host, an address or a host and port is not a Service name"
    (doseq [target ["api.example.com" "10.0.0.1" "api:3000" "API" "localhost.localdomain"]]
      (is (refused? (on-check 1 assoc :check/service target)) target)))
  (testing "no host, host port, node port or URL"
    (doseq [[k v] [[:check/host "api.example.com"] [:check/host-port 3000] [:check/node-port 30000]
                   [:check/url "http://api:3000/"]]
            i [1 2 3 4]]
      (is (refused? (on-check i assoc k v)) (str i k))))
  (testing "ports in range"
    (doseq [port [0 65536]] (is (refused? (on-check 2 assoc :check/port port)) (str port))))
  (testing "a path starting with // names a host"
    (is (refused? (on-check 1 assoc :check/path "//evil.example.com/health")))))

(deftest ^{:stratum 1} test-check-images-are-digest-pinned
  (doseq [image ["registry.example.com/mirror/playwright:1.49" (str "mirror/playwright@sha256:" fx/sha)
                 (str fx/browser-image "\n")]]
    (is (refused? (on-check 4 assoc :check/image image)) image))
  (testing "each repository path component is nonempty and starts and ends with a letter or digit"
    (doseq [path ["ghcr.io/org/team/tool" "ghcr.io/org/my__tool" "registry.example.com:5000/my-org/tool.cli_v2"]]
      (is (not (refused? (on-check 4 assoc :check/image (str path "@sha256:" fx/sha)))) path))
    (doseq [path ["docker.io//busybox" "ghcr.io/org//tool" "ghcr.io/org/tool/" "ghcr.io/org/-tool" "ghcr.io/org/tool."]]
      (is (refused? (on-check 4 assoc :check/image (str path "@sha256:" fx/sha))) path)))
  (testing "each registry host label starts and ends with a letter or digit"
    (doseq [host ["my-registry.example.com" "reg-1:5000"]]
      (is (not (refused? (on-check 4 assoc :check/image (str host "/tool@sha256:" fx/sha)))) host))
    (doseq [host ["-docker.io" "docker-.io" "reg-:5000"]]
      (is (refused? (on-check 4 assoc :check/image (str host "/tool@sha256:" fx/sha))) host))))

(deftest ^{:stratum 1} test-commands-pass-only-on-exit-zero
  (is (refused? (on-check 3 assoc :check/expect-exit-code 1)))
  (is (refused? (on-check 4 assoc :check/expect-exit-code 1)))
  (is (refused? (on-check 3 assoc :check/argv [])))
  (is (refused? (on-check 3 assoc :check/argv [" " "x"]))))

(deftest ^{:stratum 1} test-unknown-keys-kinds-and-contracts-are-refused
  (is (refused? (assoc fx/declaration :declaration/command ["tilt" "ci"])))
  (is (refused? (assoc fx/declaration :declaration/contract "agent-environment-readiness/v2")))
  (is (refused? (on-check 0 assoc :check/kind :check/shell)))
  (is (refused? (on-check 0 assoc :check/name :shop/frontend))))

(deftest ^{:stratum 1} test-each-check-is-declared-once-and-one-is-required
  (is (refused? (assoc fx/declaration :declaration/checks [])))
  (is (refused? (update fx/declaration :declaration/checks conj (first (:declaration/checks fx/declaration))))))
