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
(ns ai.miniforge.sandbox.local-session-integration-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-http.action-publication :as publication]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.local-session :as session]
   [ai.miniforge.sandbox-http.session-registry :as registry]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream)
           (java.nio.file Files LinkOption)
           (java.nio.file.attribute FileAttribute PosixFilePermissions)
           (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sample []
  {:schema 1 :operator (str (random-uuid)) :tenant (str (random-uuid)) :caller "operator"
   :target "local" :created-ms 1700000000000 :operator-name "Example" :tenant-name "Example"
   :target-name "Development" :profile :isolation/shared-kernel :limit 8192 :timeout-ms 3000})

(defn- ^{:stratum 0} install! [root config]
  (let [dir (Files/createTempDirectory root "session-" (make-array FileAttribute 0))
        path (.resolve dir "local.edn")]
    (Files/createFile path (into-array FileAttribute
                                       [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
    (spit (.toFile path) (pr-str config))
    dir))

(defn- ^{:stratum 0} read-status [settings signed]
  (let [request (update signed :body #(ByteArrayInputStream. %))]
    (:status (handler/handle (assoc (capabilities/settings settings) :limit 8192) request))))

(defn- ^{:stratum 0} sign [dir id]
  (let [{:keys [owner path]} (installation/read! dir)]
    (client/enrolled-request owner path (Instant/now) 8192 [:status id])))

(defn- ^{:stratum 0} reopen [ports key]
  (assoc ports :custody (signing/file-custody key) :fence (doto (ReentrantLock.) (.lock))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [root fence]
  (let [config (sample)
        a (install! root config)
        b (install! root config)
        now (Instant/now)
        clock (atom now)
        expiry (.plusSeconds now 60)
        live (atom nil)
        calls (atom [])
        ports {:root a :clock #(deref clock) :fence fence :custody (signing/memory-custody)
               :approved (select-keys (installation/read! a) [:owner :target :profile :limit :timeout-ms])
               :current? #(= @live %) :profiles []
               :routes {:status (fn [id _] (swap! calls conj id) {:status 404})}}
        _ (is (nil? (session/issue! ports now)))
        _ (is (nil? (session/issue! (assoc-in ports [:approved :target :id] "other") expiry)))
        one (session/issue! ports expiry)
        other (assoc ports :root b)
        two (session/issue! other expiry)
        id (random-uuid)
        signed (sign a id)
        second-request (sign b id)
        settings (session/installation! ports one)]
    (is (uuid? (:session one)))
    (is (uuid? (:session two)))
    (is (not= (:session one) (:session two)))
    (is (nil? (session/issue! ports expiry)))
    (is (= 401 (read-status settings signed)))
    (reset! live one)
    (is (= 401 (read-status settings second-request)))
    (is (empty? @calls))
    (is (= 404 (read-status settings signed)))
    (is (= [(:session one)] @calls))
    (is (nil? (session/installation! other one)))
    (is (nil? (session/installation! ports (sorted-map "session" (:session one)))))
    (is (nil? (session/installation! (assoc-in ports [:approved :target :id] "foreign") one)))
    (reset! clock (.minusSeconds now 1))
    (is (= 401 (read-status settings signed)))
    (reset! clock now)
    (is (nil? (session/installation! ports (assoc one :session (:session two)))))
    (is (nil? (session/installation! ports (assoc one :expires-at (.plusSeconds expiry 1)))))
    (is (nil? (session/installation! (assoc ports :custody (signing/memory-custody)) one)))
    (reset! live two)
    (is (= 401 (read-status settings signed)))
    (is (= 404 (read-status (session/installation! other two) second-request)))
    (reset! live one)
    (.unlock fence)
    (try
      (is (nil? (session/installation! ports one)))
      (is (= 401 (read-status settings signed)))
      (finally (.lock fence)))
    (reset! clock expiry)
    (is (= 401 (read-status settings signed)))
    (reset! clock now)
    (spit (.toFile (.resolve a "operator.key")) (slurp (.toFile (.resolve b "operator.key"))))
    (is (nil? (session/installation! ports one)))
    (is (= 401 (read-status settings second-request)))
    (is (= [(:session one) (:session two)] @calls))))

(defn- ^{:stratum 1} restart! [root]
  (let [target (random-uuid)
        dir (install! root (assoc (sample) :target (str target)))
        key (.toFile (.resolve root "keys/service.key"))
        db (w/storage root "registry")
        installed (installation/read! dir)
        ports {:root dir :approved (dissoc installed :endpoint :path :pins) :clock #(Instant/now)
               :registry (select-keys db [:directory :expected]) :registration (random-uuid)
               :current? (constantly true) :profiles [] :routes {:status (fn [_ _] {:status 404})}}
        before (reopen ports key)
        expiry (.plusSeconds (Instant/now) 120)
        id (try
             (is (nil? (registry/installation! before)))
             (registry/start! before expiry)
             (finally (.unlock (:fence before))))
        after (reopen ports key)
        signed (sign dir (random-uuid))]
    (try
      (is (uuid? id))
      (is (= expiry (registry/session-until! after id)))
      (is (nil? (registry/session-until! after (random-uuid))))
      (doseq [bad [(assoc after :clock (constantly expiry)) (assoc after :current? (constantly :unknown))
                   (assoc after :fence (ReentrantLock.)) (assoc after :registration (random-uuid))]]
        (is (nil? (registry/session-until! bad id))))
      (is (nil? (registry/start! after expiry)))
      (is (nil? (registry/installation! (assoc after :registration (random-uuid)))))
      (is (nil? (registry/installation! (assoc-in after [:registry :expected] (:expected (w/storage root "wrong"))))))
      (is (nil? (registry/withdraw! after (random-uuid))))
      (is (nil? (registry/installation! (assoc after :custody (signing/memory-custody)))))
      (is (nil? (registry/installation! (assoc after :fence (ReentrantLock.)))))
      (let [active (registry/installation! after)
            op (random-uuid)
            oid (str (random-uuid))
            result {:operation op :source oid :target oid :action :sandbox/reset
                    :digest (apply str (repeat 64 "b")) :revision 1 :mapping-revision 1 :status :passed
                    :evidence (random-uuid) :request (random-uuid) :attempt (random-uuid) :verifier (random-uuid)}
            owner (:owner active)
            publish! #(publication/publish! % id owner target result)]
        (is (nil? (publication/publish! after (random-uuid) owner target result)))
        (is (nil? (publication/publish! after id owner (random-uuid) result)))
        (is (nil? (publication/publish! after id (assoc owner :identity/caller "other") target result)))
        (is (nil? (publish! (assoc after :current? (constantly false)))))
        (is (nil? (publish! (assoc after :fence (ReentrantLock.)))))
        (is (true? (publish! after)))
        (is (true? (publish! after)))
        (is (= 404 (read-status active signed)))
        (is (= 401 (read-status (registry/installation! (assoc after :current? (constantly false))) signed)))
        (is (true? (registry/withdraw! after id)))
        (is (nil? (registry/session-until! after id)))
        (is (nil? (publish! after)))
        (is (= 401 (read-status active signed))))
      (finally (.unlock (:fence after))))
    (let [again (reopen ports key)]
      (try
        (is (nil? (registry/installation! again)))
        (is (true? (registry/withdraw! again id)))
        (is (nil? (registry/start! again expiry)))
        (finally (.unlock (:fence again)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} same-operator-separate-sessions
  (let [dir (.toRealPath (Files/createTempDirectory "sessions-" (make-array FileAttribute 0)) (make-array LinkOption 0))
        fence (ReentrantLock.)]
    (.lock fence)
    (try
      (exercise! dir fence)
      (restart! dir)
      (finally
        (.unlock fence)
        (doseq [file (reverse (file-seq (.toFile dir)))] (Files/deleteIfExists (.toPath file)))))))

(comment (same-operator-separate-sessions))
