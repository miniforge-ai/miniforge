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
(ns ai.miniforge.web-dashboard.server.auth-test
  "Route-level tests for dashboard login."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.string :as str]
   [ai.miniforge.web-dashboard.server :as server]
   [ai.miniforge.web-dashboard.server.auth :as auth]
   [ai.miniforge.web-dashboard.state.core :as state-core]))

;------------------------------------------------------------------------------ Layer 0

;; Test helpers
(defn ^{:stratum 0} fresh-state
  []
  (state-core/create-state
   {:auth (auth/build-auth-state
           {:users [{:username "alice"
                     :password "wonderland"
                     :role :operator}]})}))

(defn ^{:stratum 0} body-stream
  [content]
  (java.io.ByteArrayInputStream. (.getBytes content "UTF-8")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} form-request
  [uri body & [headers]]
  {:uri uri
   :request-method :post
   :headers (merge {"content-type" "application/x-www-form-urlencoded"} headers)
   :body (body-stream body)})

;; Route tests
(deftest ^{:stratum 1} protected-route-redirects-to-login-test
  (testing "GET / redirects to login when auth is enabled"
    (let [handler (server/create-handler (fresh-state))
          response (handler {:uri "/" :request-method :get :headers {}})]
      (is (= 302 (:status response)))
      (is (str/starts-with? (get-in response [:headers "Location"]) "/login?return-to=")))))

(defn ^{:stratum 1} challenge-return-to
  "The return-to an unauthenticated request's challenge names."
  [request]
  (let [response ((server/create-handler (fresh-state)) request)
        location (or (get-in response [:headers "HX-Redirect"])
                     (get-in response [:headers "Location"]))]
    (java.net.URLDecoder/decode (second (str/split location #"return-to=" 2)) "UTF-8")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} api-challenge-returns-to-the-requesting-page-test
  (testing "a POST from a page returns there, not to the POST-only endpoint"
    (is (= "/workflow/wf-1?tab=log"
           (challenge-return-to
            {:uri "/api/workflow/wf-1/command" :request-method :post
             :headers {"referer" "http://localhost:7878/workflow/wf-1?tab=log"}
             :body (body-stream "{}")}))))
  (testing "htmx's HX-Current-URL names the page for its own requests"
    (is (= "/workflows"
           (challenge-return-to
            {:uri "/api/workflows" :request-method :get
             :headers {"hx-current-url" "http://localhost:7878/workflows"
                       "referer" "http://localhost:7878/fleet"}}))))
  (testing "only the path is kept, so the return stays on this server"
    (is (= "/phish"
           (challenge-return-to
            {:uri "/api/workflows" :request-method :get
             :headers {"referer" "https://elsewhere.example/phish"}}))))
  (testing "no page header, or one that does not parse, returns to /"
    (is (= "/" (challenge-return-to {:uri "/api/workflows" :request-method :get :headers {}})))
    (is (= "/" (challenge-return-to {:uri "/api/workflows" :request-method :get
                                     :headers {"referer" "not a url"}}))))
  (testing "a page load still returns to itself"
    (is (= "/fleet?repo=a" (challenge-return-to {:uri "/fleet" :query-string "repo=a"
                                                 :request-method :get :headers {}})))))

(deftest ^{:stratum 2} login-flow-test
  (testing "GET /login serves a login form"
    (let [handler (server/create-handler (fresh-state))
          response (handler {:uri "/login" :request-method :get :headers {}})]
      (is (= 200 (:status response)))
      (is (str/includes? (:body response) "Sign in to the dashboard"))))

  (testing "POST /login with valid credentials sets a session cookie"
    (let [state (fresh-state)
          handler (server/create-handler state)
          login-response (handler (form-request "/login"
                                                "username=alice&password=wonderland&return-to=%2Ffleet"))
          session-cookie (get-in login-response [:headers "Set-Cookie"])
          fleet-response (handler {:uri "/fleet"
                                   :request-method :get
                                   :headers {"cookie" session-cookie}})]
      (is (= 302 (:status login-response)))
      (is (= "/fleet" (get-in login-response [:headers "Location"])))
      (is (str/includes? session-cookie "miniforge-dashboard-session="))
      (is (= 200 (:status fleet-response)))))

  (testing "POST /login with invalid credentials returns 401"
    (let [handler (server/create-handler (fresh-state))
          response (handler (form-request "/login"
                                          "username=alice&password=incorrect&return-to=%2F"))]
      (is (= 401 (:status response)))
      (is (str/includes? (:body response) "Invalid username or password.")))))

(deftest ^{:stratum 2} login-return-to-stays-on-this-server-test
  (testing "a return-to that a browser reads as another host returns to /"
    (doseq [return-to ["%2F%5Celsewhere.example"
                       "%2F%2Felsewhere.example"
                       "%2F%09%2Felsewhere.example"
                       "%2F%0A%2Felsewhere.example"
                       "https%3A%2F%2Felsewhere.example"]]
      (let [handler (server/create-handler (fresh-state))
            response (handler (form-request "/login"
                                            (str "username=alice&password=wonderland&return-to="
                                                 return-to)))]
        (is (= 302 (:status response)))
        (is (= "/" (get-in response [:headers "Location"])) return-to)))))

(deftest ^{:stratum 2} logout-clears-session-test
  (testing "POST /logout clears the current session cookie"
    (let [state (fresh-state)
          handler (server/create-handler state)
          login-response (handler (form-request "/login"
                                                "username=alice&password=wonderland&return-to=%2F"))
          session-cookie (get-in login-response [:headers "Set-Cookie"])
          logout-response (handler {:uri "/logout"
                                    :request-method :post
                                    :headers {"cookie" session-cookie}
                                    :body (body-stream "")})
          after-logout (handler {:uri "/workflows"
                                 :request-method :get
                                 :headers {"cookie" session-cookie}})]
      (is (= 302 (:status logout-response)))
      (is (= "/login" (get-in logout-response [:headers "Location"])))
      (is (str/includes? (get-in logout-response [:headers "Set-Cookie"]) "Max-Age=0"))
      (is (= 302 (:status after-logout))))))
