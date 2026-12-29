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
(ns ai.miniforge.llm.backend-gateway-test
  "The `:gateway` declarations in backends.edn (N11-delta-2 §5.8.1)."
  (:require
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-claude-declares-its-gateway
  (let [{:keys [credential-env token-env base-url-env upstream client-header
                credential-header auth-headers routes stream-interrupted drain-ms provider-env]}
        (get-in llm/backends [:claude :gateway])]
    (testing "the credential is one the backend reads, and the variables are its own"
      (is (contains? (llm/backend-credential-env :claude) credential-env))
      (is (= "ANTHROPIC_AUTH_TOKEN" token-env))
      (is (some #{{:base-url-env base-url-env}}
                (get-in llm/backends [:claude :probe-endpoint-routes]))))
    (testing "the upstream is https"
      (is (str/starts-with? upstream "https://")))
    (testing "header names are lower case, as the gateway's server reports them"
      (doseq [h (conj auth-headers (:name client-header) credential-header)]
        (is (= h (str/lower-case h)) h))
      (is (every? (set auth-headers) [(:name client-header) credential-header])))
    (testing "the routes are the gateway's allowlist: the two API calls and the local connectivity check"
      (is (= [{:method "POST" :path "/v1/messages"}
              {:method "POST" :path "/v1/messages/count_tokens"}
              {:method "HEAD" :path "/api/hello" :local {:status 204}}]
             routes)))
    (testing "the interrupted-stream event is data, with room for the gateway's message"
      (is (= {:event "error" :data {:type "error" :error {:type "api_error"}}} stream-interrupted)))
    (testing "given the claude declaration → a stopped gateway drains for 5000 ms"
      (is (= 5000 drain-ms)))
    (testing "the provider selectors of Claude Code 2.1.332, none of them a credential or the base URL"
      (is (= #{"CLAUDE_CODE_USE_BEDROCK" "CLAUDE_CODE_USE_VERTEX" "CLAUDE_CODE_USE_FOUNDRY"
               "CLAUDE_CODE_USE_ANTHROPIC_AWS" "CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD"
               "CLAUDE_CODE_USE_MANTLE" "CLAUDE_CODE_USE_GATEWAY"}
             (set provider-env)))
      (is (= (count provider-env) (count (set provider-env))))
      (is (not-any? (conj (set (llm/backend-credential-env :claude)) token-env base-url-env) provider-env)))))

(deftest ^{:stratum 0} test-every-head-route-is-local-and-every-local-answer-is-a-204
  ;; http-kit adds `Content-Length` to any other response to HEAD
  ;; (N11-delta-2 §5.8.7 item 7).
  (doseq [[backend {:keys [gateway]}] llm/backends
          {:keys [method local] :as route} (:routes gateway)]
    (when (= "HEAD" method)
      (is (some? local) (pr-str backend route)))
    (when local
      (is (= {:status 204} local) (pr-str backend route)))))

(deftest ^{:stratum 0} test-backends-without-a-gateway-declare-none
  (is (nil? (get-in llm/backends [:codex :gateway]))))
