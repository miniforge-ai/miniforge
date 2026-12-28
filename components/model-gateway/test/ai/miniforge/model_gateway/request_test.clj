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
(ns ai.miniforge.model-gateway.request-test
  (:require
   [ai.miniforge.model-gateway.request :as request]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} declaration
  "The shape of `:claude`'s `:gateway` declaration in backends.edn."
  {:client-header     {:name "authorization" :scheme "Bearer"}
   :credential-header "x-api-key"
   :auth-headers      ["authorization" "x-api-key"]
   :routes            [{:method "POST" :path "/v1/messages"}
                       {:method "POST" :path "/v1/messages/count_tokens"}
                       {:method "HEAD" :path "/api/hello" :local {:status 204}}]})

(def ^{:stratum 0} token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(defn- ^{:stratum 0} req
  ([headers] (req :post "/v1/messages" headers))
  ([method uri headers] {:request-method method :uri uri :headers headers}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} bearer {"authorization" (str "Bearer " token)})

(deftest ^{:stratum 1} test-a-local-route-needs-no-credential-and-only-a-local-route
  (testing "the connectivity probe arrives with no auth header"
    (is (= {:route {:method "HEAD" :path "/api/hello" :local {:status 204}}}
           (request/check declaration token (req :head "/api/hello" {})))))
  (testing "an upstream route with no auth header is refused"
    (is (= {:refusal :credential-not-issued}
           (request/check declaration token (req :post "/v1/messages" {})))))
  (testing "the exemption follows :local, not the path"
    (let [plain (update declaration :routes #(mapv (fn [r] (dissoc r :local)) %))]
      (is (= {:refusal :credential-not-issued}
             (request/check plain token (req :head "/api/hello" {})))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-exact-token-is-accepted
  (is (= {:route {:method "POST" :path "/v1/messages"}}
         (request/check declaration token (req bearer))))
  (testing "an empty credential header beside it carries no key"
    (is (contains? (request/check declaration token (req (assoc bearer "x-api-key" "")))
                   :route))))

(deftest ^{:stratum 2} test-anything-but-the-exact-token-is-refused
  (doseq [[why headers] {"no client header" {}
                         "wrong token"      {"authorization" "Bearer FAKEotherFAKEotherFAKEotherFAKEotherFAKEoth"}
                         "scheme case"      {"authorization" (str "bearer " token)}
                         "extra text"       {"authorization" (str "Bearer " token " x")}
                         "two headers"      {"authorization" (str "Bearer " token ",Bearer " token)}
                         "outside key"      (assoc bearer "x-api-key" "sk-ant-api03-FAKE-OUTSIDE-KEY")}]
    (is (= {:refusal :credential-not-issued} (request/check declaration token (req headers))) why))
  (testing "a blank configured token never matches"
    (is (= {:refusal :credential-not-issued}
           (request/check declaration "" (req {"authorization" "Bearer "}))))))

(deftest ^{:stratum 2} test-only-declared-routes-pass
  (doseq [[method uri] [[:get "/v1/messages"] [:post "/v1/models"]
                        [:post "/v1/messages/"] [:connect "/v1/messages"]]]
    (is (= {:refusal :path-not-allowed}
           (request/check declaration token (req method uri bearer)))
        (str method " " uri)))
  (is (= {:status 204}
         (get-in (request/check declaration token (req :head "/api/hello" bearer))
                 [:route :local])))
  (is (= {:refusal :upgrade-refused}
         (request/check declaration token (req (assoc bearer "upgrade" "websocket"))))))

(deftest ^{:stratum 2} test-evidence-names-only-declared-routes
  (let [routes (:routes declaration)]
    (is (= "POST /v1/messages" (request/route-label routes (req bearer))))
    (is (= "unmatched-route" (request/route-label routes (req :post (str "/" token) bearer))))
    (is (= "unmatched-method" (request/route-label routes (req :get "/v1/messages" bearer))))
    (is (= "unmatched-method" (request/route-label routes (req (keyword token) "/v1/messages" bearer))))))

(deftest ^{:stratum 2} test-upstream-headers-carry-the-value-and-nothing-the-capsule-chose-for-auth
  (let [sent (request/upstream-headers
              declaration "sk-ant-api03-FAKE-VALUE"
              (merge bearer
                     {"x-api-key" "" "cookie" "a=b" "accept-encoding" "gzip"
                      "range" "bytes=0-1" "if-range" "x" "host" "gateway:8790"
                      "content-length" "10" "connection" "keep-alive, x-hop"
                      "x-hop" "1" "anthropic-version" "2023-06-01"
                      "anthropic-beta" "fake-beta" "content-type" "application/json"}))]
    (is (= {"x-api-key"         "sk-ant-api03-FAKE-VALUE"
            "anthropic-version" "2023-06-01"
            "anthropic-beta"    "fake-beta"
            "content-type"      "application/json"}
           sent))))
