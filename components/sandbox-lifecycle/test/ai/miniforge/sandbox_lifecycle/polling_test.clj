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
(ns ai.miniforge.sandbox-lifecycle.polling-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.polling :as poll]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} id (random-uuid))

(defn- ^{:stratum 0} encode [data]
  (.getBytes ^String (json/generate-string data) "UTF-8"))

(defn- ^{:stratum 0} path [operation] (str "/v1/operations/" operation))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} receipt {"operationId" (str id) "operationUrl" (path id)})

(def ^{:stratum 1} view
  {"operationId" (str id) "eventsUrl" (str (path id) "/events") "position" 0 "cursor" "initial"
   "operationRevision" 1 "cancellable" false "action" "create" "state" "failed"
   "requestedAt" "2026-01-02T01:02:03Z" "changedAt" "2026-01-02T01:02:03.0000000001Z"})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} expired-history
  (let [answer {"operationUrl" (path id) "oldestAvailable" 3}
        data (encode answer)]
    (is (= answer (poll/expired id "1.0" 2048 data)))
    (is (nil? (poll/expired (random-uuid) "1.0" 2048 data)))
    (is (nil? (poll/expired id "2.0" 2048 data)))
    (doseq [bad [(assoc answer "oldestAvailable" 0) (assoc answer "oldestAvailable" 1) (assoc answer "cursor" "leak") receipt]]
      (is (nil? (poll/expired id "1.0" 2048 (encode bad)))))))

(deftest ^{:stratum 2} accepted-or-recorded
  (let [data (encode receipt)
        size (alength ^bytes data)]
    (doseq [status [202 422 503]]
      (is (= receipt (poll/reference status size data))))
    (doseq [status [200 302 400 401 403 404 409 nil 202.0]]
      (is (nil? (poll/reference status size data))))
    (is (nil? (poll/reference 202 (dec size) data)))
    (doseq [bad [(assoc receipt "operationId" (str (random-uuid))) (assoc receipt "credentials" "secret")
                 (assoc receipt "operationUrl" (str "https://example.invalid" (path id)))
                 {"operationId" "1-1-1-1-1" "operationUrl" "/v1/operations/1-1-1-1-1"}]]
      (is (nil? (poll/reference 202 2048 (encode bad)))))))

(deftest ^{:stratum 2} complete-bound-snapshot
  (let [read! #(poll/snapshot id "1.0" 2048 %)
        allocated (assoc view "environmentId" "E" "reasonCode" "denied")]
    (is (= view (read! (encode view))))
    (is (= allocated (read! (encode allocated))))
    (is (nil? (poll/snapshot (random-uuid) "1.0" 2048 (encode view))))
    (is (nil? (poll/snapshot id "1.1" 2048 (encode view))))
    (doseq [bad (concat (map #(dissoc view %) (keys view))
                        (map #(merge view %) [{"extra" 42} {"position" 1.0} {"position" -1}
                                              {"operationRevision" 9007199254740992} {"cancellable" "true"}
                                              {"cursor" "x?y"} {"state" nil} {"environmentId" nil}
                                              {"changedAt" "2026-01-01T00:00:00Z"}
                                              {"eventsUrl" (str (path id) "/events#other")}]))]
      (is (nil? (read! (encode bad)))))
    (is (nil? (read! (.getBytes (str "{\"position\":0," (subs (json/generate-string view) 1)) "UTF-8"))))
    (is (nil? (read! (byte-array [-1]))))))
