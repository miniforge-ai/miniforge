;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.sandbox-admin.preview-test
  "Only a separate, currently granted preview can leave the portal."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.interface :as portal]
   [ai.miniforge.sandbox-admin.rules :as rules]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [ai.miniforge.sandbox-admin.service :as service]
   [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} page [env grants]
  (let [store (rules/store env)
        app (portal/handler {:origin "https://admin.test"
                             :clock #(Instant/parse samples/now)
                             :authenticate (constantly {:csrf-token "example" :request! (service/port store) :preview-grants grants})})]
    (app {:request-method :get :uri "/environments/env-1" :headers {"host" "admin.test"}})))

(def ^{:private true :stratum 0} approved {["env-1" "pv-1"] "https://pv-1.preview.test"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} links-need-a-current-grant-for-this-preview
  (is (browser/shows? (page samples/environment approved) "https://pv-1.preview.test/"))
  (doseq [grant [nil {} {["other" "pv-1"] "https://pv-1.preview.test"} {["env-1" "other"] "https://pv-1.preview.test"}]]
    (let [response (page samples/environment grant)]
      (is (= 200 (:status response)))
      (is (browser/shows? response "revoke-preview"))
      (is (not (browser/shows? response "https://pv-1.preview.test/"))))))

(deftest ^{:stratum 1} stale-or-unavailable-access-keeps-only-the-withdrawal-link
  (doseq [changes [{:observedAt "2026-01-15T10:00:00Z"} {:expiresAt samples/now} {:access "withdrawn"}]]
    (let [response (page (merge samples/environment changes) approved)]
      (is (not (browser/shows? response "Open preview")))
      (is (browser/shows? response "revoke-preview")))))

(deftest ^{:stratum 1} preview-links-cannot-point-back-to-administration
  (doseq [origin ["https://admin.test" "https://admin.test:8080" "https://Admin.test" "https://admin.test."
                  "http://pv-1.preview.test" "https://user@pv-1.preview.test" "https://pv-1.preview.test/path"]]
    (let [env (assoc-in samples/environment [:previews 0 :url] (str origin "/"))]
      (is (not (browser/shows? (page env {["env-1" "pv-1"] origin}) "Open preview")) origin))))

(deftest ^{:stratum 1} service-urls-cannot-expand-a-grant
  (doseq [url ["https://other.test/" "https://pv-1.preview.test/extra" "https://pv-1.preview.test/?key=sample"
               "https://pv-1.preview.test/#sample" "https://pv-1.preview.test@other.test/"]]
    (let [env (assoc-in samples/environment [:previews 0 :url] url)]
      (is (not (browser/shows? (page env approved) url)) url))))

(comment (links-need-a-current-grant-for-this-preview))
