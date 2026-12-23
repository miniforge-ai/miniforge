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
(ns ai.miniforge.web-dashboard.server.fixtures
  "Shared helpers for tests that drive the assembled dashboard handler as a
   logged-in operator: the dashboard state with one operator, a request body,
   and the session cookie that operator's login returns."
  (:require
   [ai.miniforge.web-dashboard.server.auth :as auth]
   [ai.miniforge.web-dashboard.state.core :as state-core]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} operator-username
  "The one operator `authed-state` configures and `login-cookie` logs in as."
  "alice")

(def ^{:stratum 0} operator-password
  "That operator's password."
  "wonderland")

(defn ^{:stratum 0} body-stream
  "A request body holding `content`."
  [content]
  (java.io.ByteArrayInputStream. (.getBytes (str content) "UTF-8")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authed-state
  "A dashboard with one operator, so read and mutating routes both pass the
   gates once the request carries that operator's session."
  []
  (state-core/create-state
   {:auth (auth/build-auth-state
           {:users [{:username operator-username
                     :password operator-password
                     :role :operator}]})}))

(defn ^{:stratum 1} login-cookie
  "Drive the login flow against `handler` and return the session cookie."
  [handler]
  (-> (handler {:uri "/login"
                :request-method :post
                :headers {"content-type" "application/x-www-form-urlencoded"}
                :body (body-stream (str "username=" operator-username
                                        "&password=" operator-password
                                        "&return-to=%2F"))})
      (get-in [:headers "Set-Cookie"])))
