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
   [ai.miniforge.sandbox-client.enrollment-test :refer [enrollment]]
   [ai.miniforge.sandbox-client.interface.operations :as ops]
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

(deftest ^{:stratum 2} interruption-after-transport
  (exercise!
   (fn [settings]
     (let [cfg (assoc settings :send! (fn [_] (.interrupt (Thread/currentThread)) nil))
           result (ops/invoke! cfg create)
           interrupted? (Thread/interrupted)]
       (is interrupted?)
       (is (= {:outcome :interrupted} result))))))
