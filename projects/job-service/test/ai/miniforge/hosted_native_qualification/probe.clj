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
(ns ai.miniforge.hosted-native-qualification.probe
  "Service probes and safe observations for a single generated worker run."
  (:require
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.interface :as service]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util HexFormat]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} native-schema
  [:map {:closed true}
   [:run-id :uuid] [:lease-sha256 contract/Sha256Hex]
   [:session-sha256 contract/Sha256Hex] [:process-sha256 contract/Sha256Hex]
   [:guest-sha256 contract/Sha256Hex] [:tool-sha256 contract/Sha256Hex]
   [:usage-sha256 contract/Sha256Hex] [:governed-requests [:int {:min 1}]]
   [:codex-version [:= "0.177.3"]] [:agents-api-absent? [:= true]]])

(def ^{:stratum 0} cleanup-schema
  [:map {:closed true} [:run-id [:maybe :uuid]] [:idempotency-key :string]
   [:receipt-sha256 contract/Sha256Hex] [:released? [:= true]] [:credentials-withdrawn? [:= true]]])

(defn- ^{:stratum 0} thrown-value? [x]
  (not (instance? Throwable x)))

(defn- ^{:stratum 0} digest [^String text]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text StandardCharsets/UTF_8))))

(defn ^{:stratum 0} row [id passed? observed]
  {:criterion/id id :criterion/status (if passed? :status/pass :status/fail)
   :criterion/observed observed})

(defn ^{:stratum 0} submit [svc material! key body]
  (service/submit! svc (material! {:operation :submit :body body :idempotency-key key}) key body))

(defn- ^{:stratum 0} read-job [svc material! id]
  (service/inspect svc (material! {:operation :inspect :run-id id}) id))

(def ^{:stratum 0} ^:private poll-ms
  "Short local service polling interval to observe completion promptly."
  250)

(defn- ^{:stratum 0} artifact-match [svc material! id expected]
  (let [answer (service/artifacts svc (material! {:operation :artifacts :run-id id}) id)]
    (when (m/validate contract/Artifacts answer)
      (some #(when (= expected (:sha256 %)) (select-keys % [:artifact-id :sha256])) (:artifacts answer)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} attempt [f]
  ;; Adapter exceptions can contain target paths, bearer material or payloads.
  (try+ (f)
        (catch thrown-value? _ nil)
        (catch Exception _ nil)
        (catch AssertionError _ nil)))

(defn ^{:stratum 1} fixture []
  (let [nonce (str (random-uuid))
        expected (str "native qualification " nonce "\n")]
    {:idempotency-key nonce :path "qualification.txt" :expected expected
     :expected-sha256 (digest expected)
     :task (str "Create qualification.txt containing exactly this line and a final newline: native qualification " nonce)}))

(defn- ^{:stratum 1} await-job [svc material! id timeout-ms]
  (let [start (System/nanoTime)]
    (loop []
      (let [job (read-job svc material! id)]
        (cond
          (>= (.toMillis TimeUnit/NANOSECONDS (- (System/nanoTime) start)) timeout-ms) nil
          (not (m/validate contract/Job job)) nil
          (not= id (:run-id job)) nil
          (#{:completed :failed :cancelled} (get-in job [:execution :state])) job
          :else (do (Thread/sleep (min poll-ms timeout-ms)) (recur)))))))

(defn- ^{:stratum 1} native-proof [svc material! observe! id]
  (let [proof (observe! id)
        receipts (service/receipts svc (material! {:operation :receipts :run-id id}) id)
        hashes (set (map :sha256 (:receipts receipts)))]
    (when (and (m/validate contract/Receipts receipts) (m/validate native-schema proof) (= id (:run-id proof))
               (not= (:tool-sha256 proof) (:usage-sha256 proof))
               (every? hashes [(:tool-sha256 proof) (:usage-sha256 proof)]))
      proof)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execution-rows [svc {:keys [material! fixture-sha256! observe!]} id expected timeout-ms]
  (let [job (attempt #(await-job svc material! id timeout-ms))
        execution (:execution job)
        artifact (attempt #(artifact-match svc material! id expected))
        fixture-ok? (= expected (attempt #(fixture-sha256! id)))
        proof (attempt #(native-proof svc material! observe! id))]
    [(row :execution (= {:state :completed :attempt 1} execution) {:run-id id :execution execution})
     (row :fixture (and artifact fixture-ok?) {:artifact artifact :expected-sha256 expected :independent-match? fixture-ok?})
     (row :native (some? proof) (or proof {}))]))

(defn ^{:stratum 2} release-row [{:keys [release!]} id key]
  (let [proof (attempt #(release! {:run-id id :idempotency-key key}))
        verified? (and (m/validate cleanup-schema proof) (= id (:run-id proof)) (= key (:idempotency-key proof)))]
    (row :cleanup verified? (if verified? proof {:run-id id :idempotency-key key}))))
