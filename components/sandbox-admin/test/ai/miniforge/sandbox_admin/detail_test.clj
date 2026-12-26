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
(ns ai.miniforge.sandbox-admin.detail-test
  "One environment and one operation, over the in-memory v1 service."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} detail-of [env]
  (let [[_ app] (browser/opened env)] (browser/visit app "/environments/env-1")))

(defn- ^{:stratum 0} operation-page [& changes]
  (let [[store app] (browser/opened)
        op (merge samples/operation (apply hash-map changes))]
    (swap! store #(-> % (assoc-in [:operations (:operationId op)] op) (assoc-in [:owners (:operationId op)] "p-apollo")))
    (browser/visit app (str "/operations/" (:operationId op)))))

(deftest ^{:stratum 0} hidden-and-missing-look-the-same
  (let [[_ app] (browser/opened samples/environment)
        [hidden missing] (map #(browser/visit app %) ["/environments/env-hidden" "/environments/env-none"])]
    (is (= 404 (:status hidden)))
    (is (= hidden missing))))

(deftest ^{:stratum 0} an-unlisted-path-has-no-page
  (let [[_ app] (browser/opened samples/environment)]
    (doseq [uri ["/environments" "/environments/" "/environments/env-1/exec" "/environments/a.b" "/operations"]]
      (is (= 404 (:status (browser/visit app uri))) uri))))

(deftest ^{:stratum 0} each-status-has-its-own-name
  (let [id (:operationId samples/operation)
        env (assoc samples/environment :environmentId id :operations [samples/operation]
                   :previews (mapv #(assoc % :previewId id) (:previews samples/environment)))
        page (browser/visit (second (browser/opened env)) (str "/environments/" id))
        names (map second (re-seq #"data-status=\"([^\"]*)\"" (:body page)))]
    (is (= #{id (str "preview/" id) (str "operation/" id)} (set (filter #(str/ends-with? % id) names))))
    (is (= names (distinct names)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-ready-environment-shows-what-was-observed
  (let [page (detail-of samples/environment)]
    (doseq [text ["Ready" "Access active" "2 h left" "Requested: Dedicated kernel" "Observed: Dedicated kernel" "Healthy" "Passed"
                  "Synthetic dataset · small · seed 42" "$1.50 estimated" "No cleanup due" "https://pv-1.preview.test/" "Open preview pv-1"]]
      (is (browser/shows? page text) text))
    (doseq [[id words] [["env-1" "Ready, Access active"] ["env-1/service/web" "web, Healthy"] ["env-1/check" "Application check: Passed"]
                        ["preview/pv-1" "pv-1, Access active"]]]
      (is (browser/shows? page (str "data-status=\"" id "\" data-words=\"" words "\"")) "the refresh module announces a change of this"))
    (is (browser/shows? page "data-refresh=\"60\"") "a settled page is reread slowly, so its ages stay true")
    (is (browser/shows? (detail-of (assoc samples/environment :operations [(assoc samples/operation :state "failed")])) "data-refresh=\"60\""))
    (let [listed (browser/visit (second (browser/opened samples/environment)) "/")]
      (is (browser/shows? listed "data-refresh=\"60\""))
      (is (browser/shows? listed "data-status=\"env-1\" data-words=\"checkout-fix, Ready, Access active, No cleanup due\"")))))

(deftest ^{:stratum 1} what-was-not-observed-is-not-claimed
  (doseq [[changes text] [[{:isolation {:requested "dedicated-kernel"}} "Observed: not verified yet"]
                          [{:cost {:status "unknown"}} "<dt>Cost</dt><dd>Unknown</dd>"]
                          [{:cost {:status "reported"}} "<dt>Cost</dt><dd>Unknown</dd>"]
                          [{:cleanup "unknown"} "Resources may still exist"]
                          [{:cleanup "failed"} "Cleanup failed"]
                          [{:state "seed-failed" :verification "unrun"} "dataset is incomplete"]
                          [{:state "admitted"} "data-refresh=\"3\""]
                          [{:state "provisioning"} "data-refresh=\"3\""]
                          [{:access "pending"} "data-refresh=\"3\""]
                          [{:state "expired" :cleanup "pending"} "data-refresh=\"3\""]
                          [{:state "expired" :cleanup "confirmed"} "data-status=\"env-1/cleanup\" data-words=\"Removal confirmed\""]
                          [{:operations [samples/operation]} "data-refresh=\"3\""]
                          [{:operations [samples/operation]} "data-words=\"Reset data, Accepted\""]
                          [{:observedAt "2026-01-15T11:00:00Z"} "data-tone=\"neutral\">Healthy<"]
                          [{:observedAt "2026-01-15T11:00:00Z" :access "expired"} "data-tone=\"neutral\">Access expired<"]
                          ;; With no access of its own, the only "Access active" is the preview's tag.
                          [{:observedAt "2026-01-15T11:00:00Z" :access "none"} "data-tone=\"neutral\">Access active<"]
                          [{:expiresAt samples/now :previews []} "data-tone=\"neutral\">Access active<"]
                          [{:access "none" :previews [(assoc (first (:previews samples/environment)) :expiresAt samples/now)]}
                           "data-tone=\"neutral\">Access active<"]]]
    (is (browser/shows? (detail-of (merge samples/environment changes)) text) text)))

(deftest ^{:stratum 1} only-an-active-web-preview-is-linked
  (doseq [changes [{:status "withdrawn"} {:status "expired"} {:url "javascript:alert(1)"} {:url "https://"} {:url "https://:bad"}
                   {:url "https://pv.test:70000/"} {:url nil} {:expiresAt samples/now}]]
    (let [preview (into {} (remove (comp nil? val)) (merge (first (:previews samples/environment)) changes))
          page (detail-of (assoc samples/environment :previews [preview]))]
      (is (= 200 (:status page)))
      (is (browser/shows? page "pv-1"))
      (is (not (browser/shows? page "Open preview")) changes))))

(deftest ^{:stratum 1} an-operation-is-followed-until-it-settles
  (let [pending (operation-page)
        uncertain (operation-page :state "uncertain" :reasonCode "reply-lost")
        applied (operation-page :state "applied")]
    (is (every? #(browser/shows? pending %) ["Reset data" "Accepted" "<dd>1 min</dd>" "data-refresh=\"3\"" "/environments/env-1"]))
    (is (every? #(browser/shows? uncertain %) ["Outcome unknown" "may have taken effect" "reply-lost" "data-refresh"]))
    (is (every? #(browser/shows? applied %) ["Completed" "<dd>10 s</dd>"]))
    (is (not (browser/shows? applied "data-refresh")))))

(deftest ^{:stratum 1} service-text-cannot-become-markup
  (let [page (detail-of (assoc samples/environment :name "<img src=x>" :services [{:name "<img src=y>" :status "<img>"}]))]
    (is (= 200 (:status page)))
    (is (not (browser/shows? page "<img")))))
