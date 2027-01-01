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
(ns ai.miniforge.sandbox-admin.discovery-test
  "The portal follows the authenticated offer on each request."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} incompatible-discovery-stops-before-any-read
  (doseq [[field value] [[:apiVersion "2.0"] [:sandboxEventVersions ["2.0"]] [:operations nil] [:target {:name "test" :mode "local"}]]]
    (let [[store app] (browser/opened samples/environment)]
      (swap! store assoc-in [:capabilities field] value)
      (is (= 502 (:status (browser/visit app "/"))) field)
      (is (= ["/v1/capabilities"] (mapv :path (:calls @store))) field))))

(deftest ^{:stratum 0} listing-only-has-no-unsupported-links
  (let [[store app] (browser/opened samples/environment)]
    (swap! store assoc-in [:capabilities :operations] ["list"])
    (let [page (browser/visit app "/")]
      (is (browser/shows? page "checkout-fix"))
      (doseq [path ["/catalog" "/environments/env-1" "/environments/env-1/reset" "/operations/abc"]]
        (is (not (browser/shows? page (str "href=\"" path "\""))) path)
        (is (= 404 (:status (browser/visit app path))) path)))
    (is (= ["/v1/capabilities" "/v1/environments"] (distinct (map :path (:calls @store)))))))

(deftest ^{:stratum 0} current-offer-filters-controls-and-old-posts
  (let [[store app] (browser/opened samples/environment)
        reset-path "/environments/env-1/reset"
        fields (browser/hidden-fields (browser/visit app reset-path))]
    (is (:key fields))
    (swap! store assoc-in [:capabilities :operations] ["inspect" "clone" "status"])
    (let [page (browser/visit app "/environments/env-1")]
      (is (browser/shows? page "/env-1/clone"))
      (doseq [hidden ["/env-1/reset" "/env-1/destroy" "/env-1/preview" "/env-1/revoke-preview" "https://pv-1.preview.test/"]]
        (is (not (browser/shows? page hidden)) hidden)))
    (is (= 404 (:status (browser/send! app reset-path fields))))
    (is (empty? (browser/changes store)))))

(deftest ^{:stratum 0} catalog-plan-and-create-are-separate
  (let [[store app] (browser/opened)]
    (swap! store assoc-in [:capabilities :operations] ["catalog"])
    (is (not (browser/shows? (browser/visit app "/catalog") "action=\"/plans\"")))
    (swap! store assoc-in [:capabilities :operations] ["catalog" "plan"])
    (let [fields (browser/hidden-fields (browser/visit app "/catalog"))
          plan (browser/send! app "/plans" fields)]
      (is (= 200 (:status plan)))
      (is (not (browser/shows? plan "action=\"/environments\""))))))

(deftest ^{:stratum 0} a-target-switch-invalidates-the-reviewed-form
  (let [[store app] (browser/opened samples/environment)
        path "/environments/env-1/reset"
        fields (browser/hidden-fields (browser/visit app path))]
    (swap! store assoc-in [:capabilities :target :id] "other")
    (is (= 403 (:status (browser/send! app path fields))))
    (is (empty? (browser/changes store)))))

(deftest ^{:stratum 0} status-is-required-to-follow-accepted-changes
  (let [[store app] (browser/opened samples/environment)]
    (swap! store assoc-in [:capabilities :operations] ["inspect" "reset" "create" "plan" "catalog"])
    (let [page (browser/visit app "/environments/env-1")
          plan (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))]
      (is (= 200 (:status page) (:status plan)))
      (is (not (browser/shows? page "/env-1/reset")))
      (is (not (browser/shows? plan "action=\"/environments\""))))))

(deftest ^{:stratum 0} operator-rights-and-offered-actions-are-both-needed
  (let [[store app] (browser/opened (assoc samples/environment :actions []))
        id (:operationId samples/operation)
        path (str "/operations/" id)]
    (is (not (browser/shows? (browser/visit app "/environments/env-1") "/env-1/reset")))
    (swap! store assoc :operations {id (assoc samples/operation :cancellable true)} :owners {id "p-apollo"})
    (let [fields (browser/hidden-fields (browser/visit app path))]
      (is (:key fields))
      (swap! store assoc-in [:capabilities :operations] ["status"])
      (let [page (browser/visit app path)]
        (is (= 200 (:status page)))
        (is (not (browser/shows? page "/cancel")))
        (is (not (browser/shows? page "/environments/env-1"))))
      (is (= 404 (:status (browser/send! app (str path "/cancel") fields))))
      (is (empty? (browser/changes store))))))

(deftest ^{:stratum 0} refresh-detects-identity-changes-even-with-the-same-names
  (doseq [subject [:target :tenant :operator]]
    (let [[store app] (browser/opened)
          header #(re-find #"<header[^>]*>" (:body (browser/visit app "/")))
          original (header)]
      (swap! store assoc-in [:capabilities subject :id] "another")
      (is (not= original (header)) subject))))

(deftest ^{:stratum 0} a-withdrawn-create-keeps-the-original-intent
  (let [[store app] (browser/opened)
        review (browser/send! app "/plans" (browser/hidden-fields (browser/visit app "/catalog")))
        fields (browser/hidden-fields review)
        send! #(browser/send! app "/environments" (browser/hidden-fields %))]
    (swap! store assoc :lost-reply true)
    (let [lost (send! review)]
      (swap! store #(-> % (dissoc :lost-reply) (assoc-in [:capabilities :operations] ["status"])))
      (let [paused (send! lost)]
        (is (= 404 (:status paused)))
        (is (= fields (browser/hidden-fields paused)))
        (is (browser/shows? paused "Check availability"))
        (is (= 2 (count (browser/changes store))))
        (swap! store update-in [:capabilities :operations] conj "create")
        (is (= 303 (:status (send! paused))))
        (is (= 1 (count (:operations @store))))))))

(comment (listing-only-has-no-unsupported-links))
