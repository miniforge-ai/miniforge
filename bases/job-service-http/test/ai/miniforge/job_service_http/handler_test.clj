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
(ns ai.miniforge.job-service-http.handler-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service-http.interface :as http]
   [ai.miniforge.job-service.interface :as service]
   [clojure.test :refer [deftest is testing]])
  (:import [java.io ByteArrayInputStream]
           [java.nio.charset StandardCharsets]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-id #uuid "00000000-0000-0000-0000-000000000001")

(defn- ^{:stratum 0} stream [text]
  (ByteArrayInputStream. (.getBytes ^String text StandardCharsets/UTF_8)))

(defn- ^{:stratum 0} request [method path & [options]]
  (merge {:request-method method :uri path :headers {}} options))

(defn- ^{:stratum 0} error-code [response]
  (:error (contract/read-value contract/ErrorBody (:body response))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-refused-resource-limits-name-the-unsupported-capability
  (let [handler (http/handler {} {:max-body-bytes 256})
        refused (anomaly/sub-anomaly :unsupported :anomalies.job-service/unsupported-resource-limits
                                     "private fixture" {:job-service/error :unsupported})]
    (with-redefs [service/submit! (constantly refused)]
      (let [response (handler (request :post "/v1/jobs" {:body (stream "{}")}))
            error (contract/read-value contract/ErrorBody (:body response))]
        (is (= 422 (:status response)))
        (is (= :unsupported (:error error)))
        (is (= "The configured runner cannot enforce these resource limits" (:message error)))))))

(deftest ^{:stratum 1} test-submit-preserves-the-signed-request
  (testing "given a submit → the service sees the same body bytes and idempotency key"
    (let [captured (atom [])
          handler (http/handler {} {:max-body-bytes 256})
          payload "{\"inputs\":{\"city\":\"Zürich\"}}"
          headers {"idempotency-key" "same-key" "content-type" "application/json"}]
      (with-redefs [service/submit! (fn [_ material key body]
                                      (reset! captured [material key body])
                                      {:job-service/run-id run-id :job-service/created? false})]
        (let [response (handler (request :post "/v1/jobs" {:headers headers :body (stream payload)}))
              [material key body] @captured]
          (is (= 200 (:status response)))
          (is (= {:run-id run-id} (contract/read-value contract/JobRef (:body response))))
          (is (= ["same-key" payload] [key body]))
          (is (= {:request/method "POST" :request/target "/v1/jobs"
                  :request/idempotency-key "same-key" :request/content-type "application/json"}
                 (dissoc (:material/request material) :request/body-sha256)))
          (is (= "80c0039de0b42bdb1895338b7ff11ed08907cf852d93d074923ba9060e0a3334"
                 (get-in material [:material/request :request/body-sha256]))))))))

(deftest ^{:stratum 1} test-submit-conflict-is-a-contract-refusal
  (testing "given a conflicting idempotency key → submit returns the sanitized conflict"
    (let [handler (http/handler {} {:max-body-bytes 256})]
      (with-redefs [service/submit! (constantly
                                     (anomaly/anomaly :conflict "private diagnostic"
                                                      {:job-service/error :key-conflict}))]
        (let [response (handler (request :post "/v1/jobs" {:body (stream "{}")}))]
          (is (= 409 (:status response)))
          (is (= :key-conflict (error-code response)))
          (is (not (.contains ^String (:body response) "private diagnostic"))))))))

(deftest ^{:stratum 1} test-http-refusals-do-not-reach-operations
  (testing "given wrong method, duplicate query or an oversized body → a contract reply before service dispatch"
    (let [handler (http/handler {} {:max-body-bytes 4})
          path (str "/v1/jobs/" run-id "/events")
          wrong-method (handler (request :get "/v1/jobs"))
          duplicate-query (handler (request :get path {:query-string "cursor=1.a&cursor=2.b"}))
          too-large (handler (request :post "/v1/jobs" {:body (stream "12345")}))]
      (is (= [405 400 413] (mapv :status [wrong-method duplicate-query too-large])))
      (is (= "POST" (get-in wrong-method [:headers "Allow"])))
      (is (= (repeat 3 :invalid-request) (map error-code [wrong-method duplicate-query too-large]))))))

(deftest ^{:stratum 1} test-event-cursor-and-service-refusals
  (testing "given an events request → the raw query is signed and the request cursor reaches the service"
    (let [handler (http/handler {} {:max-body-bytes 256})
          uri (str "/v1/jobs/" run-id "/events")
          query "cursor=2.ab"
          captured (atom [])]
      (with-redefs [service/events (fn [_ material id cursor]
                                     (reset! captured [(get-in material [:material/request :request/target]) id cursor])
                                     (anomaly/anomaly :unauthorized "private diagnostic" {:job-service/error :not-found}))]
        (let [response (handler (request :get uri {:query-string query}))]
          (is (= [(str uri "?" query) run-id "2.ab"] @captured))
          (is (= 404 (:status response)))
          (is (= :not-found (error-code response)))
          (is (not (.contains ^String (:body response) "private diagnostic"))))))))

(deftest ^{:stratum 1} test-submit-body-decoding-and-read-boundaries
  (let [handler (http/handler {} {:max-body-bytes 4})
        oversized (stream "1234567890")
        submitted (atom [])]
    (with-redefs [service/submit! (fn [_ _ _ body]
                                    (swap! submitted conj body)
                                    {:job-service/run-id run-id})]
      (doseq [bytes [[195 40] [226 130]]]
        (let [response (handler (request :post "/v1/jobs"
                                         {:body (ByteArrayInputStream. (byte-array (map unchecked-byte bytes)))}))]
          (is (= 400 (:status response)))
          (is (= :invalid-request (error-code response)))))
      (is (= 413 (:status (handler (request :post "/v1/jobs" {:body oversized})))))
      (is (= 5 (.available ^ByteArrayInputStream oversized)))
      (is (= [] @submitted))
      (is (= 200 (:status (handler (request :post "/v1/jobs" {:body (stream "1234")})))))
      (is (= ["1234"] @submitted)))))

(deftest ^{:stratum 1} test-discovery-dispatch
  (let [handler (http/handler {} {:max-body-bytes 256})
        calls (atom [])
        target #(get-in % [:material/request :request/target])
        workflows [{:id "sample" :version "1.0.0" :input-schema {}}]
        schema-text (contract/schema-document "submit-request")]
    (with-redefs [service/describe (fn [_ material] (swap! calls conj (target material)) contract/service-descriptor)
                  service/schema (fn [_ material name] (swap! calls conj [(target material) name]) schema-text)
                  service/workflows (fn [_ material] (swap! calls conj (target material)) workflows)]
      (let [[description schema catalog :as responses]
            (mapv #(handler (request :get %)) ["/v1" "/v1/schemas/submit-request" "/v1/workflows"])]
        (is (= [200 200 200] (mapv :status responses)))
        (is (= ["/v1" ["/v1/schemas/submit-request" "submit-request"] "/v1/workflows"] @calls))
        (is (= contract/service-descriptor (contract/read-value contract/ServiceDescriptor (:body description))))
        (is (= schema-text (:body schema)))
        (is (= {:workflows workflows} (contract/read-value contract/Workflows (:body catalog))))))))

(deftest ^{:stratum 1} test-health-routes
  (testing "given a stopped or degraded store → liveness stays up and write readiness is unavailable"
    (let [handler (http/handler {} {:max-body-bytes 256})]
      (with-redefs [service/readiness (constantly {:readiness/write? false})]
        (is (= 204 (:status (handler (request :get "/v1/health/live")))))
        (let [ready (handler (request :get "/v1/health/ready"))]
          (is (= 503 (:status ready)))
          (is (= :not-write-ready (error-code ready))))))))

(deftest ^{:stratum 1} test-controls-dispatch-signed-requests-and-projected-state
  (let [handler (http/handler {} {:max-body-bytes 256})
        path (str "/v1/jobs/" run-id "/controls")
        control-id #uuid "00000000-0000-0000-0000-000000000002"
        queued {:control-id control-id :kind :cancel :state :queued
                :requested-at (Instant/parse "2026-12-13T08:00:00Z")}
        seen (atom [])]
    (with-redefs [service/queue-control! (fn [_ material id body]
                                           (swap! seen conj [(get-in material [:material/request :request/target]) id body])
                                           queued)
                  service/inspect-control (fn [_ material id control]
                                            (swap! seen conj [(get-in material [:material/request :request/target]) id control])
                                            queued)]
      (let [target (str path "/" control-id)
            sent (handler (request :post path {:body (stream "{}")}))
            read (handler (request :get target))]
        (is (= [202 200] (mapv :status [sent read])))
        (is (= [[path run-id "{}"] [target run-id control-id]] @seen))
        (is (= [queued queued] (mapv #(contract/read-value contract/ControlStatus (:body %)) [sent read])))
        (is (= 400 (:status (handler (request :get (str path "/wrong-id"))))))
        (is (= 2 (count @seen))))
      (with-redefs [service/queue-control! (constantly (anomaly/anomaly :conflict "old revision"
                                                                        {:job-service/error :stale}))]
        (let [stale (handler (request :post path {:body (stream "{}")}))]
          (is (= 409 (:status stale)))
          (is (= :stale (error-code stale))))))))

(deftest ^{:stratum 1} test-evidence-routes-return-scoped-refusals-and-metadata
  (let [handler (http/handler {} {:max-body-bytes 256})
        path (str "/v1/jobs/" run-id)
        artifact-id #uuid "00000000-0000-0000-0000-000000000012"
        artifact {:artifact-id artifact-id :sha256 (apply str (repeat 64 "a"))
                  :size-bytes 3 :media-type "text/plain"}
        asked (atom nil)]
    (with-redefs [service/artifacts (constantly {:artifacts [artifact]})
                  service/artifact (fn [_ _ id artifact-id]
                                     (reset! asked [id artifact-id])
                                     artifact)
                  service/receipts (constantly (anomaly/anomaly :not-found "private provider detail"
                                                                {:job-service/error :not-found}))]
      (let [listing (handler (request :get (str path "/artifacts")))
            entry (handler (request :get (str path "/artifacts/" artifact-id)))
            refused (handler (request :get (str path "/receipts")))]
        (is (= [200 200 404] (mapv :status [listing entry refused])))
        (is (= [run-id artifact-id] @asked))
        (is (= {:artifacts [artifact]} (contract/read-value contract/Artifacts (:body listing))))
        (is (= artifact (contract/read-value contract/ArtifactRef (:body entry))))
        (is (= :not-found (error-code refused)))))))

(deftest ^{:stratum 1} test-control-replay-returns-the-current-effect-state
  (let [handler (http/handler {} {:max-body-bytes 256})
        path (str "/v1/jobs/" run-id "/controls")
        at (Instant/parse "2026-12-13T08:00:00Z")
        base {:control-id run-id :kind :cancel :requested-at at}
        applied {:state :applied :applied-at (.plusSeconds at 1)}
        verified (assoc applied :state :verified :verified-at (.plusSeconds at 2))]
    (doseq [status [applied verified {:state :refused}]]
      (let [current (merge base status)]
        (with-redefs [service/queue-control! (constantly current)]
          (let [answer (handler (request :post path {:body (stream "{}")}))]
            (is (= 200 (:status answer)))
            (is (= current (contract/read-value contract/ControlStatus (:body answer))))))))))

(deftest ^{:stratum 1} test-artifact-content-is-served-as-an-attachment
  (let [handler (http/handler {} {:max-body-bytes 256})
        path (str "/v1/jobs/" run-id "/artifacts/" run-id "/content")]
    (with-redefs [service/artifact-content (constantly (byte-array [102 111 111]))]
      (let [{:keys [status headers body]} (handler (request :get path))]
        (is (= 200 status))
        (is (= [102 111 111] (vec body)))
        (is (= {"Content-Type" "application/octet-stream" "Content-Disposition" "attachment"
                "X-Content-Type-Options" "nosniff" "Cache-Control" "no-store"}
               headers))))))

(deftest ^{:stratum 1} test-unavailable-artifact-content-returns-a-json-refusal
  (let [handler (http/handler {} {:max-body-bytes 256})
        path (str "/v1/jobs/" run-id "/artifacts/" run-id "/content")]
    (with-redefs [service/artifact-content
                  (constantly (anomaly/sub-anomaly :unsupported :anomalies.job-service/artifact-content-unavailable
                                                   "Fixture provider detail" {:job-service/error :unsupported}))]
      (let [{:keys [status headers body]} (handler (request :get path))]
        (is (= 422 status))
        (is (= {"Content-Type" "application/json" "Cache-Control" "no-store"} headers))
        (is (= {:error :unsupported :message "Artifact downloads are disabled or this artifact exceeds the download limit"}
               (contract/read-value contract/ErrorBody body)))))))

(comment
  (test-health-routes))
