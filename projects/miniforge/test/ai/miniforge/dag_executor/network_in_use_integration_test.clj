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
(ns ai.miniforge.dag-executor.network-in-use-integration-test
  "On a real Podman, release keeps an isolated network that a running,
   created or stopped container is on, and removes it once no container is
   (N11-delta-2 §5.8.9). Podman refuses `network rm <name>` for a network
   in use but not `network rm <id>`, which removal uses, so the refusal
   here is the executor's own container listing. It runs only where Podman
   answers and docker.io/library/alpine:3.19 is local, never pulls, and
   creates one network and two containers under names of its own, which it
   removes."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} image "docker.io/library/alpine:3.19")

(def ^{:stratum 0} runtime-timeout-ms 60000)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-network-in-use-is-kept-until-no-container-is-on-it
  (when (zero? (:exit (runtime "image" "exists" image)))
    (let [attempt (str (random-uuid))
          net     (str "mf-inuse-" (subs attempt 0 8))
          running (str net "-running")
          created (str net "-created")
          in-use  (fn [] (let [r (network/remove-network! podman net attempt)]
                           [(get-in r [:error :code]) (set (get-in r [:error :data :containers]))
                            (zero? (:exit (runtime "network" "exists" net)))]))]
      (try
        (is (result/ok? (network/create-network! podman net (network/bridge-name-for attempt "t") attempt
                                                 [:isolated-network-create])))
        (is (zero? (:exit (runtime "run" "-d" "--name" running "--network" net "--pull=never" image "sleep" "300"))))
        (is (zero? (:exit (runtime "create" "--name" created "--network" net "--pull=never" image "sleep" "300"))))
        (testing "given a running and a created container on the network → in use naming both; the network stays"
          (is (= [:egress/network-in-use #{running created} true] (in-use))))
        (testing "given only a stopped container on the network → still in use; the network stays"
          (is (zero? (:exit (runtime "rm" "-f" "-t" "0" running))))
          (is (zero? (:exit (runtime "start" created))))
          (is (zero? (:exit (runtime "stop" "-t" "0" created))))
          (is (= "exited" (str/trim (get (runtime "inspect" "--format" "{{.State.Status}}" created) :out ""))))
          (is (= [:egress/network-in-use #{created} true] (in-use))))
        (testing "given no container on the network → release removes it by its id"
          (is (zero? (:exit (runtime "rm" "-f" "-t" "0" created))))
          (let [r (network/remove-network! podman net attempt)]
            (is (string? (get-in r [:data :removed])))
            (is (not (zero? (:exit (runtime "network" "exists" net)))))))
        (finally
          (runtime "rm" "-f" "-t" "0" running created)
          (network/remove-network! podman net attempt))))))
