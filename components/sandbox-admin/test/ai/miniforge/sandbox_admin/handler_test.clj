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
(ns ai.miniforge.sandbox-admin.handler-test
  "The portal driven as a browser drives it, over the in-memory v1 service."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.interface :as portal]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [ai.miniforge.sandbox-admin.service :as service]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} env-with [& changes] (apply assoc samples/environment changes))

(deftest ^{:stratum 0} the-list-shows-scope-lifetime-and-status
  (let [[_ app] (browser/opened samples/environment)
        page (browser/visit app "/")]
    (is (= 200 (:status page)))
    (doseq [text ["test-target" "Local" "Test tenant" "Ada" "checkout-fix" "Apollo" "2 h left" "Ready" "Observed 30 s ago"]]
      (is (browser/shows? page text) text))))

(deftest ^{:stratum 0} a-hidden-environment-is-not-named
  (let [[_ app] (browser/opened samples/environment)]
    (is (not (browser/shows? (browser/visit app "/") "secret-name")))
    (is (= 404 (:status (browser/visit app "/environments/env-hidden"))))))

(deftest ^{:stratum 0} no-session-or-another-host-reaches-no-service
  (let [[store app] (browser/opened samples/environment)]
    (is (= 403 (:status (app {:request-method :get :uri "/" :headers {"host" "evil.test"}}))))
    (swap! store assoc :signed-out true)
    (let [page (browser/visit app "/")]
      (is (= 401 (:status page)))
      (is (not (browser/shows? page "test-target"))))
    (is (empty? (:calls @store)))))

(deftest ^{:stratum 0} a-page-cursor-is-passed-on-only-when-well-formed
  (let [[store app] (browser/opened)]
    (doseq [[query path] [["cursor=abc" "/v1/environments?cursor=abc"] ["cursor=a%26b" "/v1/environments"] ["cursor=a&cursor=b" "/v1/environments"]]]
      (browser/visit app (str "/?" query))
      (is (= path (:path (last (:calls @store)))) query))))

(deftest ^{:stratum 0} a-further-page-is-linked-and-never-called-empty
  (let [[store _] (browser/opened)
        answers {"/v1/capabilities" (:capabilities @store) "/v1/environments" {:environments [] :nextCursor "page-2"}}
        app (portal/handler {:origin browser/origin
                             :authenticate (constantly {:request! (fn [{:keys [path]}] {:status 200 :body (answers path)})})})
        page (browser/visit app "/")]
    (is (= 200 (:status page)))
    (is (browser/shows? page "href=\"/?cursor=page-2\""))
    (is (not (browser/shows? page "No environments")))))

(deftest ^{:stratum 0} a-service-field-is-never-taken-for-a-problem
  (let [[store app] (browser/opened (assoc samples/environment :problem true))]
    (swap! store assoc-in [:capabilities :problem] "problem/forbidden")
    (is (= 200 (:status (browser/visit app "/"))))))

(deftest ^{:stratum 0} service-text-cannot-become-markup
  (let [[_ app] (browser/opened (assoc samples/environment :name "<img src=x onerror=alert(1)>"))
        page (browser/visit app "/")]
    (is (= 200 (:status page)))
    (is (not (browser/shows? page "<img")))))

(deftest ^{:stratum 0} pages-are-private-and-run-no-inline-code
  (let [[_ app] (browser/opened samples/environment)
        page (browser/visit app "/")]
    (is (= "same-origin" (get-in page [:headers "Referrer-Policy"])) "no-referrer would make browsers send Origin: null")
    (is (= "no-store" (get-in page [:headers "Cache-Control"])))
    (is (str/includes? (get-in page [:headers "Content-Security-Policy"]) "default-src 'none'"))
    (is (not (re-find #"(?i)<script(?![^>]*src=)|\son[a-z]+=|\sstyle=" (:body page))))
    (is (= "text/css; charset=utf-8" (get-in (browser/visit app "/assets/portal.css") [:headers "Content-Type"])))
    (is (= 404 (:status (browser/visit app "/assets/../secret"))))))

(deftest ^{:stratum 0} options-are-checked
  (doseq [origin ["portal.test" "http://portal.test:80" "https://portal.test:443" "https://Portal.test" "http://portal.test:08080" "http://portal.test:"
                  "http://portal.test/" "http://ada@portal.test" "http://portal.test:70000" "ftp://portal.test" "http://a b" nil
                  "http://[0:0:0:0:0:0:0:1]:8080" "http://[2001:db8::1]" "http://[fe80::1%25en0]" "http://127.0.0.01" "http://0x7f"]]
    (is (anomaly/anomaly? (portal/handler {:origin origin :authenticate (constantly nil)})) (str origin)))
  (doseq [origin ["http://portal.test" "http://portal.test:8080" "http://portal.test:443" "http://127.0.0.1:8080" "http://[::1]:8080" "https://10.0.0.5"]]
    (is (fn? (portal/handler {:origin origin :authenticate (constantly nil)})) origin)))

(deftest ^{:stratum 0} a-deployment-tunes-its-own-form-limit
  (doseq [[limit status] [[1024 403] [4096 303]]]
    (let [app (portal/handler {:origin browser/origin :settings {:form/max-bytes limit}
                               :authenticate (constantly {:csrf-token "token-1" :request! (service/port (rules/store))})})
          fields (browser/hidden-fields (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog"))))]
      (is (= status (:status (browser/send! app "/environments" (assoc fields :pad (apply str (repeat 2000 "x"))))))))))

(deftest ^{:stratum 0} a-form-is-measured-in-bytes
  (let [read-as #(request/form {:body %} 1024)
        text (str "a=" (apply str (repeat 600 "é")))]
    (is (= [nil nil] (map read-as [text (java.io.ByteArrayInputStream. (.getBytes text "UTF-8"))])))
    (is (= {:a "é"} (read-as "a=é")))))

(deftest ^{:stratum 0} a-deployment-tunes-its-own-preview-lengths
  (let [store (rules/store samples/environment)
        app (portal/handler {:origin browser/origin :settings {:preview/default-minutes 10 :preview/max-minutes 60}
                             :authenticate (constantly {:csrf-token "token-1" :request! (service/port store)})})
        page (browser/visit app "/environments/env-1/preview")
        ask #(browser/send! app "/environments/env-1/preview" (assoc (browser/hidden-fields page) :lifetimeMinutes %))]
    (is (every? (partial browser/shows? page) ["max=\"60\"" "value=\"10\""]))
    (is (browser/shows? (ask 61) "from 1 to 60"))
    (is (empty? (browser/changes store)))
    (is (= 303 (:status (ask 60))))))

(deftest ^{:stratum 0} a-deployment-tunes-its-own-timing
  (let [options {:origin browser/origin :clock #(Instant/parse samples/now)
                 :authenticate (constantly {:request! (service/port (rules/store samples/environment))})}
        listed #(browser/visit (portal/handler (merge options %)) "/")]
    (is (every? (partial browser/shows? (listed {})) ["data-refresh=\"60\"" "data-timeout=\"10000\"" "Observed 30 s ago"]))
    (is (every? (partial browser/shows? (listed {:settings {:refresh/settled-seconds 300 :refresh/timeout-ms 30000 :observation/stale-after-seconds 20}}))
                ["data-refresh=\"300\"" "data-timeout=\"30000\"" "Stale: last observed 30 s ago"]))
    (doseq [wrong [{:refresh/timeout-ms 0} {:refresh/pending-seconds "3"} {:refresh/settled-seconds 3000000} {:refresh/unknown 1} {:form/max-bytes 10} {:preview/max-minutes 10} 7]]
      (is (anomaly/anomaly? (portal/handler (assoc options :settings wrong))) wrong))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-list-does-not-claim-what-was-not-observed
  (doseq [[env text] [[(env-with :state "brand-new-state") "data-tone=\"warn\">Unknown<"]
                      [(env-with :access "expired") "Access expired"]
                      [(env-with :cleanup "unknown") "Cleanup unconfirmed"]
                      [(env-with :cleanup "failed") "Cleanup failed"]
                      [(env-with :observedAt "2026-01-15T11:00:00Z") "Stale: last observed 1 h ago"]
                      [(env-with :observedAt "2026-01-15T11:00:00Z") "data-tone=\"neutral\">Ready<"]
                      [(env-with :observedAt "2026-01-15T11:00:00Z" :access "expired") "data-tone=\"neutral\">Access expired<"]
                      [(env-with :observedAt "2026-01-15T11:00:00Z" :cleanup "failed") "data-tone=\"neutral\">Cleanup failed<"]
                      [(env-with :observedAt "2026-01-15T13:00:00Z") "ahead of this clock"]
                      [(env-with :observedAt "2026-01-15T13:00:00Z") "data-tone=\"neutral\">Ready<"]
                      [(env-with :observedAt "2026-01-15T12:00:30Z") "Observed 0 s ago"]
                      [(env-with :expiresAt samples/now) "Expired"]
                      [(dissoc samples/environment :observedAt) "Not observed yet"]]]
    (let [[_ app] (browser/opened env)]
      (is (browser/shows? (browser/visit app "/") text) text))))

(deftest ^{:stratum 1} a-value-without-a-label-is-unknown
  (doseq [[env text] [[(env-with :state "strange") ">Unknown<"] [(env-with :cleanup "debt") ">Unknown<"]
                      [(env-with :data {:kind "partial"}) "Unknown"]
                      [(assoc-in samples/environment [:isolation :observed] "unobserved") "Observed: Unknown"]]]
    (let [[_ app] (browser/opened env)]
      (is (browser/shows? (browser/visit app "/environments/env-1") text) (str text)))))

(deftest ^{:stratum 1} each-problem-is-its-own-page
  (let [[store app] (browser/opened)]
    (is (browser/shows? (browser/visit app "/") "No environments"))
    (doseq [[change status text] [[{:outage true} 503 "Service unreachable"] [{:status 403} 403 "Not allowed"]
                                  [{:status 503} 503 "Service unavailable"] [{:status 500} 503 "Service unavailable"]
                                  [{:status 401} 401 "Sign in required"] [{:status 406} 502 "Incompatible service"] [{:capabilities {}} 502 "Incompatible service"]
                                  [{:environments {"env-1" (env-with :expiresAt "2026-13-45T00:00:00Z")}} 502 "Incompatible service"]]]
      (let [before @store]
        (swap! store merge change)
        (let [page (browser/visit app "/")]
          (is (= status (:status page)) text)
          (is (browser/shows? page text))
          (is (= (= 502 status) (browser/shows? page "data-problem=\"incompatible\"")) "only this one is not worth waiting out"))
        (reset! store before)))
    (is (= 200 (:status (browser/visit app "/"))) "the page recovers when the service does")))
