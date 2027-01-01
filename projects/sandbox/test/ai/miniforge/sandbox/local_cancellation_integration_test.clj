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
(ns ai.miniforge.sandbox.local-cancellation-integration-test
  (:require
   [ai.miniforge.sandbox-client.interface.operations :as client]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.local-routes :as routes]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancellation]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream File)
           (java.nio.file Files)
           (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} paired [owner path service session]
  (let [bound (routes/bind service #{:cancel :status :events})
        installed {:owner owner :path path :target {:id "local" :name "Local"} :current? (partial = owner)
                   :profiles []
                   :routes (update-vals bound #(partial % session))}
        server (assoc (capabilities/settings installed) :limit 8192)
        send! (fn [req]
                (let [result (handler/handle server (update req :body #(ByteArrayInputStream. %)))]
                  (select-keys result [:status :body])))]
    {:path path :enrollment owner :limit 8192 :profile :isolation/shared-kernel :send! send!
     :pins {:target "local" :tenant (str fx/tenant) :operator (str fx/actor)}}))

(defn- ^{:stratum 0} cancel [id key revision]
  [:cancel id key (.getBytes ^String (json/generate-string {"version" "1.0" "arguments" {"operationRevision" revision}}) "UTF-8")])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [{:keys [ports target fence] :as config} id _]
  (let [owner {:identity/caller "operator" :identity/principal fx/principal
               :identity/tenant {:tenant/id fx/tenant :tenant/kind :operator
                                 :tenant/display-name "Example" :tenant/created-at #inst "2026"}}
        context (assoc-in fx/context [:snapshot :tenant] fx/tenant)
        project (get-in context [:targets :project :id])
        visible (atom false)
        allowed (atom false)
        revision (atom 1)
        can-read? (fn [op record]
                    (if (and @visible (or (= id op) (and (= id (:target record)) (= op (:operation record)))))
                      :allow :deny))
        live {:target target :context context :policy-project (:project (:targets context)) :allow? (constantly true)
              :cancellations {:read! can-read?
                              :control! (fn [_ _]
                                          (if @allowed {:decision (random-uuid) :project project :policy-revision @revision} :deny))}}
        service (assoc config :owner owner :clock (:clock ports) :epoch "private" :policy-revision 1
                       :resolve! (constantly live) :db ports)
        path (Files/createFile (.toPath (File. (.getParentFile (File. (:directory ports))) "operator.key"))
                               (into-array FileAttribute
                                           [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
        settings (paired owner path service (:session context))
        request (cancel id "stop" 1)
        ask! #(client/invoke! settings %)
        send! (:send! settings)
        lost (assoc settings :send! (fn [req] (let [reply (send! req)] (when-not (= "POST" (:method req)) reply))))]
    (spit (.toFile path) (apply str (repeat 64 "b")))
    (.lock fence)
    (try
      (is (= {:outcome :missing} (ask! request)))
      (reset! visible true)
      (is (= {:outcome :refused} (ask! request)))
      (reset! allowed true)
      (is (= {:outcome :conflict} (ask! (cancel id "stale" 2))))
      (is (= {:outcome :missing} (ask! (cancel (random-uuid) "foreign" 1))))
      (is (= {:outcome :invalid} (ask! (cancel (str id) "bad-id" 1))))
      (is (= {:outcome :invalid} (ask! (cancel id "bad-key!" 1))))
      (reset! revision 2)
      (is (= {:outcome :uncertain} (ask! (cancel id "new-policy" 1))))
      (reset! revision 1)
      (is (= :clear (cancellation/state! service id)))
      (is (= {:outcome :uncertain} (client/invoke! lost request)))
      (is (= :requested (cancellation/state! service id)))
      (reset! allowed false)
      (let [receipt (ask! request)
            op (some-> receipt :value (get "operationId") parse-uuid)]
        (is (= :accepted (:outcome receipt)))
        (is (and (uuid? op) (not= op id)))
        (is (= "cancel" (get-in (ask! [:status op]) [:value "action"])))
        (is (= :read (:outcome (ask! [:events op]))))
        (is (= receipt (ask! request)))
        (is (= {:outcome :conflict} (ask! (cancel id "stop" 2))))
        (is (= {:outcome :conflict} (ask! (cancel op "nested" 1))))
        (is (= {:outcome :refused} (ask! (cancel id "new-policy" 1))))
        (reset! visible false)
        (is (= {:outcome :missing} (ask! (cancel op "nested" 1))))
        (doseq [cmd [request [:status op] [:events op]]]
          (is (= {:outcome :missing} (ask! cmd)))))
      (finally (.unlock fence)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-lost-cancellation-reply
  (w/exercise! exercise!))
