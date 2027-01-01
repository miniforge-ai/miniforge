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
(ns ai.miniforge.sandbox-client.operations-test
  (:require
   [ai.miniforge.sandbox-client.accepted :as accepted]
   [ai.miniforge.sandbox-client.enrollment-test :refer [enrollment]]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.interface.operations :as ops]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pins
  {:operator (str (get-in enrollment [:identity/principal :principal/id]))
   :tenant (str (get-in enrollment [:identity/tenant :tenant/id])) :target "installation"})

(defn- ^{:stratum 0} data [m]
  (.getBytes ^String (json/generate-string m) "UTF-8"))

(defn- ^{:stratum 0} mode [s]
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString s))]))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} offer
  {"apiVersion" "1.0" "sandboxEventVersions" ["1.0"]
   "target" {"id" "installation" "mode" "local" "name" "Machine"}
   "tenant" {"id" (:tenant pins) "name" "Example"}
   "operator" {"id" (:operator pins) "name" "Operator"}
   "operations" ["create" "status" "events"] "isolationProfiles" ["shared-kernel"]})

(def ^{:stratum 1} create
  [:create "intent" (data {:version "1.0" :arguments {:planRef "orders" :planDigest (apply str (repeat 64 "f"))}})])

(defn- ^{:stratum 1} exercise! [check!]
  (let [dir (Files/createTempDirectory "local-" (mode "rwx------"))
        path (.resolve dir "key")]
    (try
      (Files/createFile path (mode "rw-------"))
      (spit (.toFile path) (apply str (repeat 64 "b")))
      (check! {:limit 4096 :enrollment enrollment :path path :pins pins :profile :isolation/shared-kernel})
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} refuse-create-without-link-support
  (exercise!
   (fn [settings]
     (let [called (atom false)
           client! (fn [_ _] (reset! called true) {:outcome :refused})
           unavailable! (fn [_ _] (throw (UnsupportedOperationException. "no hard links")))]
       (with-redefs [local-path/link! unavailable!]
         (is (= {:outcome :unavailable} (accepted/invoke! client! settings create))))
       (is (false? @called))))))

(deftest ^{:stratum 2} refuse-before-transmission
  (exercise!
   (fn [settings]
     (let [calls (atom [])
           cfg (assoc settings :send! #(swap! calls conj (:target %)))]
       (doseq [bad [nil [:status "bad"] [:events (random-uuid) "cursor"] [:create "a" (data {})]
                    [:events (random-uuid) "invalid!" 4] [:events (random-uuid) "cursor" -1]]]
         (is (= {:outcome :invalid} (ops/invoke! cfg bad))))
       (doseq [bad [(assoc-in cfg [:pins :operator] "other")
                    (assoc-in cfg [:pins :tenant] "other") (dissoc cfg :send!)]]
         (is (= {:outcome :configuration} (ops/invoke! bad create))))
       (is (empty? @calls))))))

(deftest ^{:stratum 2} negotiate-each-time
  (exercise!
   (fn [settings]
     (let [seen (atom [])
           current (atom offer)
           send! (fn [request]
                   (swap! seen conj (:target request))
                   {:status 200 :body (data @current)})
           config (assoc settings :send! send!)]
       (is (= {:outcome :read :value offer} (ops/invoke! config [:capabilities])))
       (doseq [change [(assoc offer "sandboxEventVersions" ["2.0"])
                       (assoc offer "operations" ["status"]) (assoc offer "isolationProfiles" [])
                       (assoc-in offer ["target" "id"] "foreign")]]
         (reset! current change)
         (is (= {:outcome :unavailable} (ops/invoke! config create))))
       (is (= (repeat 5 "/v1/capabilities") @seen))))))

(deftest ^{:stratum 2} submit-at-most-once
  (exercise!
   (fn [settings]
     (let [id (random-uuid)
           ref {"operationId" (str id) "operationUrl" (str "/v1/operations/" id)}
           response (atom nil)
           seen (atom [])
           send! (fn [{:keys [target] :as request}]
                   (swap! seen conj request)
                   (if (= "/v1/capabilities" target)
                     {:status 200 :body (data offer)}
                     (@response)))
           cfg (assoc settings :send! send!)]
       (doseq [[reply expected]
               [[(constantly nil) {:outcome :uncertain}]
                [#(throw (ex-info "private" {})) {:outcome :uncertain}]
                [(constantly {:status 202 :body (data ref)}) {:outcome :accepted :value ref}]
                [(constantly {:status 503 :body (data ref)}) {:outcome :uncertain :operation-id id}]
                [(constantly {:status 422 :body (data ref)}) {:outcome :failed :operation-id id}]
                [(constantly {:status 202 :body (data (assoc ref "operationUrl" "/wrong"))}) {:outcome :uncertain}]
                [(constantly {:status 401 :body (data ref)}) {:outcome :unauthenticated}]
                [(constantly {:status 404 :body (data ref)}) {:outcome :missing}]
                [(constantly {:status 409 :body (data ref)}) {:outcome :conflict}]
                [(constantly {:status 202 :body (byte-array 4097)}) {:outcome :uncertain}]
                [(constantly {:status 202 :extra true :body (data ref)}) {:outcome :uncertain}]]]
         (reset! seen [])
         (reset! response reply)
         (is (= expected (ops/invoke! cfg create)))
         (is (= ["/v1/capabilities" "/v1/environments"] (mapv :target @seen)))
         (is (= ["Idempotency-Key" "intent"] (peek (:headers (last @seen)))))
         (is (= (seq (peek create)) (seq (:body (last @seen))))))))))

(deftest ^{:stratum 2} interruption-after-transport
  (exercise!
   (fn [settings]
     (let [cfg (assoc settings :send! (fn [_] (.interrupt (Thread/currentThread)) nil))
           result (ops/invoke! cfg create)
           interrupted? (Thread/interrupted)]
       (is interrupted?)
       (is (= {:outcome :interrupted} result))))))

(deftest ^{:stratum 2} require-a-bound-snapshot
  (exercise!
   (fn [settings]
     (let [id (random-uuid)
           path (str "/v1/operations/" id)
           view {"operationId" (str id) "eventsUrl" (str path "/events")
                 "operationRevision" 3 "position" 2 "cursor" "next" "cancellable" false
                 "action" "create" "state" "admitted"
                 "requestedAt" "2026-01-01T00:00:00Z" "changedAt" "2026-01-01T00:00:00Z"}
           check (fn [body]
                   (let [send! (fn [{:keys [target headers]}]
                                 (if (= "/v1/capabilities" target)
                                   {:status 200 :body (data offer)}
                                   (do (is (= path target))
                                       (is (= ["Sandbox-Event-Version" "1.0"] (peek headers)))
                                       {:status 200 :body (data body)})))]
                     (ops/invoke! (assoc settings :send! send!) [:status id])))
           recovery {:operation-id id :cursor "next" :position 2}]
       (is (= {:outcome :pending :value view} (check view)))
       (is (= {:outcome :unavailable} (check (assoc view "operationId" (str (random-uuid))))))
       (is (= (assoc recovery :outcome :failed) (check (assoc view "state" "failed"))))
       (is (= (assoc recovery :outcome :uncertain) (check (assoc view "state" "ready"))))))))

(deftest ^{:stratum 2} resume-only-after-the-watermark
  (exercise!
   (fn [settings]
     (let [id (random-uuid)
           path (str "/v1/operations/" id)
           page {"events" [] "nextCursor" "next"}
           check (fn [status body after]
                   (let [send! (fn [{:keys [target]}]
                                 (if (= "/v1/capabilities" target)
                                   {:status 200 :body (data offer)}
                                   (do (is (= (str path "/events?cursor=resume") target))
                                       {:status status :body (data body)})))]
                     (ops/invoke! (assoc settings :send! send!) [:events id "resume" after])))
           expiry {"operationUrl" path "oldestAvailable" 6}
           resync {:outcome :resync :operation-id id}]
       (is (= {:outcome :read :value page} (check 200 page 5)))
       (is (= resync (check 410 expiry 4)))
       (is (= {:outcome :unavailable} (check 410 expiry 5)))
       (is (= {:outcome :unavailable} (check 410 (assoc expiry "operationUrl" "/other") 4)))
       (is (= resync (check 200 (assoc page "events" [{}]) 5)))))))

(deftest ^{:stratum 2} distinguish-refusal-from-lost-delivery
  (doseq [stage [:discover :disappear :delivery :interrupt-read :interrupt-throw]]
    (exercise!
     (fn [settings]
       (let [seen (atom [])
             send! (fn [{:keys [target]}]
                     (swap! seen conj target)
                     (if (or (= stage :discover) (= target "/v1/environments"))
                       (do
                         (when (= stage :interrupt-throw) (.interrupt (Thread/currentThread)))
                         (throw (java.io.IOException. "private")))
                       (do
                         (when (= stage :disappear) (Files/delete (:path settings)))
                         {:status 200 :body (data offer)})))
             cfg (assoc settings :send! send!)
             result (if (= stage :interrupt-read)
                      (with-redefs [client/enrolled-request (fn [& _] (.interrupt (Thread/currentThread)) nil)]
                        (ops/invoke! cfg create))
                      (ops/invoke! cfg create))
             interrupted? (Thread/interrupted)]
         (is (= (boolean (#{:interrupt-throw :interrupt-read} stage)) interrupted?))
         (is (= {:outcome (case stage
                            (:interrupt-read :interrupt-throw) :interrupted
                            :delivery :uncertain
                            :unavailable)} result))
         (is (= (case stage
                  :interrupt-read []
                  (:delivery :interrupt-throw) ["/v1/capabilities" "/v1/environments"]
                  ["/v1/capabilities"]) @seen)))))))

(deftest ^{:stratum 2} diagnose-only-the-installed-profile
  (exercise!
   (fn [settings]
     (let [seen (atom [])
           reply (atom {:status 200 :body (data offer)})
           check! (fn [config cmd]
                    (ops/invoke! (assoc config :send! (fn [req] (swap! seen conj (:target req)) @reply)) cmd))
           doctor! #(check! settings [:doctor])]
       (is (= {:outcome :invalid} (check! settings [:doctor "elsewhere"])))
       (is (= {:outcome :invalid} (check! (dissoc settings :profile) (list :doctor))))
       (is (= {:outcome :configuration} (check! (dissoc settings :profile) [:doctor])))
       (is (empty? @seen))
       (is (= {:outcome :read :value {"apiVersion" "1.0" "sandboxEventVersion" "1.0"
                                      "isolationProfile" "shared-kernel" "operations" ["create" "status" "events"]}}
              (doctor!)))
       (is (= ["/v1/capabilities"] @seen))
       (doseq [changed [(assoc offer "apiVersion" "2.0") (assoc offer "sandboxEventVersions" ["2.0"])
                        (assoc-in offer ["target" "id"] "foreign") (assoc-in offer ["operator" "id"] "other")
                        (assoc-in offer ["tenant" "id"] "another")
                        (assoc offer "isolationProfiles" ["dedicated-kernel"]) (assoc offer "isolationProfiles" [])]]
         (reset! reply {:status 200 :body (data changed)})
         (is (= {:outcome :unavailable} (doctor!))))
       (is (= :read (:outcome (check! settings [:capabilities]))))
       (doseq [[status outcome] [[403 :refused] [401 :unauthenticated] [503 :unavailable]]]
         (reset! reply {:status status :body (data offer)})
         (is (= {:outcome outcome} (doctor!))))
       (is (= (repeat 12 "/v1/capabilities") @seen))))))
