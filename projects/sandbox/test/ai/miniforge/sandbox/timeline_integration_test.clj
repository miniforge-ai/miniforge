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
(ns ai.miniforge.sandbox.timeline-integration-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-http.timeline :as timeline]
   [ai.miniforge.sandbox-lifecycle.interface.activity :as activity]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} encode [page]
  (.getBytes ^String (json/generate-string page) "UTF-8"))

(defn- ^{:stratum 0} observation [id n]
  {"version" "1.0" "type" "sandbox.transition" "tenantId" (str fx/tenant) "position" n
   "operationId" (str (random-uuid)) "environmentId" id "eventId" (str (random-uuid))
   "producer" "controller" "occurredAt" "2026-12-31T00:00:00Z" "recordedAt" "2026-12-31T00:00:00Z"
   "payload" {"from" "queued" "to" "failed" "revision" 0 "attemptRef" "attempt"}})

(deftest ^{:stratum 0} reject-incomplete-authorization-before-observing
  (let [id (str (random-uuid))
        calls (atom 0)
        context (assoc-in fx/context [:snapshot :tenant] fx/tenant)
        cmd (assoc (dissoc fx/command :mutation) :read {:path (str "/v1/environments/" id "/events") :version "1.0"})
        ports {:custody (signing/memory-custody) :limit 1 :scan-limit 4
               :environment! (fn [_] (swap! calls inc) :allow)
               :load! (constantly []) :event! (constantly :allow)}]
    (doseq [ctx [fx/context
                 (assoc-in fx/context [:snapshot :tenant] (random-uuid))
                 (dissoc context :snapshot)
                 (update context :snapshot dissoc :mapping-revision)
                 (assoc-in context [:snapshot :revision] 0)
                 (assoc context :caller "other")
                 (assoc-in context [:principal :principal/id] (random-uuid))
                 (assoc-in context [:principal :principal/tenant-id] (random-uuid))]]
      (is (= {:status 503} (timeline/page! "local" ctx ports cmd))))
    (is (zero? @calls))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} local-projection
  (let [id (str (random-uuid))
        items (mapv (partial observation id) [3 4 5])
        ports {:custody (signing/memory-custody) :limit 1 :scan-limit 4
               :environment! (constantly :allow) :load! (constantly items)
               :event! (fn [_ event] (if (= (second items) event) :deny :allow))}
        path (str "/v1/environments/" id "/events")
        command (assoc (dissoc fx/command :mutation) :read {:path path :version "1.0" :response-limit 8192})
        context (assoc-in fx/context [:snapshot :tenant] fx/tenant)
        read! #(timeline/page! "local" context %1 %2)
        wire! (fn [cursor]
                (let [cmd (cond-> command cursor (assoc-in [:read :cursor] cursor))
                      reply (response/render cmd (read! ports cmd))]
                  (is (= 200 (:status reply)))
                  (activity/decode id cursor 8192 (:body reply))))
        first-page (wire! nil)
        cursor (get first-page "nextCursor")
        more (wire! cursor)
        end (wire! (get more "nextCursor"))
        resume (assoc-in command [:read :cursor] cursor)]
    (is (= (get (first items) "eventId") (get-in first-page ["events" 0 "eventId"])))
    (is (= (get (last items) "eventId") (get-in more ["events" 0 "eventId"])))
    (is (= [] (get end "events")))
    (is (= (get more "nextCursor") (get end "nextCursor")))
    (is (= {:status 400} (timeline/page! "other" context ports resume)))
    (is (= {:status 400} (read! ports (assoc-in resume [:read :version] "2.0"))))
    (is (= {:status 404} (read! (assoc ports :environment! (constantly :deny)) resume)))
    (is (= {:status 503} (read! (assoc ports :event! (constantly :indeterminate)) resume)))
    (is (nil? (activity/decode id cursor 8192 (encode first-page))))
    (is (nil? (activity/decode id cursor 8192 (encode end))))
    (is (nil? (activity/decode id nil 8 (encode first-page))))
    (doseq [bad [(assoc first-page "environmentId" (str (random-uuid)))
                 (assoc first-page "nextCursor" "x?y")
                 (update first-page "events" into (get first-page "events"))
                 (assoc-in first-page ["events" 0 "payload"] {})
                 (assoc-in first-page ["events" 0 "type"] "other")
                 (assoc-in first-page ["events" 0 "occurredAt"] "today")
                 (assoc-in first-page ["events" 0 "operationId"] "wrong")]]
      (is (nil? (activity/decode id nil 8192 (encode bad)))))))

(comment (local-projection))
