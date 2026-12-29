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
(ns ai.miniforge.worker-model-http.handler-test
  (:require
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model-http.interface :as gateway]
   [ai.miniforge.worker-model-http.json :as json]
   [ai.miniforge.worker-model-http.provider :as provider]
   [ai.miniforge.worker-model-http.response :as response]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]
   [org.httpkit.client :as http-client]
   [org.httpkit.server :as http-server])
  (:import [java.io ByteArrayInputStream]
           [java.net URI]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile
  {:model/profile :native-codex-responses :model/id "gpt-5.4-2026-03-05"
   :model/destination :openai/responses :model/policy-revision "fixture-r1"
   :model/max-input-chars 100000})

(defn ^{:stratum 0} post
  ([value] (post "fixture-token" value))
  ([token value]
   {:request-method :post :uri "/v1/responses"
    :headers {"authorization" (str "Bearer " token) "content-type" "application/json"}
    :body (ByteArrayInputStream. (.getBytes ^String (if (string? value) value (json/encode value))
                                            StandardCharsets/UTF_8))}))

(defn ^{:stratum 0} with-store [f]
  (let [dir (.toFile (Files/createTempDirectory "worker-model-http" (make-array FileAttribute 0)))]
    (try
      (f (.getCanonicalPath dir))
      (finally (doseq [entry (reverse (file-seq dir))] (io/delete-file entry))))))

(defn ^{:stratum 0} answer [id]
  (response/provider-result
   {"id" id "status" "completed" "usage" {"input_tokens" 9 "output_tokens" 2 "total_tokens" 11}
    "output" [{"type" "message" "id" "msg_fixture" "status" "completed" "role" "assistant"
               "content" [{"type" "output_text" "text" "fixture result" "annotations" []}]}]}))

(deftest ^{:stratum 0} test-provider-settings-validate-before-dispatch
  (let [settings {:provider/connect-timeout-ms 1000 :provider/read-timeout-ms 5000}]
    (is (fn? (gateway/openai-provider "fixture-provider-key" settings)))
    (is (nil? (gateway/openai-provider "fixture-provider-key" (assoc settings :provider/read-timeout-ms 0))))
    (is (nil? (gateway/openai-provider "fixture-provider-key" (assoc settings :provider/url "https://fixture.invalid"))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} turn
  {"model" (:model/id profile) "stream" true "store" false "tools" [] "tool_choice" "auto"
   "parallel_tool_calls" true "input" [{"type" "message" "role" "user" "id" "fixture-local-id"
                                        "content" [{"type" "input_text" "text" "fixture context"}]}]
   "include" ["reasoning.encrypted_content"] "client_metadata" {"ignored" "sandbox-only"}
   "prompt_cache_key" "sandbox-only"})

(defn ^{:stratum 1} ledger-fixture [dir finish!]
  (let [time (Instant/parse "2026-12-13T08:00:00Z")
        tenant (random-uuid)
        principal (random-uuid)
        run (random-uuid)
        task (random-uuid)
        lease {:lease/tenant-id tenant :lease/run-id run :lease/task-id task
               :lease/environment-uid "fictional" :lease/generation 1}
        binding {:worker/contract-version "agent-worker/v1" :worker/tenant-id tenant :worker/principal-id principal
                 :worker/run-id run :worker/task-id task :worker/environment-uid "fictional" :worker/lease-generation 1
                 :worker/grant-id (random-uuid) :worker/attempt 1 :worker/config-digest (apply str (repeat 64 "a"))}
        records (atom {})
        current (atom lease)
        permitted (atom true)
        calls (atom [])
        prepare! (fn [token pinned input]
                   (when (= "fixture-token" token)
                     (locking records
                       (or (some (fn [[id record]] (when (= input (:input record)) id)) @records)
                           (let [id (random-uuid)
                                 grant (grant/issue {:principal (str principal) :effect-class :effect/spend
                                                     :scope {:effect/id id} :constraints {:constraint/max-count 1}
                                                     :delegable? false :expires-at (.plusSeconds time 120)} time)
                                 auth {:model/audience :worker/codex-model :model/binding binding
                                       :model/acting {:acting/tenant-id tenant :acting/principal-id principal
                                                      :acting/established-at (str time)}
                                       :model/invocation-grant-id (:grant/id grant)}
                                 proposal (model/proposal pinned auth input)
                                 signed (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow})]
                             (is (= :proposed
                                    (:effect/state (effect/propose! dir {:effect-id id :effect-class :effect/spend
                                                                         :grant-id (:grant/id grant)
                                                                         :envelope-id (:envelope/id signed)
                                                                         :envelope signed :proposal proposal} time))))
                             (swap! records assoc id {:grant grant :auth auth :input input})
                             id)))))
        ports {:effect-directory dir :clock (constantly time)
               :authenticate! (fn [token id] (when (= "fixture-token" token) (get-in @records [id :auth])))
               :current-grant! (fn [id] (some (fn [{:keys [grant]}] (when (= id (:grant/id grant)) grant)) (vals @records)))
               :current-lease! (fn [_] {:model/lease @current :model/expires-at (.plusSeconds time 60)})
               :authorize! (fn [proposal input]
                             (and @permitted (= input (get-in @records [(:effect/id proposal) :input]))))
               :generate! (fn [call] (finish! (count (swap! calls conj call)) call))}]
    {:handler (gateway/handler ports prepare! profile) :calls calls :records records :lease current :policy permitted}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-one-exact-dispatch-with-sse-and-durable-receipt
  (with-store
    (fn [dir]
      (let [{:keys [handler records calls]} (ledger-fixture dir (fn [_ _] (answer "resp_fixture")))
            {:keys [status body headers]} (handler (post turn))
            incoming (json/decode (:model/input (first @calls)))
            id (first (keys @records))
            record (effect/read-record dir id)]
        (is (= 200 status))
        (is (= "text/event-stream" (get headers "content-type")))
        (is (str/includes? body "response.output_item.done"))
        (is (str/includes? body "fixture result"))
        (is (str/includes? body "response.completed"))
        (is (str/includes? body "\"total_tokens\":11"))
        (is (= false (get incoming "stream") (get incoming "store") (get incoming "parallel_tool_calls")))
        (is (= {"effort" "none"} (get incoming "reasoning")))
        (is (= "fixture context" (get-in incoming ["input" 0 "content" 0 "text"])))
        (is (not (str/includes? (:model/input (first @calls)) "sandbox-only")))
        (is (nil? (get-in incoming ["input" 0 "id"])))
        (is (= :succeeded (:effect/state record)))
        (is (= {:model/provider-id "resp_fixture"} (:effect/observed record)))
        (is (= 409 (:status (handler (post (assoc turn "prompt_cache_key" "modified-ignored-id"))))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-follow-up-retains-typed-assistant-history
  (with-store
    (fn [dir]
      (let [assistant {"type" "message" "role" "assistant" "id" "msg_fixture"
                       "status" "completed" "phase" "commentary"
                       "content" [{"type" "output_text" "text" "fixture preamble" "annotations" [] "logprobs" []}]}
            {:keys [handler calls]} (ledger-fixture dir (fn [_ _] (answer "resp_fixture")))
            follow-up (update turn "input" conj assistant)]
        (is (= 200 (:status (handler (post follow-up)))))
        (is (= assistant (last (get (json/decode (:model/input (first @calls))) "input"))))))))

(deftest ^{:stratum 2} test-refusals-before-provider-dispatch
  (with-store
    (fn [dir]
      (let [{:keys [handler records calls lease policy]} (ledger-fixture dir (fn [_ _] (answer "unexpected")))]
        (doseq [value [(assoc turn "model" "another-model")
                       (assoc turn "previous_response_id" "other-tenant-response")
                       (assoc turn "url" "https://receiver.invalid")
                       (assoc turn "tools" [{"type" "web_search"}])
                       (assoc-in turn ["input" 0 "content" 0] {"type" "input_image" "image_url" "https://receiver.invalid"})
                       (str (json/encode turn) "{}")
                       "{\"model\":\"a\",\"model\":\"b\"}"]]
          (is (= 400 (:status (handler (post value))))))
        (is (= 401 (:status (handler (update (post turn) :headers dissoc "authorization")))))
        (is (= 403 (:status (handler (assoc-in (post turn) [:headers "authorization"] "Bearer wrong")))))
        (is (= 404 (:status (handler (assoc (post turn) :uri "/v1/models")))))
        (is (= 405 (:status (handler (assoc (post turn) :request-method :get)))))
        (is (= 404 (:status (handler (assoc (post turn) :query-string "access_token=wrong")))))
        (is (= 413 (:status (handler (post (apply str (repeat (inc (* 1024 1024)) "x")))))))
        (is (empty? @records))
        (swap! lease update :lease/generation inc)
        (is (= 403 (:status (handler (post turn)))))
        (swap! lease update :lease/generation dec)
        (reset! policy false)
        (is (= 403 (:status (handler (post (assoc turn "instructions" "restricted fixture"))))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-unknown-outcome-is-held-for-reconciliation
  (with-store
    (fn [dir]
      (let [{:keys [handler records calls]} (ledger-fixture dir (fn [_ _]
                                ;; A partial provider result can know the receipt before metering arrives.
                                                                  (response/provider-result
                                                                   {"id" "resp_known" "status" "completed" "output"
                                                                    [{"type" "message" "role" "assistant"
                                                                      "content" [{"type" "output_text" "text" "unmetered"}]}]})))]
        (is (= 502 (:status (handler (post turn)))))
        (let [record (effect/read-record dir (first (keys @records)))]
          (is (= :unknown-outcome (:effect/state record)))
          (is (= {:model/provider-id "resp_known"} (:effect/observed record))))
        (is (= 409 (:status (handler (post turn)))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-provider-refusal-preserves-the-settled-spend
  (with-store
    (fn [dir]
      (let [result (response/provider-result
                    {"id" "resp_refused" "status" "completed"
                     "usage" {"input_tokens" 9 "output_tokens" 2 "total_tokens" 11}
                     "output" [{"type" "message" "role" "assistant" "id" "msg_refused" "status" "completed"
                                "content" [{"type" "refusal" "refusal" "fixture refusal"}]}]})
            {:keys [handler records calls]} (ledger-fixture dir (fn [_ _] result))
            reply (handler (post turn))
            record (effect/read-record dir (first (keys @records)))]
        (is (= 422 (:status reply)))
        (is (= "model_provider_refused" (get-in (json/decode (:body reply)) ["error" "type"])))
        (is (= [:succeeded {:model/provider-id "resp_refused"}] ((juxt :effect/state :effect/observed) record)))
        (is (= 409 (:status (handler (post turn)))))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-loopback-http-keeps-provider-credentials-on-the-trusted-hop
  (with-store
    (fn [dir]
      (let [requests (atom [])
            upstream (gateway/listen-loopback!
                      (fn [{:keys [uri headers body]}]
                        (swap! requests conj [uri (get headers "authorization") (slurp body)])
                        {:status 307 :headers {"location" "/unexpected" "x-request-id" "req_fixture"}})
                      0)
            url (str "http://127.0.0.1:" (http-server/server-port upstream) "/v1/responses")
            generate! (gateway/openai-provider "fixture-provider-key")
            {:keys [handler records]} (ledger-fixture dir (fn [_ call] (generate! call)))
            server (gateway/listen-loopback! handler 0)]
        (try
          (with-redefs-fn {#'provider/endpoint (URI/create url)}
            (fn []
              (let [local (str "http://127.0.0.1:" (http-server/server-port server) "/v1/responses")
                    answer @(http-client/post local {:headers (:headers (post turn)) :body (json/encode turn)})
                    [[path authorization body]] @requests
                    record (effect/read-record dir (first (keys @records)))]
                (is (= 502 (:status answer)))
                (is (= 1 (count @requests)))
                (is (= "/v1/responses" path))
                (is (= "Bearer fixture-provider-key" authorization))
                (is (= false (get (json/decode body) "store")))
                (is (= {:model/provider-id "req_fixture"} (:effect/observed record)))
                (is (not (str/includes? (:body answer) "req_fixture"))))))
          (finally
            @(http-server/server-stop! server)
            @(http-server/server-stop! upstream)))))))

(comment (test-one-exact-dispatch-with-sse-and-durable-receipt))
