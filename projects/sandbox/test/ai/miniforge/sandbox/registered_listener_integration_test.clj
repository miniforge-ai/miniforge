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
(ns ai.miniforge.sandbox.registered-listener-integration-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-cli.main :as cli]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [ai.miniforge.sandbox-http.registered-listener :as listener]
   [ai.miniforge.sandbox-http.session-registry :as registry]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} configure! [dir]
  (let [path (.resolve dir "local.edn")
        settings {:schema 1 :operator (str (random-uuid)) :tenant (str (random-uuid)) :caller "operator"
                  :target "local" :created-ms 1700000000000 :operator-name "Example" :tenant-name "Example"
                  :target-name "Development" :profile :isolation/shared-kernel :limit 8192 :timeout-ms 3000}]
    (Files/createFile path (into-array FileAttribute
                                       [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
    (spit (.toFile path) (pr-str settings))
    (installation/read! dir)))

(defn- ^{:stratum 0} under! [^ReentrantLock fence f]
  (.lock fence)
  (try (f) (finally (.unlock fence))))

(defn- ^{:stratum 0} request! [{:keys [endpoint owner path]}]
  (let [request (client/enrolled-request owner path (Instant/now) 8192 [:status (random-uuid)])]
    (:status (socket/exchange! endpoint 5000 8192 request))))

(defn- ^{:stratum 0} refuse! [ports installed]
  (let [controls {:state! (constantly :serve) :ready! #(is false "unexpected readiness")
                  :poll-ms 10 :shutdown-ms 3000 :backlog 4}]
    (is (nil? (listener/serve! ports controls)))
    (is (not (.exists (.toFile (:endpoint installed)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} listen! [{:keys [fence] :as ports} installed check!]
  (let [started (promise)
        state (atom :serve)
        controls {:installation! #(throw (AssertionError. "alternate installation"))
                  :endpoint nil :limit 1 :request-limit 0 :fence (ReentrantLock.)
                  :ready! #(do (deliver started true) true) :state! #(deref state)
                  :poll-ms 10 :shutdown-ms 3000 :backlog 4}
        service (future (listener/serve! ports controls))]
    (try
      (let [ready (deref started 5000 nil)]
        (is (true? ready))
        (when ready (check!)))
      (finally
        (under! fence #(reset! state :drain))
        (is (true? (deref service 5000 nil)))))
    (is (not (.exists (.toFile (:endpoint installed)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} registered-restart
  (let [root (.toRealPath (Files/createTempDirectory "s" (make-array FileAttribute 0)) (make-array LinkOption 0))
        fence (ReentrantLock.)
        calls (atom [])]
    (try
      (let [installed (configure! root)
            db (w/storage root "registry")
            ports {:fence fence :root root :approved (dissoc installed :endpoint :path :pins)
                   :clock #(Instant/now) :registration (random-uuid) :custody (signing/memory-custody)
                   :registry (select-keys db [:directory :expected]) :profiles [:isolation/shared-kernel]
                   :routes (zipmap [:status :events] (repeat (fn [sid _] (swap! calls conj sid) {:status 404})))
                   :current? (fn [_] (.isHeldByCurrentThread fence))}
            _ (refuse! ports installed)
            id (under! fence #(registry/start! ports (.plusSeconds (Instant/now) 120)))]
        (is (uuid? id))
        (doseq [bad [(assoc ports :registration (random-uuid))
                     (assoc ports :profiles [:isolation/dedicated-kernel])
                     (assoc ports :current? (constantly false))
                     (assoc-in ports [:approved :limit] 16384)]]
          (refuse! bad installed))
        (listen! (assoc ports :profiles []) installed
                 (fn []
                   (let [run! (fn [args] (:exit (cli/execute! root args (ByteArrayInputStream. (byte-array 0)))))
                         op (str (random-uuid))]
                     (is (zero? (run! ["capabilities"])))
                     (is (= 5 (run! ["status" op])))
                     (is (= 5 (run! ["events" op]))))))
        (under! fence #(refuse! ports installed))
        (listen! ports installed
                 (fn []
                   (is (= 404 (request! installed)))
                   (is (true? (under! fence #(registry/withdraw! ports id))))
                   (is (not= 404 (request! installed)))))
        (is (= [id id id] @calls))
        (refuse! ports installed))
      (finally
        (doseq [file (reverse (file-seq (.toFile root)))] (Files/deleteIfExists (.toPath file)))))))

(comment (registered-restart))
