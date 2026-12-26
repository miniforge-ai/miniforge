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
   [ai.miniforge.sandbox-admin.rules :as rules]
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
    (doseq [text ["test-target" "Test tenant" "Apollo" "Dedicated kernel" "Synthetic dataset · small · seed 42" "4 h" "Unknown" "4f2a9c1" "Private"
                  "Schema version 3" "Generator version 2.1" "Clock fixed at 2026-01-01T00:00:00Z" samples/digest]]
      (is (browser/shows? plan text) text))
    (is (= ["/v1/plans"] (map :path (browser/changes store))) "nothing is created by reviewing")
    (let [created (browser/send! app "/environments" (browser/hidden-fields plan))
          operation (browser/visit app (get-in created [:headers "Location"]))]
      (is (= 303 (:status created)))
      (is (= {:version "1.0" :arguments {:planRef "plan-1" :planDigest samples/digest}} (:body (last (browser/changes store)))))
      (is (browser/shows? operation "Accepted"))
      (is (browser/shows? operation "data-refresh=\"3\"")))))

(deftest ^{:stratum 0} the-plan-shows-its-whole-lifetime-and-baseline
  (let [[store app] (browser/opened)
        review #(browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))
        baseline (apply str (repeat 64 "c"))]
    (doseq [[seconds text] [[5400 "<dd>1 h 30 min</dd>"] [90061 "<dd>1 d 1 h 1 min 1 s</dd>"] [45 "<dd>45 s</dd>"]]]
      (swap! store assoc-in [:plan :lifetimeSeconds] seconds)
      (is (browser/shows? (review) text)))
    (swap! store assoc-in [:plan :data] {:kind "static" :fixture "billing/baseline" :schemaVersion "7" :sha256 baseline})
    (is (every? (partial browser/shows? (review)) ["Fixed dataset" "Fixture billing/baseline" "Schema version 7" baseline]))
    (swap! store update-in [:plan :data] dissoc :sha256)
    (is (= 502 (:status (review))) "a baseline nobody can identify is not offered")
    (swap! store assoc-in [:plan :data] {:kind "empty"})
    (is (browser/shows? (review) "Empty dataset"))))

(deftest ^{:stratum 0} a-plan-the-portal-cannot-describe-is-refused
  (doseq [[path value] (assoc (zipmap [[:isolation :requested] [:egress] [:access] [:data :kind]] (repeat "something-new")) [:services] [])
          :let [[store app] (browser/opened)
                form (browser/hidden-fields (browser/visit app "/catalog"))]]
    (swap! store assoc-in (into [:plan] path) value)
    (is (= 502 (:status (browser/send! app "/plans" form))) path)))

(deftest ^{:stratum 0} a-form-returns-exactly-what-it-was-given
  (let [[store app] (browser/opened)
        id "a&b <\"c'> &amp;"]
    (swap! store assoc :definitions [(assoc samples/definition :id id)])
    (let [catalog (browser/visit app "/catalog")]
      (swap! store assoc :outage true)
      (is (= id (:definition (browser/hidden-fields (browser/send! app "/plans" (browser/hidden-fields catalog))))))
      (swap! store dissoc :outage)
      (browser/send! app "/plans" (browser/hidden-fields catalog))
      (is (= id (get-in (last (browser/changes store)) [:body :arguments :definition]))))))

(deftest ^{:stratum 0} unavailable-isolation-withholds-create
  (let [[store app] (browser/opened)]
    (swap! store assoc-in [:plan :isolation :available] false)
    (let [plan (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))]
      (is (browser/shows? plan "cannot supply Dedicated kernel isolation"))
      (is (not (browser/shows? plan "Create environment"))))))

(deftest ^{:stratum 0} reviewing-again-cannot-create-twice
  (let [[store app] (browser/opened)
        review (browser/hidden-fields (browser/visit app "/catalog"))
        create! #(browser/send! app "/environments" (browser/hidden-fields (browser/send! app "/plans" review)))]
    (is (= (create!) (create!)))
    (is (= 1 (count (:operations @store))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-recorded-failure-links-its-operation
  (let [id "00000000-0000-4000-8000-000000000009"
        [_ app] (browser/opened)
        fields (reviewed-plan app)]
    (doseq [[body linked?] [[{:operationId id} true] [{:operationId "../x"} false] [nil false]]]
      (let [failing (browser/portal-over (atom {:capabilities (:capabilities @(rules/store)) :refuse (rules/answer 422 body)}))
            [review page] (for [[uri form] [["/plans" (browser/hidden-fields (browser/visit app "/catalog"))] ["/environments" fields]]]
                            (browser/send! failing uri form))]
        (is (= 422 (:status page) (:status review)))
        (is (= linked? (browser/shows? review (str "href=\"/operations/" id))))
        (is (= linked? (browser/shows? page (str "href=\"/operations/" id))
               (browser/shows? page "href=\"/operations/")))))))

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
      (let [refused (app req)]
        (is (= 403 (:status refused)) why)
        (is (= (contains? #{"wrong token" "no token"} why) (browser/shows? refused "Send again")) "only the portal's own form is offered again")))
    (is (empty? (:operations @store)))))

(deftest ^{:stratum 1} a-lost-reply-is-retried-with-the-same-key
  (let [[store app] (browser/opened)
        fields (reviewed-plan app)]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! app "/environments" fields)]
      (is (= 503 (:status lost)))
      (is (browser/shows? lost "may have been accepted")))
    (swap! store assoc :outage true)
    (is (= fields (browser/hidden-fields (browser/send! app "/environments" fields))) "the request survives a second outage")
    (swap! store dissoc :outage :lost-reply)
    (is (= 303 (:status (browser/send! app "/environments" fields))))
    (is (= 409 (:status (browser/send! app "/environments" (assoc fields :planRef "plan-2")))))
    (is (= 303 (:status (browser/send! app "/environments" fields))) "a conflicting retry leaves the first answer in place")
    (is (= 1 (count (:operations @store))))))

(deftest ^{:stratum 1} a-lost-reply-survives-a-new-sign-in
  (doseq [ended [{:signed-out true} {:status 401}]]
    (let [[store app] (browser/opened)
          fields (reviewed-plan app)
          again! #(browser/send! app "/environments" (browser/hidden-fields %))]
      (swap! store assoc :lost-reply true)
      (browser/send! app "/environments" fields)
      (swap! store #(merge (dissoc % :lost-reply) ended))
      (let [signed-out (browser/send! app "/environments" fields)]
        (is (= 401 (:status signed-out)))
        (swap! store #(assoc (apply dissoc % (keys ended)) :csrf-token "token-2"))
        (let [changed (again! signed-out)]
          (is (= 403 (:status changed)))
          (is (= (assoc fields :csrf "token-2") (browser/hidden-fields changed)))
          (is (= 303 (:status (again! changed))))
          (is (= 1 (count (:operations @store)))))))))

(deftest ^{:stratum 1} a-lost-reply-is-only-retried-by-its-own-caller
  (let [[store app] (browser/opened)
        fields (reviewed-plan app)
        sign-in! (fn [tenant id token] (swap! store #(-> % (assoc :csrf-token token) (assoc-in [:capabilities :tenant :id] tenant) (assoc-in [:capabilities :operator :id] id))))
        again! #(browser/send! app "/environments" (browser/hidden-fields %))]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! app "/environments" fields)]
      (swap! store dissoc :lost-reply)
      (doseq [token ["token-1" "token-2"] [tenant id] [["t-1" "u-bob"] ["t-2" "u-ada"]]]
        (sign-in! tenant id token)
        (let [other (again! lost)]
          (is (= 403 (:status other)))
          (is (browser/shows? other "belongs to another account"))
          (is (not (browser/shows? other "Send again")))))
      (swap! store assoc :status 503)
      (is (= 403 (:status (let [down (again! lost)] (swap! store dissoc :status) (again! down)))) "an outage does not hand it over")
      (sign-in! "t-1" "u-ada" "token-3")
      (is (= 303 (:status (again! (again! lost)))))
      (is (= 1 (count (:operations @store)))))))

(deftest ^{:stratum 1} a-lost-reply-survives-revoked-access
  (doseq [status [403 404]]
    (let [[store app] (browser/opened)
          fields (reviewed-plan app)
          again! #(browser/send! app "/environments" (browser/hidden-fields %))]
      (swap! store assoc :lost-reply true)
      (browser/send! app "/environments" fields)
      (swap! store #(assoc (dissoc % :lost-reply) :refuse (rules/answer status {})))
      (let [denied (again! (browser/send! app "/environments" fields))]
        (is (= status (:status denied)) "also when the page was reloaded, which sends the first form again")
        (swap! store dissoc :refuse)
        (is (= 303 (:status (again! denied))))
        (is (= 1 (count (:operations @store))))))))

(deftest ^{:stratum 1} a-changed-or-malformed-plan-creates-nothing
  (let [[store app] (browser/opened)
        fields (reviewed-plan app)
        _ (swap! store assoc-in [:plan :planDigest] (apply str (repeat 64 "b")))
        changed (browser/send! app "/environments" fields)]
    (is (= 409 (:status changed)))
    (is (not (browser/shows? changed "Send again")))
    (doseq [bad [(dissoc fields :planRef) (assoc fields :key "bad key") (assoc fields :planDigest "x")]]
      (is (= 400 (:status (browser/send! app "/environments" bad)))))
    (is (= 2 (count (browser/changes store))) "the plan and the changed plan; malformed forms are not sent")
    (is (empty? (:operations @store)))))
