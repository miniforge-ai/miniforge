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
(ns ai.miniforge.sandbox-http.capabilities-test
  (:require
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.local-test :as views]
   [ai.miniforge.sandbox-http.operator-test :as fixture]
   [ai.miniforge.sandbox-lifecycle.interface.discovery :as discovery]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pins
  {:target "installation" :operator (str (get-in fixture/owner [:identity/principal :principal/id]))
   :tenant (str (get-in fixture/owner [:identity/tenant :tenant/id]))})

(defn- ^{:stratum 0} exchange! [cfg key raw]
  (let [settings (capabilities/settings cfg)
        request (update (fixture/sign key raw) :body #(ByteArrayInputStream. %))]
    (handler/handle (assoc settings :limit 4096) request)))

(defn- ^{:stratum 0} exercise! [check!]
  (let [dir (Files/createTempDirectory "local-" (fixture/permissions "rwx------"))
        path (.resolve dir "credential")
        key (apply str (repeat 64 "a"))
        calls (atom [])
        route! (fn [cmd] (swap! calls conj cmd) {:status 202 :operation-id (random-uuid)})
        cfg {:owner fixture/owner :path path :target {:id "installation" :name "Test"}
             :current? #(= fixture/owner %) :profiles [:isolation/shared-kernel]
             :routes {:create route! :events route! :status route!}}]
    (try
      (Files/createFile path (fixture/permissions "rw-------"))
      (spit (.toFile path) key)
      (check! cfg key calls)
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} discover-and-dispatch-under-the-same-configuration
  (exercise!
   (fn [cfg key calls]
     (let [read-offer (views/get-view "/v1/capabilities")
           {:keys [body status]} (exchange! cfg key read-offer)
           select #(discovery/negotiate pins %1 %2 4096 body)]
       (is (= 200 status))
       (is (= ["create" "events" "status"] (get (select :create :isolation/shared-kernel) "operations")))
       (is (nil? (select :create :isolation/dedicated-kernel)))
       (is (nil? (select :destroy nil)))
       (is (= 401 (:status (exchange! cfg (apply str (repeat 64 "c")) read-offer))))
       (is (empty? @calls))
       (is (= 202 (:status (exchange! cfg key (views/create-view)))))
       (is (= [(fixture/enrolled-view (views/create-view))] @calls))))))

(deftest ^{:stratum 1} withdrawn-or-unsupported
  (exercise!
   (fn [cfg key calls]
     (let [read-only (assoc (update cfg :routes dissoc :create) :profiles [])
           response (exchange! read-only key (views/get-view "/v1/capabilities"))
           valid? (atom true)
           live (assoc cfg :current? (fn [_] @valid?))
           perform! (:perform! (capabilities/settings live))]
       (is (= 200 (:status response)))
       (is (nil? (discovery/negotiate pins :create nil 4096 (:body response))))
       (is (= 404 (:status (exchange! read-only key (views/create-view)))))
       (is (fn? perform!))
       (reset! valid? false)
       (when perform!
         (doseq [raw [(views/create-view) (views/get-view "/v1/capabilities")]]
           (is (= {:status 401} (perform! (fixture/enrolled-view raw))))))
       (is (empty? @calls))))))

(deftest ^{:stratum 1} refuse-inconsistent-deployments
  (exercise!
   (fn [cfg _ calls]
     (doseq [bad [(assoc cfg :profiles [])
                  (assoc cfg :profiles [:shared-kernel])
                  (assoc cfg :profiles [:isolation/shared-kernel :isolation/shared-kernel])
                  (assoc-in cfg [:owner :identity/principal :principal/tenant-id] (random-uuid))
                  (assoc-in cfg [:owner :identity/tenant :tenant/display-name] "private\ntext")
                  (assoc-in cfg [:target :id] "https://elsewhere")
                  (update cfg :routes dissoc :status)
                  (update cfg :routes dissoc :events)
                  (assoc-in cfg [:routes :destroy] identity)
                  (assoc-in cfg [:routes :create] nil)
                  (dissoc cfg :current?)]]
       (is (nil? (capabilities/settings bad))))
     (is (empty? @calls)))))

(deftest ^{:stratum 1} keep-reads-separate
  (exercise!
   (fn [cfg _ calls]
     (let [path (str "/v1/operations/" (random-uuid))
           routes {:status (constantly :snapshot) :events (constantly :page)}
           active (assoc cfg :routes routes :profiles [])
           run! (:perform! (capabilities/settings active))
           cmd (fixture/enrolled-view (views/get-view path))]
       (is (= :snapshot (run! cmd)))
       (is (= :page (run! (assoc-in cmd [:read :path] (str path "/events")))))
       (is (= {:status 401} (run! (assoc cmd :principal (random-uuid)))))
       (is (= {:status 401} (run! (assoc cmd :tenant (random-uuid)))))
       (is (= {:status 401} (run! (assoc cmd :caller "other"))))
       (is (= {:status 400} (run! (assoc cmd :mutation {:path "/v1/environments"}))))
       (is (= {:status 404} (run! (assoc-in cmd [:read :path] "/v1/jobs"))))
       (is (empty? @calls))))))
