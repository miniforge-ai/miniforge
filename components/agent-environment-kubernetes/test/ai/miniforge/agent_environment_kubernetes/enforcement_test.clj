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
(ns ai.miniforge.agent-environment-kubernetes.enforcement-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.enforcement :as enforcement]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} made
  "What the namespace create answers for the check's namespace."
  (fx/result 0 (json/generate-string {:metadata {:name "miniforge-agent-environment-probe-x1"}})))

(def ^{:stratum 0} admitted
  "What a server-side dry run answers when nothing refused it."
  (fx/result 0 "pod/probe-x1"))

(defn- ^{:stratum 0} dry-run? [call] (some #{"--dry-run=server"} (:args call)))

(defn- ^{:stratum 0} rounds-of
  "A round answering each of `answers` in turn: nil for refused, else the result not refused."
  [answers]
  (let [left (atom answers)]
    (fn [] (let [answer (first @left)] (swap! left rest) answer))))

(def ^{:stratum 0} found
  "The class read when the dedicated kernel's RuntimeClass is installed with no scheduling of its own."
  {fx/kata {:nodeSelector {} :tolerations []}})

(defn- ^{:stratum 0} check-pod-probe
  "The check-pod policy's probe for `settings`, given the class read `by-class`."
  [settings by-class]
  (:probe/manifest (first (filter #(= "miniforge-agent-environment-check-pods" (:probe/policy %))
                                  (enforcement/requests "ns" settings by-class)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-check-pod-probe-is-a-check-pod-the-provider-could-make
  (let [probe (check-pod-probe (fx/settings) found)]
    (testing "labelled as a readiness check at the first isolation level offered, placed for it, with no owner"
      (is (= ["true" "dedicated-kernel" fx/kata fx/kata-nodes nil "ns"]
             [(get-in probe [:metadata :labels manifests/check-label]) (get-in probe [:metadata :labels "miniforge.ai/isolation"])
              (get-in probe [:spec :runtimeClassName]) (get-in probe [:spec :nodeSelector])
              (get-in probe [:metadata :ownerReferences]) (get-in probe [:metadata :namespace])])))
    (is (= (:kubernetes/check-image (fx/settings)) (get-in probe [:spec :containers 0 :image]))))
  (testing "given the dedicated kernel's RuntimeClass missing → the shared kernel on the node default, which admission can place"
    (let [probe (check-pod-probe (fx/settings) {fx/kata nil})]
      (is (= ["shared-kernel" nil] [(get-in probe [:metadata :labels "miniforge.ai/isolation"]) (get-in probe [:spec :runtimeClassName])]))))
  (testing "given no level that can be placed → the first, so the class's refusal fails the check"
    (let [only-dedicated (update (fx/settings) :kubernetes/runtimes select-keys [:isolation/dedicated-kernel])
          probe (check-pod-probe only-dedicated {fx/kata nil})]
      (is (= ["dedicated-kernel" fx/kata] [(get-in probe [:metadata :labels "miniforge.ai/isolation"]) (get-in probe [:spec :runtimeClassName])])))))

(defn- ^{:stratum 1} checked
  "The check's outcome through a runner answering `answers` first, the
   namespace create with `made`, and every other dry run refused by its
   policy, the pod policy reading `fx/applied-digest` or `frozen`; the
   calls and pauses it made are kept in `calls` and `pauses`."
  [calls pauses answers & [frozen]]
  (let [run (fx/enforcing-runner calls (conj (vec answers) [["create" "-f" "-" "-o" "json"] made]) frozen)]
    (enforcement/failure (partial run nil) (fx/settings) found fx/applied-digest #(swap! pauses conj %))))

(deftest ^{:stratum 1} test-only-a-refusal-by-the-policy-counts
  (let [[ns-request] (enforcement/requests "ns" (fx/settings) found)
        policy (:probe/policy ns-request)
        message (:probe/message ns-request)]
    (testing "given the policy's own refusal → refused"
      (is (enforcement/refused-by? policy message
                                   (fx/failed-with (str "The namespaces \"\" is invalid: : ValidatingAdmissionPolicy '" policy
                                                        "' with binding '" policy "' denied request: " message " that enforce ...")))))
    (testing "given an RBAC refusal, another policy's refusal, or an admitted request → not refused"
      (is (not (enforcement/refused-by? policy message (fx/refusal "Forbidden"))))
      (is (not (enforcement/refused-by? policy message fx/policy-refusal)))
      (is (not (enforcement/refused-by? policy message admitted)))
      (is (not (enforcement/refused-by? policy message fx/unsent))))
    (testing "given another policy refusing with the same message, or this policy refusing for another reason → not refused"
      (is (not (enforcement/refused-by? policy message
                                        (fx/failed-with (str "ValidatingAdmissionPolicy 'cluster-own' with binding 'cluster-own' "
                                                             "denied request: " message)))))
      (is (not (enforcement/refused-by? policy message
                                        (fx/failed-with (str "ValidatingAdmissionPolicy '" policy "' with binding '" policy
                                                             "' denied request: failed to configure binding: no params found"))))))))

(deftest ^{:stratum 1} test-the-parameter-probe-counts-only-the-digest-applied
  (let [{:probe/keys [policy message]} (peek (enforcement/with-parameter-probe (enforcement/requests "ns" (fx/settings) found) "digest-new"))]
    (testing "given the pod policy naming the digest applied → refused"
      (is (enforcement/refused-by? policy message (fx/probe-refusal "digest-new"))))
    (testing "given it naming another digest, or none → not refused, and read as a stale parameter"
      (is (not (enforcement/refused-by? policy message (fx/probe-refusal "digest-older"))))
      (is (not (enforcement/refused-by? policy message (fx/probe-refusal nil))))
      (is (every? enforcement/stale? [(fx/probe-refusal "digest-older") (fx/probe-refusal nil)])))
    (testing "given the pod policy finding no parameter → stale; another refusal or an admitted request → not"
      (let [by-pod-policy #(fx/failed-with (str "ValidatingAdmissionPolicy '" policy "' with binding '" policy "' denied request: " %))]
        (is (enforcement/stale? (by-pod-policy "failed to configure binding: no params found")))
        (is (not-any? enforcement/stale? [(by-pod-policy "the provider may create only pods labelled with an isolation level")
                                          fx/policy-refusal (fx/refusal "Forbidden") admitted]))))))

(deftest ^{:stratum 1} test-the-rounds-refused-must-run-in-a-row
  (let [schedule {:probe/required 3 :probe/rounds 30 :probe/pause-ms 1000}]
    (testing "given three refused rounds → passed after three, paused between them"
      (let [pauses (atom [])]
        (is (nil? (enforcement/unenforced (rounds-of [nil nil nil]) #(swap! pauses conj %) schedule)))
        (is (= [1000 1000] @pauses))))
    (testing "given a round not refused after two refused → the count starts again"
      (let [pauses (atom [])]
        (is (nil? (enforcement/unenforced (rounds-of [nil nil admitted nil nil nil]) #(swap! pauses conj %) schedule)))
        (is (= 5 (count @pauses)))))
    (testing "given no three refused rounds in a row within the rounds → policy-unenforced, holding the last not refused"
      (let [pauses (atom [])
            failure (enforcement/unenforced (rounds-of (cycle [nil nil admitted])) #(swap! pauses conj %) schedule)]
        (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype failure)))
        (is (= admitted (get-in failure [:anomaly/data :probe/unrefused])))
        (is (not (str/includes? (:anomaly/message failure) "restart")))
        (is (= 29 (count @pauses)))))
    (testing "given the last request not refused showing a stale parameter → the message names the fix"
      (let [failure (enforcement/unenforced (constantly (fx/probe-refusal "digest-older")) (constantly nil) schedule)]
        (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype failure)))
        (is (str/includes? (:anomaly/message failure) "restart the API server"))))))

(deftest ^{:stratum 1} test-a-throw-in-the-rounds-still-deletes-the-namespace
  (testing "given a pause that throws → the throw passed on, the namespace still deleted"
    (let [calls (atom [])
          run (fx/enforcing-runner calls [[["create" "-f" "-" "-o" "json"] made]])]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"pause failed"
                            (enforcement/failure (partial run nil) (fx/settings) found fx/applied-digest
                                                 (fn [_] (throw (ex-info "pause failed" {}))))))
      (is (= "delete" (first (:args (peek @calls))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-check-asks-as-the-probe-in-its-own-namespace
  (let [calls (atom [])
        pauses (atom [])
        failure (checked calls pauses [])
        [namespace-create binding-create] (take 2 @calls)
        dry-runs (filter dry-run? @calls)]
    (testing "given every request refused by its policy → passed after three rounds of eight"
      (is (nil? failure))
      (is (= 24 (count dry-runs)))
      (is (= "true" (get-in (json/parse-string (:stdin (last dry-runs))) ["metadata" "labels" "miniforge.ai/parameter-probe"])))
      (is (= [1000 1000] @pauses)))
    (testing "the namespace labelled as the provider's and the check's, then the probe's pod access there"
      (is (= {"app.kubernetes.io/managed-by" "miniforge-agent-environment" "miniforge.ai/install-probe" "true"
              "miniforge.ai/namespace-key" "true"
              "pod-security.kubernetes.io/enforce" "restricted" "pod-security.kubernetes.io/enforce-version" "latest"}
             (get-in (json/parse-string (:stdin namespace-create)) ["metadata" "labels"])))
      (is (= ["miniforge-agent-environment-probe-x1" "miniforge-agent-environment-provider-pods" [enforcement/account]]
             ((juxt (comp :namespace :metadata) (comp :name :roleRef) :subjects) (json/parse-string (:stdin binding-create) true)))))
    (testing "only the two room probes per round use the installer, and the namespace deleted last without waiting"
      (is (= {"--as=system:serviceaccount:miniforge-agent-environment:provider-probe" 18 "name" 6}
             (frequencies (map #(last (:args %)) dry-runs))))
      (is (= ["delete" "namespace" "miniforge-agent-environment-probe-x1" "--wait=false"] (:args (peek @calls)))))))

(deftest ^{:stratum 2} test-the-check-fails-when-a-request-is-never-refused
  (testing "given every request admitted → policy-unenforced after every round, the namespace still deleted"
    (let [calls (atom [])
          failure (checked calls (atom []) [[["create" "-f" "-" "--dry-run=server"] admitted]])]
      (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype failure)))
      (is (= 30 (count (filter dry-run? @calls))) "the first request each round, the round ending there")
      (is (= "delete" (first (:args (peek @calls)))))))
  (testing "given the pod policy reading an older parameter → policy-unenforced naming the fix, the namespace still deleted"
    (let [calls (atom [])
          failure (checked calls (atom []) [] "digest-older")]
      (is (= (fx/probe-refusal "digest-older") (get-in failure [:anomaly/data :probe/unrefused])))
      (is (str/includes? (:anomaly/message failure) "restart the API server"))
      (is (= "delete" (first (:args (peek @calls)))))))
  (testing "given the probe's binding refused → that refusal, no dry run, and the namespace still deleted"
    (let [calls (atom [])
          creates (atom [made (fx/refusal "Forbidden")])
          run (fx/enforcing-runner calls [])
          answered (fn [args stdin]
                     (let [result (run nil args stdin)]
                       (if (= ["create" "-f" "-" "-o" "json"] args)
                         (ffirst (swap-vals! creates rest))
                         result)))]
      (is (= (fx/refusal "Forbidden") (enforcement/failure answered (fx/settings) found fx/applied-digest (constantly nil))))
      (is (not-any? dry-run? @calls))
      (is (= "delete" (first (:args (peek @calls)))))))
  (testing "given the check's namespace not made → that failure, and no dry run"
    (let [calls (atom [])]
      (is (= fx/unreachable (checked calls (atom []) [[["create" "-f" "-" "-o" "json"] fx/unreachable]])))
      (is (not-any? dry-run? @calls))))
  (testing "given the namespace create answered with no JSON → output-unparseable, and no dry run"
    (let [calls (atom [])
          unparseable (fx/result 0 "namespace/miniforge-agent-environment-probe-x1 created")]
      (is (= :anomalies.agent-environment-kubernetes/output-unparseable
             (anomaly/subtype (checked calls (atom []) [[["create" "-f" "-" "-o" "json"] unparseable]]))))
      (is (not-any? dry-run? @calls)))))
