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
(ns ai.miniforge.sandbox.plan-client-integration-test
  (:require
   [ai.miniforge.sandbox-client.interface.operations :as ops]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files LinkOption) (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} selected
  {"project" "local" "definition" "example/orders" "definitionVersion" "1.0.0"})

(def ^{:stratum 0} offer
  {"apiVersion" "1.0" "sandboxEventVersions" ["1.0"]
   "target" {"id" "test" "mode" "local" "name" "Machine"}
   "tenant" {"id" (str fx/tenant) "name" "Example"}
   "operator" {"id" (str fx/actor) "name" "Owner"}
   "operations" ["plan"] "isolationProfiles" ["shared-kernel" "dedicated-kernel"]})

(def ^{:stratum 0} view
  {"planRef" "orders" "planDigest" fx/digest "sourceRevision" "sample-v1" "access" "private"
   "project" {"id" "local" "name" "Examples"} "definition" "example/orders" "definitionVersion" "1.0.0"
   "services" [{"name" "db" "artifact" "example/db"} {"name" "api" "artifact" "example/api"}]
   "limits" {"cpuMillicores" 1000 "memoryMib" 2048 "storageMib" 4096}
   "lifetimeSeconds" 1800 "preview" false "egress" "none" "cost" {"status" "unknown"}
   "isolation" {"requested" "shared-kernel" "available" true}
   "data" {"kind" "synthetic" "seed" 4281 "profile" "example/orders"
           "schemaVersion" "1" "generatorVersion" "1.0.0" "clock" "2026-01-01T00:00:00Z"}})

(defn- ^{:stratum 0} data [value]
  (.getBytes ^String (json/generate-string value) "UTF-8"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [path]
  (let [owner {:identity/principal fx/principal :identity/tenant {:tenant/id fx/tenant :tenant/kind :operator
                                                                  :tenant/display-name "Example" :tenant/created-at #inst "2026"}
               :identity/caller "operator"}
        config {:pins {:target "test" :tenant (str fx/tenant) :operator (str fx/actor)}
                :limit 8192 :profile :isolation/shared-kernel :path path :enrollment owner}
        sent (atom [])
        run! (fn [status body]
               (let [request (data {"version" "1.0" "arguments" selected})
                     send! (fn [{:keys [target] :as transmitted}]
                             (swap! sent conj target)
                             (if (= target "/v1/capabilities")
                               (do (aset-byte request 0 (byte 0)) {:status 200 :body (data offer)})
                               (do (is (= (seq (data {"version" "1.0" "arguments" selected}))
                                          (seq (:body transmitted))))
                                   {:status status :body body})))]
                 (ops/invoke! (assoc config :send! send!) [:plan "review" request])))]
    (is (= {:outcome :read :value view} (run! 200 (data view))))
    (is (= ["/v1/capabilities" "/v1/plans"] @sent))
    (doseq [value [(assoc view "data" {"kind" "empty"})
                   (assoc view "data" {"kind" "static" "schemaVersion" "1" "fixture" "example/s" "sha256" fx/digest})]]
      (is (= {:outcome :read :value value} (run! 200 (data value)))))
    (doseq [bad [(assoc view "definition" "example/other") (assoc view "definitionVersion" "2")
                 (assoc-in view ["project" "id"] "other") (assoc view "access" "public")
                 (assoc-in view ["isolation" "requested"] "dedicated-kernel")
                 (assoc-in view ["isolation" "available"] false) (assoc view "planDigest" "short")
                 (assoc-in view ["data" "clock"] "yesterday") (assoc-in view ["data" "credential"] "secret")
                 (assoc-in view ["limits" "memoryMib"] 1.5) (assoc-in view ["services" 1 "name"] "db")
                 (assoc-in view ["services" 1 "artifact"] "unqualified") (assoc view "private" "secret")]]
      (is (= {:outcome :uncertain} (run! 200 (data bad)))))
    (is (= {:outcome :uncertain} (run! 200 (.getBytes (str (json/generate-string view) "{}") "UTF-8"))))
    (is (= {:outcome :uncertain} (run! 200 (byte-array 8193))))
    (reset! sent [])
    (is (= {:outcome :uncertain} (run! 503 (data {}))))
    (is (= ["/v1/capabilities" "/v1/plans"] @sent))
    (is (= {:outcome :failed} (run! 422 (data {}))))
    (doseq [missing [(assoc offer "operations" []) (assoc offer "isolationProfiles" [])]]
      (reset! sent [])
      (let [send! (fn [req]
                    (swap! sent conj (:target req))
                    {:status 200 :body (data missing)})
            command [:plan "review" (data {"version" "1.0" "arguments" selected})]]
        (is (= {:outcome :unavailable} (ops/invoke! (assoc config :profile nil :send! send!) command)))
        (is (= ["/v1/capabilities"] @sent))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} review-exact-plan
  (let [dir (.toRealPath (Files/createTempDirectory "plan-" (make-array FileAttribute 0)) (make-array LinkOption 0))
        path (.resolve dir "operator.key")]
    (try
      (Files/createFile path (into-array FileAttribute
                                         [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
      (spit (.toFile path) (apply str (repeat 64 "a")))
      (exercise! path)
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

(comment (review-exact-plan))
