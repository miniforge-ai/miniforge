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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-gateway-test
  "The OCI-CLI executor's acquire and release of a capsule with a model
   gateway (N11-delta-2 §5.8.9), the gate and the launch plan real and each
   runtime step faked: the order, the refusals that create nothing, the
   release of the sidecar on each failure, and the credential value kept
   out of everything but the sidecar's delivery."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :as support]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-fixtures :as fx]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.llm.interface :as llm]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} task-id
  "A task id as the workflow gives one: the capsule's name takes its first 8 characters."
  "a1b2c3d4-0000-4000-8000-000000000001")

(def ^{:stratum 0} digest
  "A pinned image digest of the form the gate requires."
  (str "sha256:" (apply str (repeat 64 "a"))))

(def ^{:stratum 0} rollbacks
  "An acquire's failure after the sidecar started, for each rollback path:
   a failed create, and a failed attach after the capsule started."
  [["a create that fails" {#'oci-ctr/create-container (constantly (result/err :container-create-failed "no"))}
    :container-create-failed]
   ["an attach that fails" {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))}
    :egress/network-attach-failed]])

(defn- ^{:stratum 0} executor []
  (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :session-root nil))

(defn- ^{:stratum 0} steps [calls] (mapv first @calls))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-fake-runtime
  "Calls (f calls) with every runtime step of an acquire and a release
   faked and appended to the atom `calls` as [step ...], the gate and the
   launch plan real. `overrides` replaces a step's fake."
  [overrides f]
  (let [calls (atom [])
        step  (fn [k r] (fn [& args] (swap! calls conj (into [k] args)) r))
        fakes (merge {#'oci-image/ensure-task-image!     (step :build (result/ok {}))
                      #'oci-image/resolve-image-digest!   (constantly digest)
                      #'oci-image/image-env               (constantly {})
                      #'oci-image/container-image-digest  (constantly nil)
                      #'sidecar/start!
                      (fn [_ l]
                        (swap! calls conj [:sidecar-start l])
                        (result/ok {:attempt (:attempt l) :sidecar "x-gateway" :capsule-attach ["x-net"]}))
                      #'sidecar/release!
                      (step :sidecar-release (result/ok {:released? true :evidence/model-gateway {:requests 0}}))
                      #'sidecar/check-unowned             (step :check-unowned nil)
                      #'network/connect!                  (step :connect (result/ok {}))
                      #'network/runtime-facts             (constantly fx/qualified-facts)
                      #'oci-ctr/create-container
                      (fn [_ c _ _ env _ _ & {:keys [execution-plan]}]
                        (swap! calls conj [:create c execution-plan env])
                        (result/ok {:container-id "id"}))
                      #'oci-ctr/stop-container            (step :stop (result/ok {}))
                      #'oci-ctr/remove-container          (step :remove (result/ok {:released? true}))
                      #'oci-ctr/remove-attempt-containers (step :remove-attempt (result/ok {:released? true}))
                      #'oci-ctr/new-attempt               (constantly support/attempt)
                      #'llm/backends                      fx/backends}
                     overrides)]
    (with-redefs-fn fakes #(f calls))))

(defn- ^{:stratum 1} acquire! [ex env-config]
  (proto/acquire-environment! ex task-id (merge {:workdir "/workspace" :acquisition-timeout-ms 0} env-config)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-sidecar-starts-before-the-capsule-and-is-released-after-it
  (with-fake-runtime {}
    (fn [calls]
      (let [ex       (executor)
            err      (java.io.StringWriter.)
            acquired (volatile! nil)
            out      (binding [*err* err] (with-out-str (vreset! acquired (acquire! ex fx/governed))))
            id       (get-in @acquired [:data :environment-id])
            recorded @(:gateways ex)
            released (proto/release-environment! ex id)
            [_ _ plan] (some #(when (= :create (first %)) %) @calls)]
        (testing "given a governed acquire and its release → image, sidecar, capsule, attach, then capsule, sidecar"
          (is (:ok? @acquired))
          (is (= [:build :sidecar-start :create :connect :stop :remove :sidecar-release] (steps calls)))
          (is (= ["x-net" "id"] (subvec (nth @calls 3) 2)) "the capsule, by its create's id, joins the record's network")
          (is (= (str "http://" id "-gateway:8790") (get-in plan [:env "ANTHROPIC_BASE_URL"])))
          (is (= {:requests 0} (get-in released [:data :evidence/model-gateway])) "the evidence is on the release")
          (is (contains? recorded id) "recorded under the environment id")
          (is (empty? @(:gateways ex)) "a released gateway is forgotten"))
        (testing (str "given an acquire and its release → the value reaches no plan, create argument, record,"
                      " result, log or gateway record")
          (is (not (fx/holds-value? @calls)) "the resolved value is a closure, which prints as an object")
          (is (not (fx/holds-value? [@acquired recorded released out (str err)]))))))))

(deftest ^{:stratum 2} test-a-launch-without-the-key-gets-no-gateway
  (with-fake-runtime {}
    (fn [calls]
      (let [ex (executor)
            id (get-in (acquire! ex (dissoc fx/governed :model-gateway/backend)) [:data :environment-id])]
        (proto/release-environment! ex id)
        (testing (str "given a launch without :model-gateway/backend → the image, the capsule's create, stop and"
                      " remove, then the check for a gateway it has no record of")
          (is (= [:build :create :stop :remove :check-unowned] (steps calls)))
          (is (= [id [(str id "-gateway") (str id "-net")]] (subvec (last @calls) 2))))))))

(deftest ^{:stratum 2} test-a-release-with-no-gateway-record-removes-the-capsule-and-names-what-remains
  (let [unowned (result/err :egress/gateway-unowned "left" {:containers ["x-gateway"] :networks ["x-net"]})]
    (with-fake-runtime {#'sidecar/check-unowned (fn [& _] unowned)}
      (fn [calls]
        (let [released (proto/release-environment! (executor) (support/capsule-name task-id support/attempt))]
          (testing "given resources with the gateway's names and no record → :egress/gateway-unowned; the capsule removed"
            (is (= :egress/gateway-unowned (fx/code released)))
            (is (= ["x-gateway"] (get-in released [:error :data :containers])))
            (is (= [:stop :remove] (steps calls)) "nothing of the gateway is stopped or removed")))))
    (with-fake-runtime {}
      (fn [calls]
        (let [ex (executor)
              id (get-in (acquire! ex fx/governed) [:data :environment-id])]
          (proto/release-environment! ex id)
          (testing "given a gateway already released → a second release checks its names and, none left, succeeds"
            (is (:ok? (proto/release-environment! ex id)))
            (is (= [:sidecar-release :stop :remove :check-unowned] (subvec (steps calls) 6)))))))))

(deftest ^{:stratum 2} test-a-refused-gateway-creates-nothing
  (with-fake-runtime {}
    (fn [calls]
      (testing "given :none or an executor without records → its refusal before the image build, no runtime call"
        (is (= :egress/gateway-needs-network (fx/code (acquire! (executor) (assoc fx/governed :network-profile :none)))))
        (is (= :egress/gateway-unrecorded (fx/code (acquire! (assoc (executor) :gateways nil) fx/governed))))
        (is (empty? @calls)))
      (testing "given a provider variable in the env → the gate's refusal after the image build, nothing created"
        (is (= :egress/provider-mode-unsupported
               (fx/code (acquire! (executor) (assoc-in fx/governed [:env "CLAUDE_CODE_USE_VERTEX"] "1")))))
        (is (= [:build] (steps calls)))))))

(deftest ^{:stratum 2} test-an-unqualified-runtime-is-refused-before-anything-and-read-once
  (let [reads (atom 0)]
    (with-fake-runtime {#'network/runtime-facts (fn [_] (swap! reads inc) (assoc fx/qualified-facts :rootless "true"))}
      (fn [calls]
        (let [ex (executor)]
          (testing "given a launch without the key → the facts are not read"
            (acquire! (executor) (dissoc fx/governed :model-gateway/backend))
            (is (zero? @reads))
            (reset! calls []))
          (testing "given live facts the qualification does not accept → refused before the image build"
            (is (= :egress/runtime-unqualified (fx/code (acquire! ex fx/governed))))
            (is (empty? @calls)))
          (testing "given a second gateway launch on the same executor → the facts are not read again"
            (acquire! ex fx/governed)
            (is (= 1 @reads))))))))

(deftest ^{:stratum 2} test-each-failure-after-the-sidecar-releases-it
  (testing "given a sidecar that does not start → no capsule is created and nothing is recorded"
    (with-fake-runtime {#'sidecar/start! (constantly (result/err :egress/gateway-start-failed "no"))}
      (fn [calls]
        (let [ex (executor)]
          (is (= :egress/gateway-start-failed (fx/code (acquire! ex fx/governed))))
          (is (not-any? #{:create :sidecar-release} (steps calls)))
          (is (empty? @(:gateways ex)))))))
  (doseq [[what overrides expected]
          [["a create that fails"
            {#'oci-ctr/create-container (constantly (result/err :container-create-failed "no"))}
            :container-create-failed]
           ["a create that throws"
            {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))}
            :acquire-failed]
           ["an attach that fails"
            {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))}
            :egress/network-attach-failed]]]
    (testing (str "given " what " → the capsule, then the sidecar, is released")
      (with-fake-runtime overrides
        (fn [calls]
          (let [ex (executor)]
            (is (= expected (fx/code (acquire! ex fx/governed))))
            (is (= :sidecar-release (last (steps calls))))
            (is (empty? @(:gateways ex)))))))))

(deftest ^{:stratum 2} test-a-rollback-keeps-the-gateways-failed-release
  (doseq [[what overrides expected] rollbacks]
    (with-fake-runtime (assoc overrides #'sidecar/release! (constantly (result/err :egress/gateway-release-failed "busy")))
      (fn [_]
        (testing (str "given " what " and a sidecar release that fails → that failure, with the gateway's under it")
          (let [r (acquire! (executor) fx/governed)]
            (is (= expected (fx/code r)))
            (is (= :egress/gateway-release-failed (get-in r [:error :data :model-gateway :code])))))))))

(deftest ^{:stratum 2} test-a-rollback-releases-the-gateway-before-deleting-the-directory
  (let [delete session-files/delete-tree!]
    (doseq [[what overrides] rollbacks]
      (let [root (session-files/root!)]
        (with-fake-runtime (assoc overrides #'session-files/delete-tree! (fn [_] (throw (java.io.IOException. "busy"))))
          (fn [calls]
            (testing (str "given " what " and a directory delete that throws → the acquire fails; its gateway released")
              (is (= :acquire-failed (fx/code (acquire! (assoc (executor) :session-root (delay root)) fx/governed))))
              (is (some #{:sidecar-release} (steps calls))))))
        (delete root)))))

(deftest ^{:stratum 2} test-a-launch-without-the-key-never-joins-a-record-left-under-its-name
  (with-fake-runtime {}
    (fn [calls]
      (let [ex (executor)]
        (reset! (:gateways ex) {(support/capsule-name task-id support/attempt) {:attempt "earlier" :capsule-attach ["old-net"]}})
        (testing "given a record an earlier acquisition left under the name → a launch without the key joins no network"
          (is (:ok? (acquire! ex (dissoc fx/governed :model-gateway/backend))))
          (is (not-any? #{:connect} (steps calls))))))))

(deftest ^{:stratum 2} test-a-refused-or-unbuilt-launch-makes-no-session-directory
  (doseq [[what overrides env-config expected]
          [["a gateway refusal" {} (assoc fx/governed :network-profile :none) :egress/gateway-needs-network]
           ["an image build that fails" {#'oci-image/ensure-task-image! (constantly (result/err :image-build-failed "no"))}
            fx/governed :image-build-failed]]]
    (with-fake-runtime overrides
      (fn [_]
        (let [root (delay (throw (ex-info "the session root was made" {})))]
          (testing (str "given " what " → that failure, and the session root never made")
            (is (= expected (fx/code (acquire! (assoc (executor) :session-root root) env-config))))
            (is (not (realized? root)))))))))

(deftest ^{:stratum 2} test-a-failed-acquire-leaves-another-acquisitions-gateway-of-the-same-name
  (with-fake-runtime {#'sidecar/start! (constantly (result/err :egress/gateway-start-failed "name in use"))}
    (fn [calls]
      (let [ex    (executor)
            other {:attempt "another-attempt" :sidecar "held"}]
        (reset! (:gateways ex) {(support/capsule-name task-id support/attempt) other})
        (testing "given a sidecar name another acquisition holds → start fails; that gateway stays, unreleased"
          (is (= :egress/gateway-start-failed (fx/code (acquire! ex fx/governed))))
          (is (not-any? #{:sidecar-release} (steps calls)))
          (is (= other (get @(:gateways ex) (support/capsule-name task-id support/attempt)))))))))

(deftest ^{:stratum 2} test-a-capsule-that-is-not-removed-still-releases-its-gateway
  (with-fake-runtime {#'oci-ctr/remove-container (constantly (result/err :release-failed "busy"))}
    (fn [calls]
      (let [ex       (executor)
            id       (get-in (acquire! ex fx/governed) [:data :environment-id])
            released (proto/release-environment! ex id)]
        (testing "given a capsule whose removal fails → that failure with the gateway's evidence; the sidecar released"
          (is (= :release-failed (fx/code released)))
          (is (= {:requests 0} (get-in released [:error :data :model-gateway :evidence/model-gateway])))
          (is (= :sidecar-release (last (steps calls)))))))))

(deftest ^{:stratum 2} test-an-acquire-abandoned-at-its-deadline-releases-the-gateway
  (let [late     (promise)
        released (promise)]
    (with-fake-runtime {#'oci-ctr/create-container (fn [& _]
                                                     ;; Past the deadline, whose interrupt it ignores.
                                                     (while (not (realized? late)) (Thread/onSpinWait))
                                                     (result/ok {:container-id "id"}))
                        #'sidecar/release!         (fn [_ record]
                                                     (deliver released record)
                                                     (result/ok {:released? true}))}
      (fn [calls]
        (let [ex (executor)]
          (testing "given a create that finishes ok after the deadline → a timeout; the capsule, then its gateway, released"
            (is (= :timeout (fx/code (acquire! ex (assoc fx/governed :acquisition-timeout-ms 20)))))
            (deliver late true)
            (is (= "x-gateway" (:sidecar (deref released 5000 nil))) "the late ok acquire is released")
            (is (= [:stop :remove] (take-last 2 (steps calls))) "its capsule first")))))))

(deftest ^{:stratum 2} test-a-late-release-of-an-earlier-acquisition-leaves-a-later-one
  (let [attempts (atom ["11111111-0000-4000-8000-000000000000" "22222222-0000-4000-8000-000000000000"])]
    (with-fake-runtime {#'oci-ctr/new-attempt #(ffirst (swap-vals! attempts rest))}
      (fn [calls]
        (let [ex      (executor)
              earlier (get-in (acquire! ex fx/governed) [:data :environment-id])
              _       (proto/release-environment! ex earlier)
              later   (get-in (acquire! ex fx/governed) [:data :environment-id])]
          (reset! calls [])
          (proto/release-environment! ex earlier)
          (testing "given two acquisitions of one task → each its own capsule name"
            (is (= [(support/capsule-name task-id "11111111") (support/capsule-name task-id "22222222")] [earlier later])))
          (testing "given a second release of the earlier one after the later acquired → nothing of the later is touched"
            (is (not-any? #{later} (mapcat rest @calls)))
            (is (contains? @(:gateways ex) later))))))))
