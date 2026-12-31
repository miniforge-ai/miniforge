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
(ns ai.miniforge.sandbox.plan-integration-test
  (:require
   [ai.miniforge.sandbox-http.plan :as plan]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox.plan-fixtures :as fixture]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files) (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check! [root]
  (let [ports (fixture/settings root)
        command fixture/command
        run! #(plan/review! % command)
        result (run! ports)
        view (:projection result)]
    (is (= 200 (:status (response/render command result))))
    (is (= "orders" (get view "planRef")))
    (is (= (get-in ports [:context :targets :plan :plan-digest]) (get view "planDigest")))
    (is (= ["db" "api"] (mapv #(get % "name") (get view "services"))))
    (is (= "example/overdue-order" (get-in view ["data" "profile"])))
    (is (= 4281 (get-in view ["data" "seed"])))
    (is (= 4096 (get-in view ["limits" "storageMib"])))
    (is (not (contains? view "catalog")))
    (is (= result (run! ports)))
    (doseq [changed [(assoc ports :target (random-uuid)) (assoc ports :source-revision "second")
                     (assoc-in ports [:context :snapshot :controllers fx/actor] (random-uuid))
                     (assoc-in ports [:context :session] (random-uuid))]]
      (is (= {:status 409} (run! changed))))
    (is (= {:status 422} (run! (assoc-in ports [:profile :verified-isolation] #{}))))
    (is (= {:status 422} (run! (assoc-in ports [:catalog :example/orders-db-v1 :content] (byte-array 0)))))
    (is (= {:status 409} (run! (assoc-in ports [:profile :policy-revision] 2))))
    (is (= {:status 404} (plan/review! ports (assoc-in command [:mutation :body "arguments" "definitionVersion"] "2"))))
    (is (= {:status 404} (plan/review! (assoc ports :catalog {})
                                       (assoc-in command [:mutation :body "arguments" "definition"] "example/other"))))
    (is (= {:status 404} (plan/review! ports (assoc-in command [:mutation :body "arguments" "project"] "foreign"))))
    (is (= {:status 422} (run! (assoc ports :text "not-a-definition"))))
    (is (= {:status 401} (plan/review! ports (assoc command :principal (random-uuid)))))
    (is (= {:status 503} (run! (assoc ports :db (assoc (w/storage root "other") :expected (get-in ports [:db :expected]))))))
    (doseq [[action code] [[:sandbox/discover 404] [:sandbox/read 404] [:sandbox/plan 403] [:sandbox/use 403]]]
      (is (= {:status code} (run! (update-in ports [:context :snapshot :actions] disj action)))))
    (is (= {:status 503} (run! (assoc-in ports [:context :checker] (constantly :indeterminate)))))
    (is (= {:status 503} (run! (assoc ports :policy-revision 2))))
    (is (= {:status 503} (run! (assoc-in ports [:context :targets :dataset :id] (random-uuid)))))
    (is (= {:status 503} (run! (update-in ports [:context :snapshot] dissoc :controllers))))
    (is (= {:status 400} (plan/review! ports fx/command)))
    (is (= result (run! ports)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} authorized-preview
  (let [root (.toFile (Files/createTempDirectory "review-" (make-array FileAttribute 0)))]
    (try (check! root)
         (finally (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

(comment (authorized-preview))
