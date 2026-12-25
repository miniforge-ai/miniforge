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
(ns ai.miniforge.llm.http-providers-test
  "Direct API-key HTTP provider backends (:anthropic-api / :openai-api /
   :gemini-api / :openrouter): request-body shaping, auth headers, endpoint
   resolution, response parsing, and API-key resolution. The transport
   (`http-post-request`) is stubbed via `with-redefs` — no test here
   touches the network."
  (:require
   [clojure.test :refer [deftest is testing]]
   [cheshire.core :as json]
   [org.httpkit.client :as http]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client :as impl]
   [ai.miniforge.llm.protocols.impl.llm-client.http-backend :as http-backend]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private test-api-key
  "Opaque key value asserted against captured request headers. Passed
   as explicit `:api-key` config so a developer's real provider env
   vars can never leak into (or satisfy) these tests."
  "mf-test-api-key")

(def ^{:stratum 0} ^:private missing-key-env
  "Env-var name driving the missing-API-key error path. Unique per test
   run (nanotime suffix), so the test never depends on a hard-coded name
   happening to be unset in the host environment."
  (str "MF_TEST_NONEXISTENT_API_KEY_" (System/nanoTime)))

(defn- ^{:stratum 0} http-200
  "HTTP response fixture with the given body map JSON-encoded."
  [body]
  {:status 200 :body (json/generate-string body)})

(defn- ^{:stratum 0} capture-http
  "Run `f` with `http-post-request` stubbed to record its arguments
   and return `response`. Returns {:result <f's value> :captured
   {:url :headers :body}}."
  [response f]
  (let [captured (atom nil)]
    (with-redefs [http-backend/http-post-request
                  (fn [url headers body]
                    (reset! captured {:url url :headers headers :body body})
                    response)]
      {:result (f) :captured @captured})))

(defn- ^{:stratum 0} backend-config
  [backend]
  (get impl/backends backend))

(def ^{:stratum 0} ^:private finish-reason-cases
  "One row per provider spelling: the backend, a 200 body carrying that
   provider's finish reason beside an answer, and the canonical
   `:stop-reason` the result must carry."
  [[:anthropic-api {:content [{:type "text" :text "a"}] :stop_reason "end_turn"} "end_turn"]
   [:anthropic-api {:content [{:type "text" :text "a"}] :stop_reason "max_tokens"} "max_tokens"]
   [:anthropic-api {:content [{:type "text" :text "a"}] :stop_reason "refusal"} "refusal"]
   [:openai-api {:choices [{:message {:content "a"} :finish_reason "stop"}]} "end_turn"]
   [:openai-api {:choices [{:message {:content "a"} :finish_reason "length"}]} "max_tokens"]
   [:openai-compat {:choices [{:message {:content "a"} :finish_reason "length"}]} "max_tokens"]
   [:openrouter {:choices [{:message {:content "a"} :finish_reason "length"}]} "max_tokens"]
   [:openrouter {:choices [{:message {:content "a"} :finish_reason "content_filter"}]}
    "content_filter"]
   [:gemini-api {:candidates [{:content {:parts [{:text "a"}]} :finishReason "STOP"}]} "end_turn"]
   [:gemini-api {:candidates [{:content {:parts [{:text "a"}]} :finishReason "MAX_TOKENS"}]}
    "max_tokens"]
   [:gemini-api {:candidates [{:content {:parts [{:text "a"}]} :finishReason "SAFETY"}]} "SAFETY"]
   [:ollama {:message {:content "a"} :done_reason "stop"} "end_turn"]
   [:ollama {:message {:content "a"} :done_reason "length"} "max_tokens"]])

;; Transport
(deftest ^{:stratum 0} test-a-provider-call-may-idle-for-the-configured-window
  (testing "given a provider call, non-streaming, so a long completion sends
            nothing until it is done → the configured idle window, not
            http-kit's 60 s default, the connect timeout's default, and the
            transport's response returned"
    (let [captured (atom nil)
          reply    {:status 200 :body "{}"}
          returned (with-redefs [http/post (fn [_url opts]
                                             (reset! captured opts)
                                             (doto (promise) (deliver reply)))]
                     (impl/http-post-request "http://llm-test.invalid/" {} {:q 1}))]
      (is (= 600000 (:idle-timeout @captured)))
      (is (not (contains? @captured :timeout)))
      (is (= reply returned)))))

;; Request-body builders
(deftest ^{:stratum 0} anthropic-request-body-test
  (testing "prompt becomes a single user message; max_tokens defaults from config"
    (let [body (impl/anthropic-request-body {:prompt "hi" :model "claude-opus-4-8"})]
      (is (= "claude-opus-4-8" (:model body)))
      (is (= [{:role "user" :content "hi"}] (:messages body)))
      (is (pos-int? (:max_tokens body)))
      (is (not (contains? body :system)))))
  (testing "explicit max-tokens and system pass through"
    (let [body (impl/anthropic-request-body {:prompt "hi"
                                             :model "m"
                                             :system "be terse"
                                             :max-tokens 42})]
      (is (= 42 (:max_tokens body)))
      (is (= "be terse" (:system body)))))
  (testing "present-but-nil max-tokens falls back to the default — never
            \"max_tokens\": null on the wire (Anthropic requires it)"
    (let [body (impl/anthropic-request-body {:prompt "hi"
                                             :model "m"
                                             :max-tokens nil})]
      (is (pos-int? (:max_tokens body)))))
  (testing "explicit messages pass through with only wire keys"
    (let [body (impl/anthropic-request-body
                {:messages [{:role "user" :content "a" :extra "x"}
                            {:role "assistant" :content "b"}]
                 :model "m"})]
      (is (= [{:role "user" :content "a"}
              {:role "assistant" :content "b"}]
             (:messages body))))))

(deftest ^{:stratum 0} ollama-request-body-num-ctx-test
  (testing ":num-ctx becomes Ollama's options.num_ctx; absent means no options
            key at all (Ollama then applies its own default)"
    (let [body (impl/ollama-request-body {:prompt "hi" :model "m" :num-ctx 32768})]
      (is (= {:num_ctx 32768} (:options body))))
    (let [body (impl/ollama-request-body {:prompt "hi" :model "m"})]
      (is (not (contains? body :options))))))

(deftest ^{:stratum 0} ollama-preserves-explicit-sampling-and-roles-test
  (let [body (impl/ollama-request-body {:prompt "input" :system "instructions"
                                        :temperature 0.0 :num-ctx 8192})]
    (is (= [{:role "system" :content "instructions"}
            {:role "user" :content "input"}] (:messages body)))
    (is (= {:temperature 0.0 :num_ctx 8192} (:options body))))
  (let [body (impl/ollama-request-body {:messages [{:role "user" :content "hi"}]
                                        :system " " :temperature 0.4})]
    (is (= [{:role "user" :content "hi"}] (:messages body)))
    (is (= {:temperature 0.4} (:options body)))))

(deftest ^{:stratum 0} openai-request-body-test
  (testing "system becomes the leading system-role message"
    (let [body (impl/openai-request-body {:prompt "hi" :model "gpt-x" :system "s"})]
      (is (= [{:role "system" :content "s"}
              {:role "user" :content "hi"}]
             (:messages body)))))
  (testing "max-tokens maps to max_completion_tokens and is absent by default"
    (is (= 9 (:max_completion_tokens
              (impl/openai-request-body {:prompt "p" :model "m" :max-tokens 9}))))
    (is (not (contains? (impl/openai-request-body {:prompt "p" :model "m"})
                        :max_completion_tokens)))))

(deftest ^{:stratum 0} openrouter-request-body-test
  (let [request {:prompt "q" :system "sys" :model "vendor/model" :max-tokens 64}
        body (impl/openrouter-request-body request)]
    (testing "the OpenAI body, plus the usage-accounting flag that makes the
              response report billed cost and cached-token counts"
      (is (= (impl/openai-request-body request)
             (dissoc body :usage :provider)))
      (is (= {:include true} (:usage body))))
    (testing "routing is limited to hosts that neither train on prompts nor
              retain them: OpenRouter filters the two separately"
      (is (= {:data_collection "deny" :zdr true} (:provider body))))))

(deftest ^{:stratum 0} gemini-request-body-test
  (testing "assistant role maps to model; system rides in systemInstruction"
    (let [body (impl/gemini-request-body
                {:messages [{:role "user" :content "q"}
                            {:role "assistant" :content "a"}]
                 :system "s"})]
      (is (= [{:role "user" :parts [{:text "q"}]}
              {:role "model" :parts [{:text "a"}]}]
             (:contents body)))
      (is (= {:parts [{:text "s"}]} (:systemInstruction body)))
      (is (not (contains? body :generationConfig)))))
  (testing "max-tokens maps into generationConfig"
    (is (= {:maxOutputTokens 5}
           (:generationConfig (impl/gemini-request-body {:prompt "p" :max-tokens 5}))))))

(deftest ^{:stratum 0} ollama-response-failures-are-data-test
  (testing "a non-OK response is classified by status without throwing"
    (let [result (impl/parse-ollama-response
                  {:status 503 :body (json/generate-string {:error "overloaded"})})]
      (is (= "api_error" (get-in result [:error :type])))
      (is (= :unavailable (get-in result [:anomaly :anomaly/type])))))
  (testing "malformed JSON on a 200 becomes a parse failure with provenance"
    (let [result (impl/parse-ollama-response {:status 200 :body "not-json"})]
      (is (= "parse_error" (get-in result [:error :type])))
      (is (= :fault (get-in result [:anomaly :anomaly/type])))
      (is (= :parse-provider-response
             (get-in result [:anomaly :anomaly/data :operation]))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} anthropic-200
  [text]
  (http-200 {:content [{:type "text" :text text}]
             :usage {:input_tokens 11 :output_tokens 7}}))

(defn- ^{:stratum 1} openai-200
  [text]
  (http-200 {:choices [{:message {:role "assistant" :content text}}]
             :usage {:prompt_tokens 11 :completion_tokens 7}}))

(defn- ^{:stratum 1} gemini-200
  [text]
  (http-200 {:candidates [{:content {:parts [{:text text}]}}]
             :usageMetadata {:promptTokenCount 11 :candidatesTokenCount 7}}))

(deftest ^{:stratum 1} ollama-num-ctx-threads-from-client-config-test
  (testing "a client created with :num-ctx sends it on every Ollama request —
            the silent-truncation guard for long prompts"
    (let [{:keys [captured]}
          (capture-http (http-200 {:message {:content "ok"}
                                   :prompt_eval_count 1 :eval_count 1})
                        (fn []
                          (llm/complete (llm/create-client {:backend :ollama
                                                            :model "m"
                                                            :num-ctx 65536})
                                        {:prompt "long surface"})))]
      (is (= {:num_ctx 65536} (:options (:body captured)))))))

(deftest ^{:stratum 1} ollama-forwards-system-and-zero-temperature-test
  (let [{:keys [captured]}
        (capture-http (http-200 {:message {:content "ok"}})
                      #(llm/complete (llm/create-client {:backend :ollama :model "m"})
                                     {:system "rules" :prompt "data" :temperature 0.0}))]
    (is (= [{:role "system" :content "rules"}
            {:role "user" :content "data"}] (get-in captured [:body :messages])))
    (is (= {:temperature 0.0} (get-in captured [:body :options])))))

(deftest ^{:stratum 1} ollama-preserves-optional-output-schema-test
  (testing "structured chat carries the schema alongside the prompt and model options"
    (let [schema {:type "object" :properties {:label {:type "string"}}}
          {:keys [captured]}
          (capture-http (http-200 {:message {:content "ok"}})
                        #(llm/complete (llm/create-client {:backend :ollama :model "m"})
                                       {:system "rules" :prompt "data" :temperature 0.0
                                        :num-ctx 8192 :json-schema schema}))
          body (:body captured)]
      (is (= schema (:format body)))
      (is (= [{:role "system" :content "rules"}
              {:role "user" :content "data"}] (:messages body)))
      (is (= {:temperature 0.0 :num_ctx 8192} (:options body)))))
  (testing "unconstrained requests keep the default format and streaming flag"
    (doseq [request [{:prompt "hi"} {:prompt "hi" :json-schema {}}]]
      (let [body (impl/ollama-request-body (assoc request :streaming? true))]
        (is (true? (:stream body)))
        (is (not (contains? body :format)))))))

(deftest ^{:stratum 1} openai-compat-wiring-test
  (testing "the generic backend rides the OpenAI wire shape, carries an
            OPTIONAL api key (so a key is sent when present but never
            required — keyless local servers still work), and defaults to
            the LM Studio endpoint"
    (let [entry (backend-config :openai-compat)]
      (is (= "http" (:cmd entry)))
      (is (= "OpenAI-Compatible" (:provider entry)))
      (is (= "MINIFORGE_OPENAI_COMPAT_API_KEY" (:api-key-env entry)))
      (is (true? (:optional-api-key? entry))
          "optional -> declaring api-key-env must not fail closed on a missing key")
      (is (= "http://localhost:1234/v1/chat/completions" (:api-endpoint entry)))
      (is (= "MINIFORGE_OPENAI_COMPAT_BASE_URL" (:base-url-env entry)))
      (is (false? (:requires-cli? entry))))))

(defn- ^{:stratum 1} openrouter-200
  "An OpenRouter success body: the OpenAI shape plus billed cost and the
   cache / reasoning breakdown under the `*_details` maps."
  [text]
  (http-200 {:choices [{:message {:role "assistant" :content text}}]
             :provider "SomeUpstream"
             :usage {:prompt_tokens 1000
                     :completion_tokens 50
                     :cost 0.00125
                     :prompt_tokens_details {:cached_tokens 800
                                             :cache_write_tokens 150}
                     :completion_tokens_details {:reasoning_tokens 20}}}))

(deftest ^{:stratum 1} openrouter-wiring-test
  (testing "OpenRouter is a keyed HTTP backend at its own endpoint; the key
            is required, unlike the generic compatible backend"
    (let [entry (backend-config :openrouter)]
      (is (= "http" (:cmd entry)))
      (is (= "OpenRouter" (:provider entry)))
      (is (= "OPENROUTER_API_KEY" (:api-key-env entry)))
      (is (not (:optional-api-key? entry)))
      (is (nil? (:base-url-env entry)) "the endpoint is fixed")
      (is (= "https://openrouter.ai/api/v1/chat/completions" (:api-endpoint entry)))
      (is (false? (:requires-cli? entry))))))

(deftest ^{:stratum 1} missing-api-key-test
  (let [result (impl/http-complete {:provider "Anthropic"
                                    :api-key-env missing-key-env
                                    :api-endpoint "http://llm-test.invalid/"}
                                   {:prompt "q" :model "m"}
                                   {})]
    (testing "no config key and no env var fails closed before any request"
      (is (not (:success result)))
      (is (= "missing_api_key" (get-in result [:error :type])))
      (is (= :invalid-input (get-in result [:anomaly :anomaly/type])))))
  (testing "a blank config :api-key is absent, not present — it falls through
            to the env var and, with none set, still fails closed"
    (doseq [blank ["" "   "]]
      (let [result (impl/http-complete {:provider "Anthropic"
                                        :api-key-env missing-key-env
                                        :api-endpoint "http://llm-test.invalid/"}
                                       {:prompt "q" :model "m"}
                                       {:api-key blank})]
        (is (not (:success result)) (pr-str blank))
        (is (= "missing_api_key" (get-in result [:error :type])))))))

(defn- ^{:stratum 1} provider-error
  "Run an anthropic-api request against a canned non-200 response and
   return the parsed result."
  [status body]
  (:result (capture-http {:status status :body (json/generate-string body)}
                         #(impl/http-complete (backend-config :anthropic-api)
                                              {:prompt "q" :model "m"}
                                              {:api-key test-api-key}))))

(defn- ^{:stratum 1} complete-against
  "Run one request on `backend` against a canned 200 `body`."
  [backend body]
  (:result (capture-http (http-200 body)
                         #(impl/http-complete (backend-config backend)
                                              {:prompt "q" :model "m"}
                                              {:api-key test-api-key}))))

(deftest ^{:stratum 1} missing-model-test
  (testing "an API provider without a model fails closed before any request"
    (let [result (impl/http-complete (backend-config :anthropic-api)
                                     {:prompt "q"}
                                     {:api-key test-api-key})]
      (is (not (:success result)))
      (is (= "missing_model" (get-in result [:error :type])))
      (is (= :invalid-input (get-in result [:anomaly :anomaly/type])))))
  (testing "ollama without a model still runs (body builder defaults it)"
    (let [{:keys [result captured]}
          (capture-http (http-200 {:message {:content "hi"}})
                        #(impl/http-complete (backend-config :ollama)
                                             {:prompt "q"}
                                             {}))]
      (is (:success result))
      (is (string? (get-in captured [:body :model]))))))

(deftest ^{:stratum 1} ollama-usage-nil-guard-test
  (testing "missing eval counts produce an empty usage map, not a nil-keyed one"
    (let [result (impl/parse-ollama-response
                  (http-200 {:message {:content "hi"}}))]
      (is (:success result))
      (is (= {} (:usage result)))
      (is (= 0 (:tokens result))))))

(deftest ^{:stratum 1} stop-reason-reaches-the-client-test
  (testing "complete and complete-stream both return the :stop-reason"
    (let [body {:choices [{:message {:content "cut"} :finish_reason "length"}]}
          client #(llm/create-client {:backend :openrouter
                                      :model "vendor/model"
                                      :api-key test-api-key})
          completed (:result (capture-http (http-200 body)
                                           #(llm/complete (client) {:prompt "q"})))
          streamed (:result (capture-http (http-200 body)
                                          #(llm/complete-stream (client)
                                                                {:prompt "q"}
                                                                (fn [_chunk] nil))))]
      (is (= "max_tokens" (:stop-reason completed)))
      (is (= "max_tokens" (:stop-reason streamed))))))

(deftest ^{:stratum 1} gemini-thinking-tokens-count-as-output-test
  (testing "thinking tokens, which Gemini reports beside the answer's and
            bills as output, are in :output-tokens and in the estimate"
    (let [{:keys [result]}
          (capture-http (http-200 {:candidates [{:content {:parts [{:text "answer"}]}}]
                                   :usageMetadata {:promptTokenCount 10
                                                   :candidatesTokenCount 5
                                                   :thoughtsTokenCount 20}})
                        #(impl/http-complete (backend-config :gemini-api)
                                             {:prompt "q" :model "gemini-2.5-pro"}
                                             {:api-key test-api-key}))]
      (is (:success result))
      (is (= {:input-tokens 10 :output-tokens 25 :reasoning-output-tokens 20} (:usage result)))
      (is (= 35 (:tokens result)))
      (is (= (llm/estimate-cost {:input-tokens 10 :output-tokens 25} "gemini-2.5-pro")
             (:cost-usd result))))))

;------------------------------------------------------------------------------ Layer 2

;; http-complete: headers, endpoints, parsing, key resolution
(deftest ^{:stratum 2} anthropic-api-round-trip-test
  (let [{:keys [result captured]}
        (capture-http (anthropic-200 "answer")
                      #(impl/http-complete (backend-config :anthropic-api)
                                           {:prompt "q" :model "claude-opus-4-8"}
                                           {:api-key test-api-key}))]
    (testing "request goes to the Messages API with key + version headers"
      (is (= "https://api.anthropic.com/v1/messages" (:url captured)))
      (is (= test-api-key (get-in captured [:headers "x-api-key"])))
      (is (string? (get-in captured [:headers "anthropic-version"])))
      (is (= "claude-opus-4-8" (get-in captured [:body :model]))))
    (testing "response parses to canonical success"
      (is (:success result))
      (is (= "answer" (:content result)))
      (is (= {:input-tokens 11 :output-tokens 7} (:usage result)))
      (is (= 18 (:tokens result))))))

(deftest ^{:stratum 2} openai-api-round-trip-test
  (let [{:keys [result captured]}
        (capture-http (openai-200 "answer")
                      #(impl/http-complete (backend-config :openai-api)
                                           {:prompt "q" :model "gpt-x"}
                                           {:api-key test-api-key}))]
    (testing "request carries a Bearer authorization header"
      (is (= "https://api.openai.com/v1/chat/completions" (:url captured)))
      (is (= (str "Bearer " test-api-key)
             (get-in captured [:headers "Authorization"]))))
    (testing "response parses choices + prompt/completion usage"
      (is (:success result))
      (is (= "answer" (:content result)))
      (is (= {:input-tokens 11 :output-tokens 7} (:usage result))))))

(deftest ^{:stratum 2} gemini-api-round-trip-test
  (let [{:keys [result captured]}
        (capture-http (gemini-200 "answer")
                      #(impl/http-complete (backend-config :gemini-api)
                                           {:prompt "q" :model "gemini-x"}
                                           {:api-key test-api-key}))]
    (testing "model is embedded in the URL path, key in x-goog-api-key"
      (is (= "https://generativelanguage.googleapis.com/v1beta/models/gemini-x:generateContent"
             (:url captured)))
      (is (= test-api-key (get-in captured [:headers "x-goog-api-key"]))))
    (testing "response parses candidates + usageMetadata"
      (is (:success result))
      (is (= "answer" (:content result)))
      (is (= {:input-tokens 11 :output-tokens 7} (:usage result))))))

(deftest ^{:stratum 2} openrouter-round-trip-test
  (let [{:keys [result captured]}
        (capture-http (openrouter-200 "answer")
                      #(llm/complete (llm/create-client {:backend :openrouter
                                                         :model "vendor/model"
                                                         :api-key test-api-key})
                                     {:prompt "q"}))]
    (testing "request goes to OpenRouter with a Bearer key and asks for usage accounting"
      (is (= "https://openrouter.ai/api/v1/chat/completions" (:url captured)))
      (is (= (str "Bearer " test-api-key)
             (get-in captured [:headers "Authorization"])))
      (is (= "vendor/model" (:model (:body captured))))
      (is (= {:include true} (:usage (:body captured))))
      (is (= {:data_collection "deny" :zdr true}
             (get-in captured [:body :provider]))))
    (testing "response keeps the cache and reasoning breakdown and the billed cost"
      (is (:success result))
      (is (= "answer" (:content result)))
      (is (= {:input-tokens 1000
              :output-tokens 50
              :cached-input-tokens 800
              :cache-write-input-tokens 150
              :reasoning-output-tokens 20}
             (:usage result)))
      (is (= 0.00125 (:cost-usd result)))
      (is (= 1050 (:tokens result))
          "the subset counts are not added to the total"))))

(deftest ^{:stratum 2} openrouter-empty-answer-keeps-the-billed-cost-test
  (testing "a 200 with no text is an error, and the amount billed for it
            stays on the result for the caller's bookkeeping"
    (let [{:keys [result]}
          (capture-http (openrouter-200 "")
                        #(llm/complete (llm/create-client {:backend :openrouter
                                                           :model "vendor/model"
                                                           :api-key test-api-key})
                                       {:prompt "q"}))]
      (is (not (:success result)))
      (is (= "empty_success_output" (get-in result [:error :type])))
      (is (= 0.00125 (:cost-usd result))))))

(deftest ^{:stratum 2} unbilled-response-cost-is-estimated-for-a-priced-model-test
  (testing "a provider that bills nothing on the response gets the
            cost-table estimate for a priced model"
    (let [{:keys [result]}
          (capture-http (anthropic-200 "answer")
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "claude-sonnet-4-6"}
                                             {:api-key test-api-key}))]
      (is (:success result))
      (is (pos? (:cost-usd result)))
      (is (= (llm/estimate-cost (:usage result) "claude-sonnet-4-6") (:cost-usd result)))))
  (testing "an unpriced model's cost stays absent, not 0.0"
    (let [{:keys [result]}
          (capture-http (anthropic-200 "answer")
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "claude-unpriced-test-model"}
                                             {:api-key test-api-key}))]
      (is (:success result))
      (is (not (contains? result :cost-usd)))))
  (testing "an Anthropic response that read the prompt cache keeps the cache
            count and gets no estimate: the cache tokens are counted beside
            input and the table does not price them"
    (let [{:keys [result]}
          (capture-http (http-200 {:content [{:type "text" :text "answer"}]
                                   :usage {:input_tokens 11
                                           :output_tokens 7
                                           :cache_read_input_tokens 5000}})
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "claude-sonnet-4-6"}
                                             {:api-key test-api-key}))]
      (is (:success result))
      (is (= {:input-tokens 11 :output-tokens 7 :cache-read-input-tokens 5000} (:usage result)))
      (is (not (contains? result :cost-usd)))))
  (testing "a response with no token counts gets no estimate, not 0.0"
    (let [{:keys [result]}
          (capture-http (http-200 {:content [{:type "text" :text "answer"}]})
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "claude-sonnet-4-6"}
                                             {:api-key test-api-key}))]
      (is (:success result))
      (is (not (contains? result :cost-usd)))))
  (testing "an empty answer keeps the tokens it consumed and their estimated cost"
    (let [{:keys [result]}
          (capture-http (http-200 {:content []
                                   :stop_reason "max_tokens"
                                   :usage {:input_tokens 11 :output_tokens 7}})
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "claude-sonnet-4-6"}
                                             {:api-key test-api-key}))]
      (is (not (:success result)))
      (is (= "empty_success_output" (get-in result [:error :type])))
      (is (= 18 (:tokens result)))
      (is (= (llm/estimate-cost {:input-tokens 11 :output-tokens 7} "claude-sonnet-4-6")
             (:cost-usd result))))))

(deftest ^{:stratum 2} openrouter-missing-key-fails-closed-test
  (testing "no config key and no OPENROUTER_API_KEY fails before any request"
    (let [{:keys [result captured]}
          (capture-http (openrouter-200 "never sent")
                        (fn []
                          (with-redefs [settings/getenv-value (constantly nil)]
                            (llm/complete (llm/create-client {:backend :openrouter
                                                              :model "vendor/model"})
                                          {:prompt "q"}))))]
      (is (not (:success result)))
      (is (= "missing_api_key" (get-in result [:error :type])))
      (is (nil? captured)))))

(deftest ^{:stratum 2} openai-usage-details-test
  (testing "an OpenAI-shaped response that reports cache and reasoning details
            keeps them; they stay subsets, under their own keys"
    (let [{:keys [result]}
          (capture-http (http-200 {:choices [{:message {:role "assistant" :content "a"}}]
                                   :usage {:prompt_tokens 100
                                           :completion_tokens 9
                                           :prompt_tokens_details {:cached_tokens 64}
                                           :completion_tokens_details {:reasoning_tokens 3}}})
                        #(impl/http-complete (backend-config :openai-api)
                                             {:prompt "q" :model "gpt-x"}
                                             {:api-key test-api-key}))]
      (is (= {:input-tokens 100
              :output-tokens 9
              :cached-input-tokens 64
              :reasoning-output-tokens 3}
             (:usage result)))
      (is (not (contains? result :cost-usd)) "OpenAI reports no cost")))
  (testing "a response without the details carries no nil keys"
    (let [{:keys [result]}
          (capture-http (openai-200 "a")
                        #(impl/http-complete (backend-config :openai-api)
                                             {:prompt "q" :model "gpt-x"}
                                             {:api-key test-api-key}))]
      (is (= {:input-tokens 11 :output-tokens 7} (:usage result))))))

(deftest ^{:stratum 2} openai-compat-keyless-round-trip-test
  (testing "a keyless local server gets no Authorization header; the OpenAI
            body/parse shapes are reused"
    (let [{:keys [result captured]}
          (capture-http (openai-200 "local answer")
                        (fn []
                          (with-redefs [settings/getenv-value (constantly nil)]
                            (llm/complete (llm/create-client {:backend :openai-compat
                                                              :model "qwen3-30b-a3b"})
                                          {:prompt "hi"}))))]
      (is (true? (:success result)))
      (is (= "local answer" (:content result)))
      (is (= "http://localhost:1234/v1/chat/completions" (:url captured)))
      (is (not (contains? (:headers captured) "Authorization")))
      (is (= "qwen3-30b-a3b" (:model (:body captured)))))))

(deftest ^{:stratum 2} openai-compat-key-and-base-url-override-test
  (testing "a supplied :api-key becomes a bearer header and :base-url wins
            over the default endpoint"
    (let [{:keys [captured]}
          (capture-http (openai-200 "ok")
                        (fn []
                          (llm/complete (llm/create-client
                                         {:backend :openai-compat
                                          :model "m"
                                          :api-key test-api-key
                                          :base-url "http://localhost:8000/v1/chat/completions"})
                                        {:prompt "hi"})))]
      (is (= (str "Bearer " test-api-key)
             (get (:headers captured) "Authorization")))
      (is (= "http://localhost:8000/v1/chat/completions" (:url captured))))))

(deftest ^{:stratum 2} base-url-override-is-scoped-to-declaring-backends-test
  (testing "a stray :base-url on a fixed-endpoint provider is ignored —
            only backends declaring :base-url-env support the override"
    (let [{:keys [captured]}
          (capture-http (openai-200 "ok")
                        (fn []
                          (llm/complete (llm/create-client
                                         {:backend :openai-api
                                          :model "m"
                                          :api-key test-api-key
                                          :base-url "http://localhost:9999/hijack"})
                                        {:prompt "hi"})))]
      (is (= "https://api.openai.com/v1/chat/completions" (:url captured))))))

(deftest ^{:stratum 2} openai-compat-requires-model-test
  (testing "no model on client or request fails closed before any request"
    (let [{:keys [result captured]}
          (capture-http (openai-200 "never")
                        (fn []
                          (llm/complete (llm/create-client {:backend :openai-compat})
                                        {:prompt "hi"})))]
      (is (false? (:success result)))
      (is (= "missing_model" (get-in result [:error :type])))
      (is (nil? captured) "failed closed before the transport"))))

(deftest ^{:stratum 2} openai-compat-api-key-is-optional-not-fail-closed-test
  (testing "openai-compat declares :api-key-env but :optional-api-key? true, so
            a missing key does NOT fail closed (a local keyless server works) —
            unlike the cloud providers which do fail closed"
    (let [{:keys [result captured]}
          (capture-http (openai-200 "keyless ok")
                        (fn []
                          (with-redefs [settings/getenv-value (constantly nil)]
                            (llm/complete (llm/create-client {:backend :openai-compat
                                                              :model "m"})
                                          {:prompt "hi"}))))]
      (is (true? (:success result)) "no key -> still succeeds (keyless)")
      (is (not (contains? (:headers captured) "Authorization"))
          "no Authorization header when no key is resolved"))))

(deftest ^{:stratum 2} openai-compat-resolves-api-key-from-env-test
  (testing "with no client :api-key, the key resolves from the backend's
            :api-key-env (the OpenRouter path) and becomes a bearer header"
    (let [env-var (get (backend-config :openai-compat) :api-key-env)
          {:keys [captured]}
          (capture-http (openai-200 "keyed ok")
                        (fn []
                          (with-redefs [settings/getenv-value
                                        (fn [k] (when (= k env-var) test-api-key))]
                            (llm/complete (llm/create-client {:backend :openai-compat
                                                              :model "m"})
                                          {:prompt "hi"}))))]
      (is (= (str "Bearer " test-api-key)
             (get (:headers captured) "Authorization"))))))

(deftest ^{:stratum 2} provider-error-responses-test
  (testing "429 classifies as rate-limited, preserving status + provider message"
    (let [result (provider-error 429 {:error {:type "rate_limit_error"
                                              :message "slow down"}})]
      (is (not (:success result)))
      (is (= "api_error" (get-in result [:error :type])))
      (is (= "Provider returned HTTP 429: slow down"
             (get-in result [:error :message])))
      (is (= :anomalies.agent/rate-limited
             (get-in result [:anomaly :anomaly/subtype])))))
  (testing "403 classifies as forbidden — not a parse error, not generic"
    (let [result (provider-error 403 {:error {:message "key disabled"}})]
      (is (= :unauthorized (get-in result [:anomaly :anomaly/type])))
      (is (= "Provider returned HTTP 403: key disabled"
             (get-in result [:error :message])))))
  (testing "5xx classifies as unavailable"
    (let [result (provider-error 503 {:error {:message "overloaded"}})]
      (is (= :unavailable (get-in result [:anomaly :anomaly/type])))))
  (testing "a non-JSON body on a non-200 stays a status error, not a parse error"
    (let [{:keys [result]}
          (capture-http {:status 502 :body "<html>bad gateway</html>"}
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "m"}
                                             {:api-key test-api-key}))]
      (is (= "api_error" (get-in result [:error :type])))
      (is (= :unavailable (get-in result [:anomaly :anomaly/type])))))
  (testing "a non-JSON body on a 200 returns a parse failure as data"
    (let [{:keys [result]}
          (capture-http {:status 200 :body "not-json"}
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "m"}
                                             {:api-key test-api-key}))]
      (is (= "parse_error" (get-in result [:error :type])))
      (is (= :fault (get-in result [:anomaly :anomaly/type])))
      (is (= :parse-provider-response
             (get-in result [:anomaly :anomaly/data :operation])))))
  (testing "200 with no generated text fails instead of passing empty content"
    (let [{:keys [result]}
          (capture-http (http-200 {:content [] :usage {}})
                        #(impl/http-complete (backend-config :anthropic-api)
                                             {:prompt "q" :model "m"}
                                             {:api-key test-api-key}))]
      (is (not (:success result)))
      (is (= "empty_success_output" (get-in result [:error :type])))))
  (testing "unsupported provider is rejected"
    (let [result (impl/http-complete {:provider "Mystery"}
                                     {:prompt "q"}
                                     {})]
      (is (= "unsupported_backend" (get-in result [:error :type]))))))

;; Finish reason → :stop-reason
(deftest ^{:stratum 2} finish-reason-becomes-stop-reason-test
  (testing "every HTTP provider's finish reason reaches the result as the
            canonical :stop-reason, so an answer cut at the output cap can
            be told from a complete one"
    (doseq [[backend body expected] finish-reason-cases]
      (let [result (complete-against backend body)]
        (is (:success result) (pr-str backend body))
        (is (= expected (:stop-reason result)) (pr-str backend body)))))
  (testing "a response that names no finish reason carries no :stop-reason key"
    (doseq [[backend body] [[:anthropic-api {:content [{:type "text" :text "a"}]}]
                            [:openai-api {:choices [{:message {:content "a"}}]}]
                            [:openai-api {:choices [{:message {:content "a"}
                                                     :finish_reason nil}]}]
                            [:gemini-api {:candidates [{:content {:parts [{:text "a"}]}}]}]
                            [:ollama {:message {:content "a"}}]]]
      (let [result (complete-against backend body)]
        (is (:success result) (pr-str backend body))
        (is (not (contains? result :stop-reason)) (pr-str backend body))))))

(deftest ^{:stratum 2} empty-answer-keeps-the-stop-reason-test
  (testing "a 200 with no text and a finish reason is still an error; the
            reason is on the result and the billed cost stays — a read whose
            whole output budget went to reasoning arrives this way"
    (let [result (complete-against
                  :openrouter
                  {:choices [{:message {:content nil} :finish_reason "length"}]
                   :usage {:prompt_tokens 1000 :completion_tokens 64 :cost 0.002}})]
      (is (not (:success result)))
      (is (= "empty_success_output" (get-in result [:error :type])))
      (is (= "max_tokens" (:stop-reason result)))
      (is (= 0.002 (:cost-usd result)))))
  (testing "with no finish reason the failure carries no :stop-reason key"
    (let [result (complete-against :openrouter {:choices [{:message {:content ""}}]})]
      (is (= "empty_success_output" (get-in result [:error :type])))
      (is (not (contains? result :stop-reason))))))

;; Client integration: config threading through complete / complete-stream
(deftest ^{:stratum 2} client-round-trip-test
  (testing "client :model and :api-key flow through complete"
    (let [{:keys [result captured]}
          (capture-http (anthropic-200 "done")
                        #(llm/complete (llm/create-client {:backend :anthropic-api
                                                           :model "claude-opus-4-8"
                                                           :api-key test-api-key})
                                       {:prompt "q"}))]
      (is (= "claude-opus-4-8" (get-in captured [:body :model])))
      (is (= test-api-key (get-in captured [:headers "x-api-key"])))
      (is (= "done" (:content result)))))
  (testing "complete-stream falls back to one terminal chunk"
    (let [chunks (atom [])
          {:keys [result]}
          (capture-http (anthropic-200 "streamed")
                        #(llm/complete-stream
                          (llm/create-client {:backend :anthropic-api
                                              :model "m"
                                              :api-key test-api-key})
                          {:prompt "q"}
                          (fn [chunk] (swap! chunks conj chunk))))]
      (is (= "streamed" (:content result)))
      (is (= [{:delta "streamed" :done? true :content "streamed"}]
             @chunks)))))
