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
(ns ai.miniforge.sandbox.host-integration-test
  (:require
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [ai.miniforge.sandbox-http.host :as host]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [clojure.test :refer [deftest is]])
  (:import
   (java.net UnixDomainSocketAddress)
   (java.nio.channels SocketChannel)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} call! [path secret]
  (let [request (client/request {:caller "operator" :principal fx/actor} secret (Instant/now) 4096 [:capabilities])]
    (:status (socket/exchange! path 5000 4096 request))))

(defn- ^{:stratum 0} refuse! [{:keys [endpoint] :as config}]
  (doseq [invalid [(assoc config :timeout-ms 0) (assoc config :response-limit 0)
                   (dissoc config :backlog) (assoc config :backlog 0)
                   (assoc config :poll-ms 0) (assoc config :shutdown-ms -1)
                   (assoc config :fence nil) (assoc config :installation! (constantly nil))
                   (assoc config :state! (constantly :drain)) (assoc config :state! (constantly nil))]]
    (is (nil? (host/serve! (assoc invalid :ready! (fn [] (is false "invalid startup")))))))
  (is (nil? (host/serve! (assoc config :ready! (constantly false)))))
  (is (not (.exists (.toFile endpoint)))))

(defn- ^{:stratum 0} sessions! [path secret current target send!]
  (with-open [_silent (SocketChannel/open (UnixDomainSocketAddress/of path))]
    (is (= 200 (send! path secret))))
  (is (= 401 (send! path (apply str (repeat 64 "b")))))
  (reset! current false)
  (is (= 401 (send! path secret)))
  (reset! current true)
  (reset! target "swapped")
  (is (not= 200 (send! path secret)))
  (reset! target "local")
  (is (= 200 (send! path secret))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [path key secret]
  (let [active (atom true)
        target (atom "local")
        state (atom :serve)
        started (promise)
        owner {:identity/caller "operator" :identity/principal fx/principal
               :identity/tenant {:tenant/id fx/tenant :tenant/kind :operator :tenant/display-name "Example" :tenant/created-at #inst "2026"}}
        fence (ReentrantLock.)
        settings (fn []
                   (is (.isHeldByCurrentThread fence))
                   {:owner owner :path key :target {:id @target :name "Example"}
                    :routes {} :profiles [] :current? (fn [who] (and (= owner who) @active))})
        config {:endpoint path :fence fence :installation! settings :ready! (fn [] (deliver started true) true)
                :state! #(deref state) :backlog 4 :poll-ms 50 :shutdown-ms 5000
                :timeout-ms 500 :request-limit 4096 :response-limit 4096}]
    (refuse! config)
    (reset! active false)
    (is (nil? (host/serve! (assoc config :ready! (fn [] (is false "revoked owner"))))))
    (reset! active true)
    (is (thrown? AssertionError (host/serve! (assoc config :ready! (fn [] (throw (AssertionError. "startup")))))))
    (is (not (.exists (.toFile path))))
    (let [service (future (host/serve! config))]
      (try
        (let [ready (deref started 5000 :timeout)]
          (is (true? ready))
          (when (true? ready) (sessions! path secret active target call!)))
        (finally
          (reset! state :drain)
          (is (true? (deref service 5000 :timeout)))))
      (is (not (.isLocked fence)))
      (is (not (.exists (.toFile path)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-private-service-lifetime
  (let [dir (.toRealPath (Files/createTempDirectory "s" (make-array FileAttribute 0)) (make-array LinkOption 0))
        path (.resolve dir "s")
        key (.resolve dir "key")
        secret (apply str (repeat 8 "a11ce224"))]
    (try
      (Files/createFile key (into-array FileAttribute
                                        [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
      (spit (.toFile key) secret)
      (exercise! path key secret)
      (finally
        (doseq [file [key path dir]] (Files/deleteIfExists file))))))

(comment (test-private-service-lifetime))
