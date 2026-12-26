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
(ns ai.miniforge.sandbox-admin.action-test
  "Changing environments, over the in-memory v1 service."
  (:require
   [ai.miniforge.sandbox-admin.browser :as browser]
   [ai.miniforge.sandbox-admin.samples :as samples]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} env-with [& changes] (apply assoc samples/environment changes))

(deftest ^{:stratum 0} release-needs-the-name
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/destroy"))
        wrong (browser/send! app "/environments/env-1/destroy" (assoc fields :confirmName "checkout"))]
    (is (= 400 (:status wrong)))
    (is (browser/shows? wrong "Nothing was sent"))
    (is (empty? (browser/changes store)))
    (is (= (dissoc fields :csrf) (dissoc (browser/hidden-fields wrong) :csrf)) "the second try is the same request")
    (is (= 303 (:status (browser/send! app "/environments/env-1/destroy" (assoc (browser/hidden-fields wrong) :confirmName "checkout-fix")))))
    (is (= {:version "1.0" :expectedRevision 7 :arguments {:confirm true}} (:body (first (browser/changes store)))))))

(deftest ^{:stratum 0} a-release-retried-after-it-worked-shows-its-operation
  (let [[store app] (browser/opened samples/environment)
        uri "/environments/env-1/destroy"
        fields (assoc (browser/hidden-fields (browser/visit app uri)) :confirmName "checkout-fix")
        first-reply (browser/send! app uri fields)]
    (swap! store update :environments dissoc "env-1")
    (is (= first-reply (browser/send! app uri fields)))
    (is (= 1 (count (:operations @store))))))

(deftest ^{:stratum 0} fenced-verbs-send-the-reviewed-lease
  (doseq [[verb extra arguments] [["reset" {} {:confirm true}] ["clone" {:destinationProject "p-apollo"} {:destinationProject "p-apollo"}]
                                  ["preview" {:lifetimeMinutes 30} {:lifetimeSeconds 1800}]]]
    (testing verb
      (let [[store app] (browser/opened samples/environment)
            uri (str "/environments/env-1/" verb)
            fields (merge (browser/hidden-fields (browser/visit app uri)) extra)]
        (is (empty? (browser/changes store)) "opening the confirmation changes nothing")
        (is (= 303 (:status (browser/send! app uri fields))))
        (is (= {:version "1.0" :expectedRevision 7 :leaseId "lease-1" :leaseGeneration 3 :arguments arguments}
               (:body (first (browser/changes store)))))))))

(deftest ^{:stratum 0} a-newer-lease-is-never-adopted
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))]
    (swap! store update-in [:environments "env-1"] assoc :leaseGeneration 4)
    (let [page (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 409 (:status page)))
      (is (browser/shows? page "Changed since you reviewed it"))
      (is (not (browser/shows? page "Send again")))
      (is (empty? (:operations @store))))))

(deftest ^{:stratum 0} a-lost-reply-is-retried-with-the-same-key
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))]
    (swap! store assoc :lost-reply true)
    (let [lost (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 503 (:status lost)))
      (is (browser/shows? lost "may already have been accepted")))
    (swap! store assoc :outage true)
    (is (= (dissoc fields :csrf) (dissoc (browser/hidden-fields (browser/send! app "/environments/env-1/reset" fields)) :csrf))
        "the request survives a second outage")
    (swap! store dissoc :outage :lost-reply)
    (let [again (browser/send! app "/environments/env-1/reset" fields)]
      (is (= 303 (:status again)))
      (is (= 1 (count (:operations @store)))))))

(deftest ^{:stratum 0} withdrawing-a-preview-ends-its-link
  (let [[store app] (browser/opened samples/environment)
        uri "/environments/env-1/revoke-preview"]
    (is (browser/shows? (browser/visit app "/environments/env-1") "https://pv-1.preview.test/"))
    (is (= 404 (:status (browser/visit app (str uri "?preview=pv-other")))))
    (is (= 303 (:status (browser/send! app uri (browser/hidden-fields (browser/visit app (str uri "?preview=pv-1")))))))
    (is (= {:previewId "pv-1"} (get-in (first (browser/changes store)) [:body :arguments])))
    (let [page (browser/visit app "/environments/env-1")]
      (is (not (browser/shows? page "https://pv-1.preview.test/")))
      (is (browser/shows? page "Access withdrawn")))))

(deftest ^{:stratum 0} malformed-forms-reach-no-service
  (let [[store app] (browser/opened samples/environment)
        fields (browser/hidden-fields (browser/visit app "/environments/env-1/reset"))]
    (doseq [bad [(dissoc fields :leaseId) (assoc fields :key "bad key") (assoc fields :expectedRevision "x")]]
      (is (= 400 (:status (browser/send! app "/environments/env-1/reset" bad)))))
    (doseq [minutes ["0" "10081" "soon"]]
      (let [page (browser/send! app "/environments/env-1/preview" (assoc fields :lifetimeMinutes minutes))]
        (is (= 400 (:status page)))
        (is (browser/shows? page "from 1 to 10080") minutes)))
    (is (empty? (browser/changes store)))))

(deftest ^{:stratum 0} cancel-names-the-revision-shown
  (let [[store app] (browser/opened samples/environment)
        started (browser/send! app "/environments/env-1/reset" (browser/hidden-fields (browser/visit app "/environments/env-1/reset")))
        uri (get-in started [:headers "Location"])]
    (is (= 303 (:status (browser/send! app (str uri "/cancel") (browser/hidden-fields (browser/visit app uri))))))
    (is (= {:operationRevision 1} (get-in (last (browser/changes store)) [:body :arguments])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} actions-the-service-does-not-list-are-refused
  (let [[_ app] (browser/opened (env-with :actions ["clone"]))]
    (is (not (browser/shows? (browser/visit app "/environments/env-1") "Reset data")))
    (is (= 403 (:status (browser/visit app "/environments/env-1/reset"))))))
