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
   [ai.miniforge.sandbox-http.local-service :as service]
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

(defn- ^{:stratum 1} busy-drain! [{:keys [^ReentrantLock fence registration] :as ports}]
  (let [ready (promise)
        entered (promise)
        finish (promise)
        checks (atom 0)
        clear {:registration registration :workers 0 :leases 0 :pending 0 :reconciled? true :durable? true}
        settings {:poll-ms 10 :shutdown-ms 3000 :backlog 4 :ready! #(do (deliver ready true) true)}
        {:keys [serve! drain! drained? run-worker!]} (service/control ports settings #(do (swap! checks inc) clear))
        forbidden! #(is false "unexpected worker")
        job (fn []
              (deliver entered (not (.isHeldByCurrentThread fence)))
              (deref finish 10000 :timeout))
        _ (is (nil? (run-worker! forbidden!)))
        listener (future (serve!))]
    (try
      (is (true? (deref ready 5000 false)))
      (is (nil? (under! fence #(run-worker! forbidden!))))
      (is (thrown? java.io.IOException (run-worker! #(throw (java.io.IOException.)))))
      (let [worker (future (run-worker! job))]
        (is (true? (deref entered 5000 false)))
        (is (true? (under! fence drain!)))
        (is (= :stopped (deref listener 5000 nil)))
        (is (nil? (run-worker! forbidden!)))
        (is (not (under! fence drained?)))
        (is (zero? @checks))
        (deliver finish :complete)
        (is (= :complete (deref worker 5000 nil)))
        (is (true? (under! fence drained?))))
      (finally
        (deliver finish :complete)
        (under! fence drain!)
        (is (= :stopped (deref listener 5000 nil)))))))

(defn- ^{:stratum 1} supervise! [{:keys [fence registration] :as ports} installed]
  (let [started (promise)
        clear {:registration registration :workers 0 :leases 0 :pending 0 :reconciled? true :durable? true}
        inventory (atom nil)
        observed (atom 0)
        evidence! (fn [] (swap! observed inc) (@inventory))
        settings {:poll-ms 10 :shutdown-ms 3000 :backlog 4 :ready! #(do (deliver started true) true)}
        {:keys [serve! admitting? drain! drained?]} (service/control ports settings evidence!)
        check! #(under! fence drained?)]
    (is (nil? (under! fence serve!)))
    (is (not (check!)))
    (is (not (under! fence admitting?)))
    (let [running (future (serve!))]
      (try
        (is (true? (deref started 5000 false)))
        (is (nil? (serve!)))
        (is (true? (under! fence admitting?)))
        (is (not (admitting?)))
        (is (not (drain!)))
        (is (= 404 (request! installed)))
        (is (not (check!)))
        (finally
          (under! fence
                  (fn []
                    (is (true? (drain!)))
                    (is (not (admitting?)))))
          (is (= :stopped (deref running 5000 nil))))))
    (is (zero? @observed))
    (is (not (.exists (.toFile (:endpoint installed)))))
    (is (nil? (serve!)))
    (is (not (drained?)))
    (doseq [bad [nil true {} (sorted-map) (assoc clear :foreign 0) (assoc clear :registration (random-uuid))
                 (assoc clear :workers 1) (assoc clear :leases 1) (assoc clear :pending 1)
                 (assoc clear :reconciled? false) (dissoc clear :durable?)]]
      (reset! inventory (constantly bad))
      (is (not (check!))))
    (reset! inventory #(throw (java.io.IOException.)))
    (is (not (check!)))
    (reset! inventory #(throw (InterruptedException.)))
    (let [answer (check!)
          interrupted? (Thread/interrupted)]
      (is (not answer))
      (is interrupted?))
    (reset! inventory #(throw (AssertionError.)))
    (is (thrown? AssertionError (check!)))
    (reset! inventory (constantly clear))
    (is (true? (check!)))
    (reset! inventory (constantly (assoc clear :pending 1)))
    (is (not (check!)))))

(defn- ^{:stratum 1} stop-at-readiness! [{:keys [fence] :as ports} installed]
  (let [stop (promise)
        calls (atom 0)
        settings {:poll-ms 10 :shutdown-ms 3000 :backlog 4
                  :ready! (fn [] (swap! calls inc) (is (true? (@stop))) true)}
        {:keys [serve! drain! admitting? drained?]} (service/control ports settings #(is false "unexpected observation"))]
    (deliver stop drain!)
    (is (nil? (serve!)))
    (is (= 1 @calls))
    (is (not (under! fence admitting?)))
    (is (not (under! fence drained?)))
    (is (not (.exists (.toFile (:endpoint installed)))))))

(defn- ^{:stratum 1} refuse-service! [{:keys [fence] :as ports}]
  (let [settings {:poll-ms 10 :shutdown-ms 3000 :backlog 4 :ready! #(is false "unexpected readiness")}
        {:keys [serve! drain! drained?]} (service/control ports settings #(is false "unexpected observation"))
        early (service/control ports settings (constantly nil))]
    (is (nil? (service/control ports settings nil)))
    (is (true? (under! fence (:drain! early))))
    (is (nil? ((:serve! early))))
    (is (nil? (serve!)))
    (is (not (under! fence drain!)))
    (is (not (under! fence drained?)))))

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
            _ (do (refuse! ports installed) (refuse-service! ports))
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
        (stop-at-readiness! ports installed)
        (busy-drain! ports)
        (supervise! ports installed)
        (under! fence #(refuse! ports installed))
        (listen! ports installed
                 (fn []
                   (is (= 404 (request! installed)))
                   (is (true? (under! fence #(registry/withdraw! ports id))))
                   (is (not= 404 (request! installed)))))
        (is (= [id id id id] @calls))
        (refuse! ports installed))
      (finally
        (doseq [file (reverse (file-seq (.toFile root)))] (Files/deleteIfExists (.toPath file)))))))

(comment (registered-restart))
