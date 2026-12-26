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
(ns ai.miniforge.sandbox-admin.launch-test
  "Launching an environment and refusing foreign changes, over the in-memory v1 service."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reviewed-plan
  "The hidden fields of the create button a reviewed plan shows."
  [app]
  (browser/hidden-fields (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))))

(deftest ^{:stratum 0} launch-shows-the-plan-before-it-creates
  (let [[store app] (browser/opened)
        catalog (browser/visit app "/catalog")
        plan (browser/send! app "/plans" (browser/hidden-fields catalog))]
    (doseq [text ["test-target" "Test tenant" "Apollo" "Dedicated kernel" "Synthetic dataset · small · seed 42" "4 h" "Unknown" samples/digest]]
      (is (browser/shows? plan text) text))
    (is (= ["/v1/plans"] (map :path (browser/changes store))) "nothing is created by reviewing")
    (let [created (browser/send! app "/environments" (browser/hidden-fields plan))
          operation (browser/visit app (get-in created [:headers "Location"]))]
      (is (= 303 (:status created)))
      (is (= {:version "1.0" :arguments {:planRef "plan-1" :planDigest samples/digest}} (:body (last (browser/changes store)))))
      (is (browser/shows? operation "Accepted"))
      (is (browser/shows? operation "data-refresh=\"3\"")))))

(deftest ^{:stratum 0} unavailable-isolation-withholds-create
  (let [[store app] (browser/opened)]
    (swap! store assoc-in [:plan :isolation :available] false)
    (let [plan (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))]
      (is (browser/shows? plan "cannot supply Dedicated kernel isolation"))
      (is (not (browser/shows? plan "Create environment"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} changes-come-only-from-the-portals-own-forms
  (let [[store app] (browser/opened)
        uri "/environments"
        fields (reviewed-plan app)
        request {:request-method :post :uri uri :headers {"host" "portal.test:8080" "origin" browser/origin}}]
    (doseq [[why req] {"other origin" (assoc request :body (browser/encoded fields) :headers {"host" "portal.test:8080" "origin" "http://evil.test"})
                       "no origin" (assoc request :body (browser/encoded fields) :headers {"host" "portal.test:8080"})
                       "other host" (assoc request :body (browser/encoded fields) :headers {"host" "evil.test" "origin" browser/origin})
                       "wrong token" (assoc request :body (browser/encoded (assoc fields :csrf "guess")))
                       "no token" (assoc request :body (browser/encoded (dissoc fields :csrf)))
                       "repeated field" (assoc request :body (str (browser/encoded fields) "&csrf=token-1"))
                       "oversized" (assoc request :body (browser/encoded (assoc fields :pad (apply str (repeat 20000 "x")))))
                       "no body" request}]
      (is (= 403 (:status (app req))) why))
    (is (empty? (:operations @store)))))

(deftest ^{:stratum 1} a-lost-reply-is-retried-with-the-same-key
  (let [[store app] (browser/opened)
        fields (reviewed-plan app)]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! app "/environments" fields)]
      (is (= 503 (:status lost)))
      (is (browser/shows? lost "may already have been accepted")))
    (swap! store assoc :outage true)
    (is (= fields (browser/hidden-fields (browser/send! app "/environments" fields))) "the request survives a second outage")
    (swap! store dissoc :outage :lost-reply)
    (is (= 303 (:status (browser/send! app "/environments" fields))))
    (is (= 1 (count (:operations @store))))))

(deftest ^{:stratum 1} a-changed-or-malformed-plan-creates-nothing
  (let [[store app] (browser/opened)
        fields (reviewed-plan app)
        changed (browser/send! app "/environments" (assoc fields :planDigest (apply str (repeat 64 "b"))))]
    (is (= 409 (:status changed)))
    (is (not (browser/shows? changed "Send again")))
    (doseq [bad [(dissoc fields :planRef) (assoc fields :key "bad key") (assoc fields :planDigest "x")]]
      (is (= 400 (:status (browser/send! app "/environments" bad)))))
    (is (= 2 (count (browser/changes store))) "the plan and the changed plan; malformed forms are not sent")
    (is (empty? (:operations @store)))))
