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
(ns ai.miniforge.cli.workflow-runner.sandbox-test
  "Tests for container sandbox setup."
  (:require
   [ai.miniforge.cli.workflow-runner.sandbox :as sut]
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as clone-target]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} prepare-sandbox-bootstraps-the-repo-at-acquire-test
  (testing "the repo and branch go to acquire-environment!, so the executor's
            bootstrap clones with a credential and records the remote that
            persist/restore and release authenticate against; there is no
            separate clone afterwards"
    (let [acquired (atom nil)
          cloned?  (atom false)]
      (with-redefs [dag/prepare-runtime-executor! (fn [_] (dag/ok {:executor :executor}))
                    dag/acquire-environment!      (fn [_ _ env-config]
                                                    (reset! acquired env-config)
                                                    (dag/ok {:environment-id "env-1"}))
                    dag/clone-and-checkout!       (fn [& _] (reset! cloned? true) (dag/ok {}))
                    clone-target/infer-repo-url   (fn [_ _] "https://github.com/o/r.git")
                    clone-target/infer-branch     (fn [_ _] "feature/x")]
        (let [r (sut/prepare-sandbox {} {} nil)]
          (is (dag/ok? r))
          (is (= "env-1" (:environment-id (dag/unwrap r))))
          (is (= {:repo-url "https://github.com/o/r.git" :branch "feature/x"} @acquired))
          (is (false? @cloned?)))
        (testing "a governed run's deadline, set on the context first, goes to
                  the capsule, whose executor gives it the time left at launch"
          (let [deadline (+ (System/currentTimeMillis) 60000)]
            (sut/setup-sandbox-context {:run-time-limit {:deadline-ms deadline}} true {} {} true)
            (is (= deadline (:deadline-ms @acquired)))))))))

(deftest ^{:stratum 0} setup-sandbox-context-carries-the-capsule-metadata-test
  (testing "the acquired capsule's metadata reaches the run's context, so a
            governed run can warn about its egress (N11-delta-2 EG.41)"
    (with-redefs [dag/prepare-runtime-executor! (fn [_] (dag/ok {:executor :executor}))
                  dag/acquire-environment!      (fn [& _] (dag/ok {:environment-id "env-1"
                                                                   :metadata {:egress/open? true}}))
                  clone-target/infer-repo-url   (fn [_ _] "https://github.com/o/r.git")
                  clone-target/infer-branch     (fn [_ _] "main")]
      (let [[context _release] (sut/setup-sandbox-context {} true {} {} true)]
        (is (= {:egress/open? true} (:environment-metadata context)))))))

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads when a run starts."
  1000000)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} setup-at
  "`setup-sandbox-context` for a run whose 1 s limit started at
   `start-ms`, with the clock at NOW-MS and ACQUIRE as the capsule's
   acquisition. Its cleanup, when it gives one, is run. Returns [context
   prepared released]: PREPARED the config each `prepare-runtime-executor!`
   call got, RELEASED the [executor environment-id] each release got."
  [now-ms acquire]
  (let [prepared (atom [])
        released (atom [])
        now      (atom now-ms)]
    (with-redefs [clock/now-ms                  (fn [] @now)
                  dag/prepare-runtime-executor! (fn [config] (swap! prepared conj config) (dag/ok {:executor :executor}))
                  dag/acquire-environment!      (fn [_ _ env-config] (acquire now env-config))
                  dag/release-environment!      (fn [executor env-id] (swap! released conj [executor env-id]))
                  clone-target/infer-repo-url   (fn [_ _] "https://github.com/o/r.git")
                  clone-target/infer-branch     (fn [_ _] "main")]
      (let [[context cleanup] (sut/setup-sandbox-context
                               {:run-time-limit {:time-limit-ms 1000 :deadline-ms (+ start-ms 1000)}}
                               true {} {} true)]
        (when cleanup (cleanup))
        [context @prepared @released]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sandbox-past-the-deadline-gives-the-runs-timeout
  (testing "given a deadline → no image is built before the capsule's
            acquisition, which builds a missing one by the deadline, and
            runtime selection gets the deadline"
    (let [[_ prepared] (setup-at start-ms (fn [_ _] (dag/ok {:environment-id "env-1"})))]
      (is (= [false (+ start-ms 1000)] ((juxt :ensure-image? :deadline-ms) (first prepared))))))
  (testing "given a deadline passed before setup → nothing is probed, and
            the run carries its timeout"
    (let [[context prepared] (setup-at (+ start-ms 2000) (fn [_ _] (dag/ok {:environment-id "env-1"})))]
      (is (empty? prepared))
      (is (= :anomalies.executor/timeout
             (:anomaly/category (:execution/timed-out-before-start context))))
      (is (nil? (:sandbox-error context)))))
  (testing "given an acquisition that fails after the deadline → the run's
            timeout, with the acquisition's error code as its cause"
    (let [[context] (setup-at start-ms (fn [now _]
                                         (reset! now (+ start-ms 2000))
                                         (dag/err :timeout "deadline")))]
      (is (= :timeout (:timeout/cause (:execution/timed-out-before-start context))))
      (is (nil? (:sandbox-error context)))))
  (testing "given a capsule returned after the deadline → the run's timeout, the capsule in
            the context for the run's evidence, and released by the cleanup"
    (let [[context _ released] (setup-at start-ms (fn [now _]
                                                    (reset! now (+ start-ms 2000))
                                                    (dag/ok {:environment-id "env-1"
                                                             :metadata {:image-digest "sha256:late"}})))]
      (is (= :anomalies.executor/timeout
             (:anomaly/category (:execution/timed-out-before-start context))))
      (is (= [:executor "env-1" {:image-digest "sha256:late"}]
             ((juxt :executor :environment-id :environment-metadata) context)))
      (is (= [[:executor "env-1"]] released))))
  (testing "given an acquisition that fails before the deadline → a
            sandbox error"
    (let [[context] (setup-at start-ms (fn [_ _] (dag/err :acquire-failed "no")))]
      (is (= :acquire-failed (get-in context [:sandbox-error :error :code])))
      (is (nil? (:execution/timed-out-before-start context))))))
