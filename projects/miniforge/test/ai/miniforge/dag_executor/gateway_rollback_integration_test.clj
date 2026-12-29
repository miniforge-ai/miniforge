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
(ns ai.miniforge.dag-executor.gateway-rollback-integration-test
  "On a real Podman, an OCI acquisition's rollback removes the capsule and
   its gateway (N11-delta-2 §5.8.9). The two live tests run the podman
   CLI and assert nothing on a host without Podman, Docker hosts included.
   The first needs the pinned
   Alpine 3.19 base (`image`) local and never pulls: it returns without
   asserting when the base is absent. The second runs a
   gateway launch end to end in the minimal task image, so it builds that
   image and the gateway image when they are absent: it runs only with
   MINIFORGE_LIVE_GATEWAY=1, and returns without asserting when this
   host's Podman facts do not qualify for isolated networks, since the
   launch is then refused before it creates anything. Each uses a visibly
   fake credential, sends no request, and removes what it creates, under
   names of its own. A stubbed test checks that a failed probe is not
   taken as absence."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} image
  "The minimal task image's base, as its Dockerfile pins it."
  "docker.io/library/alpine:3.19@sha256:6baf43584bcb78f2e5847d1de515f23499913ac9f12bdf834811a3145eb11ca1")

(def ^{:stratum 0} runtime-timeout-ms 60000)

(def ^{:stratum 0} fake-key "sk-ant-api03-FAKE-LIVE-TEST-VALUE-notarealkey0notarealkey0")

(defn- ^{:stratum 0} absent?
  "Whether `exists` result `p` reports no such object: Podman's `exists`
   exits 1 for that. Any other non-zero exit is a failed probe, not absence."
  [p]
  (= 1 (:exit p)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} launch
  "A trusted governed launch of Claude through the gateway, with the fake key."
  {:model-gateway/backend  :claude
   :agent-backend          :claude
   :trust-level            :trusted
   :env                    {"ANTHROPIC_API_KEY" fake-key}
   :workdir                "/workspace"
   :time-limit-ms          600000
   :acquisition-timeout-ms 600000})

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

(defn- ^{:stratum 1} exists?
  "Whether Podman holds a `kind` (container or network) named `n`."
  [kind n]
  (zero? (:exit (oci-run/run-runtime-timed runtime-timeout-ms podman kind "exists" n))))

(defn- ^{:stratum 1} is-absent
  "Asserts that Podman holds no `kind` named `n` (`absent?`). A failed probe
   fails the assertion, with its exit code and stderr in the message."
  [kind n]
  (let [p (oci-run/run-runtime-timed runtime-timeout-ms podman kind "exists" n)]
    (is (absent? p) (str kind " " n ": exists exited " (:exit p) " " (:err p)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2}
  test-a-failed-probe-is-not-absence
  (testing "given an exists probe that timed out (exit 124) → absent? is false"
    (with-redefs [oci-run/run-runtime-timed (constantly {:exit 124 :out "" :err "timed out" :timed-out? true})]
      (is (false? (absent? (runtime "container" "exists" "c1")))))))

(deftest ^{:stratum 2
           :integration true
           :doc "The rollback's name filter removes the capsule and leaves its
                 sidecar. Podman only: it returns without asserting on a host
                 without Podman, Docker hosts included, and when the pinned
                 Alpine base (`image`) is not in the local store, because it
                 never pulls."}
  test-the-rollbacks-listing-removes-the-capsule-and-leaves-its-sidecar
  (when (exists? "image" image)
    (let [attempt (str (random-uuid))
          capsule (oci-ctr/container-name-for (str (random-uuid)) attempt)
          sidecar (gateway/sidecar-name-for capsule)
          create  #(runtime "create" "--name" % "--label" (str oci-ctr/attempt-label "=" attempt) "--pull=never"
                            image "true")]
      (try
        (is (zero? (:exit (create capsule))))
        (is (zero? (:exit (create sidecar))))
        (testing "given a capsule and its sidecar under one attempt label → the name filter removes the capsule alone"
          (is (true? (get-in (oci-ctr/remove-attempt-containers podman attempt oci-ctr/attempt-label capsule) [:data :released?])))
          (is-absent "container" capsule)
          (is (exists? "container" sidecar)))
        (finally
          (runtime "rm" "-f" "-t" "0" capsule sidecar))))))

(deftest ^{:stratum 2
           :integration true
           :doc "A qualified live gateway launch whose attach fails leaves nothing.
                 Podman only: it returns without asserting on a host without
                 Podman, Docker hosts included, since it reads no isolated
                 network facts there. It also returns without asserting when
                 MINIFORGE_LIVE_GATEWAY is not 1, because it builds the task
                 and gateway images when they are absent; and when this
                 host's Podman facts do not qualify for isolated networks,
                 because the launch is then refused before it creates
                 anything, so there is no attach to fail."}
  test-a-gateway-launch-whose-attach-fails-leaves-nothing
  (let [qualified (delay (network/check-isolated podman (network/runtime-facts podman)))]
    (cond
      (not= "1" (System/getenv "MINIFORGE_LIVE_GATEWAY")) nil
      (not (result/ok? @qualified))                      nil
      :else
      (let [task-id (str (random-uuid))
            attempt (str (random-uuid))
            capsule (oci-ctr/container-name-for task-id attempt)
            sidecar (gateway/sidecar-name-for capsule)
            net     (network/network-name-for capsule)
            ex      (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman :image (images/image :minimal)})
                           :session-root nil)
            create  oci-ctr/create-container
            created (atom nil)]
        (try
          (with-redefs [oci-ctr/new-attempt      (constantly attempt)
                        oci-ctr/create-container (fn [& args] (reset! created (apply create args)))
                        network/connect!         (constantly (result/err :egress/network-attach-failed "refused by the test"))]
            (let [r (proto/acquire-environment! ex task-id launch)]
              (testing "given a qualified live Podman → the launch passes its live facts, creates the capsule, then fails at the attach"
                (is (= :egress/network-attach-failed (get-in r [:error :code]))
                    (pr-str (select-keys (:error r) [:code :message :data])))
                (is (result/ok? @created) "the capsule was created before the attach failed"))
              (testing "given a failed attach after the create → no capsule, sidecar, network or record is left"
                (is-absent "container" capsule)
                (is-absent "container" sidecar)
                (is-absent "network" net)
                (is (empty? @(:gateways ex))))
              (testing "given the failed acquire → its result holds no credential value"
                (is (not (str/includes? (pr-str r) fake-key))))))
          (finally
            (runtime "rm" "-f" "-t" "0" capsule sidecar)
            (runtime "network" "rm" net)))))))
