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
(ns ai.miniforge.sandbox.catalog-integration-test
  (:require
   [ai.miniforge.sandbox-client.interface.operations :as operations]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.catalog :as catalog]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} operator []
  {:identity/caller "operator" :identity/principal fx/principal
   :identity/tenant {:tenant/id fx/tenant :tenant/kind :operator :tenant/display-name "Example" :tenant/created-at #inst "2026"}})

(defn- ^{:stratum 0} item [tenant]
  (let [project (random-uuid)]
    {:tenant tenant :definition (random-uuid) :dataset (random-uuid) :project project
     :summary {"id" "example/orders" "version" "1.0.0" "project" {"id" (str project) "name" "Demo"}
               "isolation" "shared-kernel" "lifetimeSeconds" 1800
               "data" {"kind" "synthetic" "profile" "example/overdue-order" "seed" 42}}}))

(defn- ^{:stratum 0} exchange! [settings request]
  (let [raw (update request :body #(ByteArrayInputStream. %))
        reply (handler/handle (assoc settings :limit 8192 :response-limit 8192) raw)]
    (select-keys reply [:status :body])))

(defn- ^{:stratum 0} settings [owner path routes]
  (capabilities/settings {:owner owner :path path :target {:id "local" :name "Test"}
                          :profiles [:isolation/shared-kernel] :current? (partial = owner) :routes routes}))

(defn- ^{:stratum 0} supplied [fallback client raw]
  (let [send! (fn [req]
                (if (= "/v1/definitions" (:target req))
                  {:status 200 :body (.getBytes ^String raw "UTF-8")}
                  (fallback req)))]
    (operations/invoke! (assoc client :send! send!) [:catalog])))

(deftest ^{:stratum 0} refuse-crossed-route-before-inventory
  (let [calls (atom [])
        route! (partial catalog/list! (fn [tenant] (swap! calls conj tenant) []) (constantly :allow))
        caller {:tenant fx/tenant :principal fx/actor :caller "operator"}
        valid (assoc caller :read {:path "/v1/definitions"})]
    (doseq [wrong [caller (assoc caller :mutation {:path "/v1/environments"})
                   (assoc valid :mutation {:path "/v1/environments"})
                   (assoc-in valid [:read :version] "2.0")
                   (assoc-in valid [:read :path] "/v1/environments")]]
      (is (= {:status 400} (route! wrong))))
    (is (empty? @calls))
    (is (= 200 (:status (route! valid))))
    (is (= [fx/tenant] @calls))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [path]
  (let [owner (operator)
        visible (item fx/tenant)
        hidden (item fx/tenant)
        scope (atom :deny)
        entries (atom [visible hidden])
        allow? (fn [command record]
                 (is (= fx/actor (:principal command)))
                 (is (= fx/tenant (:tenant command)))
                 (if (= (:definition record) (:definition visible)) @scope :deny))
        route! (partial catalog/list! (fn [_] @entries) allow?)
        cfg (settings owner path {:catalog route!})
        client {:pins {:target "local" :tenant (str fx/tenant) :operator (str fx/actor)}
                :limit 8192 :profile :isolation/shared-kernel :enrollment owner :path path}
        run! #(operations/invoke! (assoc client :send! (partial exchange! cfg)) [:catalog])
        summary (:summary visible)]
    (is (= {:outcome :read :value {"definitions" []}} (run!)))
    (reset! scope :allow)
    (is (= {:outcome :read :value {"definitions" [summary]}} (run!)))
    (let [extended (-> summary (assoc "id" "example/orders+returns")
                       (assoc-in ["data" "profile"] "example/overdue+returns"))]
      (reset! entries [(assoc visible :summary extended)])
      (is (= {:outcome :read :value {"definitions" [extended]}} (run!))))
    (doseq [id ["example/.." "a/./b" "example/." "a/../b" "example/a:b" "example/a b" "example/a\\b"]]
      (reset! entries [(assoc-in visible [:summary "id"] id)])
      (is (= {:outcome :unavailable} (run!))))
    (reset! entries [visible (assoc-in hidden [:summary "unexpected"] "must stay hidden")])
    (is (= {:outcome :read :value {"definitions" [summary]}} (run!)))
    (reset! scope nil)
    (is (= {:outcome :unavailable} (run!)))
    (reset! scope :deny)
    (is (= {:outcome :read :value {"definitions" []}} (run!)))
    (reset! scope :allow)
    (doseq [bad [nil [visible visible] [(assoc visible :tenant (random-uuid))]
                 [(assoc visible :project (random-uuid))] [(assoc-in visible [:summary "secret"] "private")]]]
      (reset! entries bad)
      (is (= {:outcome :unavailable} (run!))))
    (let [all (mapv (fn [_] (item fx/tenant)) (range 33))
          allowed (partial catalog/list! (constantly all) (constantly :allow))
          oversized (settings owner path {:catalog allowed})]
      (is (= {:outcome :unavailable}
             (operations/invoke! (assoc client :send! (partial exchange! oversized)) [:catalog]))))
    (doseq [bad [(assoc summary "endpoint" "file") (assoc summary "id" "../invalid")
                 (assoc summary "isolation" "unknown") (assoc-in summary ["data" "proof"] "private")
                 (assoc summary "lifetimeSeconds" -1)]]
      (is (= {:outcome :unavailable} (supplied (partial exchange! cfg) client (json/generate-string {"definitions" [bad]})))))
    (doseq [bad ["{}" "{\"definitions\":[],\"definitions\":[]}" "{\"definitions\":[]}{}"]]
      (is (= {:outcome :unavailable} (supplied (partial exchange! cfg) client bad))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-catalog
  (let [dir (.toRealPath (Files/createTempDirectory "cat-" (make-array FileAttribute 0)) (make-array LinkOption 0))
        path (.resolve dir "operator.key")]
    (try
      (Files/createFile path (into-array FileAttribute
                                         [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
      (spit (.toFile path) (apply str (repeat 64 "a")))
      (exercise! path)
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

(comment (test-catalog))
