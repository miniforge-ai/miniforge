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
(ns ai.miniforge.sandbox.operations-integration-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.relation-checker.interface :as relation]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.operations :as operations]
   [ai.miniforge.sandbox.service-fixtures :refer [actor command context permissions principal tenant]]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exercise! [test!]
  (let [root (.toFile (Files/createTempDirectory "operations-" (make-array FileAttribute 0)))]
    (try
      (let [directory (str root "/journal")
            open #(ledger/file-ledger (str root "/admission"))
            db {:expected (store/store-identity! (open) true) :gate (Semaphore. Integer/MAX_VALUE)}
            journal {:directory directory :gate (Semaphore. Integer/MAX_VALUE)
                     :expected (store/store-identity! (ledger/file-ledger directory) true)
                     :custody (signing/memory-custody)}
            settings {:db db :epoch "installation" :policy-revision 1 :context context :allow? (constantly true)
                      :clock (constantly (Instant/parse "2026-01-01T00:00:00Z")) :journal journal
                      :owner {:identity/caller "operator" :identity/principal principal
                              :identity/tenant {:tenant/id tenant}}}]
        (test! (fn [ports request] (operations/perform! (assoc ports :db (assoc (:db ports) :ledger (open))) request))
               settings #(store/entries (open))))
      (finally (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

(defn- ^{:stratum 0} failing-pin [pin expected domain [stage fault] db identity]
  (let [backing (pin db identity)
        kind (if (#{:outage :decode} fault) :unavailable :fault)
        failed (anomaly/anomaly kind "private" {:ledger/operation fault})]
    (if (not= identity expected)
      backing
      (reify
        store/PinnedStore
        (store-identity! [_ create?] (store/store-identity! backing create?))
        (probe-pinned! [_] (store/probe-pinned! backing))
        store/LedgerStore
        (read-entry [_ k]
          (if (and (= :read stage) (= domain (first k))) failed (store/read-entry backing k)))
        store/ConfirmEntry
        (confirm-entry! [_ k row]
          (if (and (= :confirm stage) (= domain (first k)))
            (if (= :changed fault) {} failed)
            (store/confirm-entry! backing k row)))))))

(defn- ^{:stratum 0} read-command [id suffix]
  (assoc (dissoc command :mutation) :read {:path (str "/v1/operations/" id suffix) :version "1.0"}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-refuse-before-admission
  (exercise!
   (fn [call! settings records]
     (doseq [bad [(assoc command :principal (random-uuid)) (assoc command :caller "other") (assoc command :tenant (random-uuid))
                  (dissoc command :caller) (dissoc command :tenant)]]
       (is (= {:status 401} (call! settings bad))))
     (doseq [bad [(assoc-in settings [:owner :identity/caller] "other")
                  (assoc-in settings [:owner :identity/principal :principal/id] (random-uuid))
                  (assoc-in settings [:owner :identity/tenant :tenant/id] (random-uuid))]]
       (is (= {:status 401} (call! bad command))))
     (doseq [field [:allow? :epoch]] (is (= {:status 503} (call! (dissoc settings field) command))))
     (is (= {:status 404} (call! (assoc-in settings [:context :snapshot] (permissions [])) command)))
     (is (= {:status 404} (call! (assoc settings :allow? (constantly false)) command)))
     (is (= {:status 400} (call! settings (assoc command :read {}))))
     (doseq [path [[:mutation :actor] [:mutation :body "grant"] [:mutation :body "arguments" "tenant"]]]
       (is (= {:status 400} (call! settings (assoc-in command path "extra")))))
     (is (empty? (records))))))

(defn- ^{:stratum 1} check-admission-faults! [call! settings _]
  (let [id (:operation-id (call! settings command))
        expected (get-in settings [:db :expected])
        hidden (assoc-in settings [:context :snapshot] (permissions []))
        denied (assoc settings :allow? #(not (contains? % "tenantId")))]
    (is (uuid? id))
    (with-redefs [ledger/pin-store (partial failing-pin ledger/pin-store expected :sandbox/standalone [:read :outage])]
      (is (= {:status 503} (call! settings command))))
    (doseq [suffix ["" "/events"]]
      (is (= 200 (:status (call! settings (read-command id suffix)))))
      (is (= {:status 404} (call! settings (read-command (random-uuid) suffix))))
      (doseq [domain [:sandbox/standalone :sandbox/create-lookup]
              [stage fault :as mode] [[:read :fault] [:read :decode] [:confirm :fault] [:confirm :decode] [:confirm :changed]]]
        (with-redefs [ledger/pin-store (partial failing-pin ledger/pin-store expected domain mode)]
          (when (= stage :confirm) (is (= {:status 404} (call! hidden (read-command id suffix)))))
          (is (= {:status 404} (call! denied (read-command id suffix))))
          (is (= {:status (if (= :decode fault) 404 503)} (call! settings (read-command id suffix)))))))))

(deftest ^{:stratum 1} test-lost-store-generation-during-replay
  (exercise!
   (fn [call! settings _]
     (let [id (:operation-id (call! settings command))
           request (assoc (dissoc command :mutation) :read {:path (str "/v1/operations/" id) :version "1.0"})
           root (.getParentFile (java.io.File. (get-in settings [:journal :directory])))
           original (java.io.File. root "admission")
           pin ledger/pin-store
           replace! (fn [db expected]
                      (let [pinned (pin db expected)]
                        (when (= expected (get-in settings [:db :expected]))
                          (Files/move (.toPath original) (.toPath (java.io.File. root "reserved"))
                                      (make-array java.nio.file.CopyOption 0))
                          (is (not= expected (store/store-identity! (ledger/file-ledger (str original)) true))))
                        pinned))]
       (is (uuid? id))
       (is (= {:status 503} (with-redefs [ledger/pin-store replace!] (call! settings request))))))))

(deftest ^{:stratum 1} test-recover-after-admission-and-fence-replay
  (exercise!
   (fn [call! settings records]
     (is (= {:status 503} (call! (assoc-in settings [:journal :gate] (Semaphore. 0)) command)))
     (is (= 2 (count (records))))
     (let [reader (-> settings (assoc :policy-project (get-in context [:targets :project]))
                      (update :context dissoc :targets) (assoc-in [:context :session] (random-uuid))
                      (assoc-in [:context :snapshot] (permissions [:sandbox/read])))
           hidden (assoc-in settings [:context :snapshot] (permissions []))
           accepted (call! reader command)
           id (:operation-id accepted)
           path (str "/v1/operations/" id)
           status {:principal actor :caller "operator" :tenant tenant :read {:path path :version "1.0"}}
           events (assoc-in status [:read :path] (str path "/events"))
           changed (assoc-in command [:mutation :body "arguments" "planRef"] "different")
           snapshot (:projection (call! reader status))
           next-page (assoc-in events [:read :cursor] (:cursor snapshot))]
       (is (uuid? id))
       (is (= {:status 202 :operation-id id} accepted (call! settings command)))
       (is (= {:status 404} (call! reader (assoc-in command [:mutation :key] "new"))))
       (is (= {:status 409} (call! reader changed)))
       (doseq [field ["tenantId" "operationUrl"] request [changed command]]
         (let [denied (assoc reader :allow? #(not (contains? % field)))]
           (is (= {:status 404} (call! denied request)))
           (is (= {:status 404} (call! (assoc-in denied [:journal :gate] (Semaphore. 0)) request)))))
       (doseq [request [changed command status events next-page]]
         (is (= {:status 404} (call! hidden request))))
       (is (= [1 (str id) "admitted" false] ((juxt :position :operationId :state :cancellable) snapshot)))
       (is (= ["sandbox.requested"] (mapv #(get % "type") (get-in (call! reader events) [:projection :events]))))
       (is (= [] (get-in (call! reader next-page) [:projection :events])))
       (doseq [offline [(dissoc reader :policy-project) (assoc settings :policy-project nil)
                        (assoc-in reader [:journal :gate] (Semaphore. 0))
                        (assoc-in reader [:db :gate] (Semaphore. 0))
                        (assoc-in reader [:db :expected] (get-in reader [:journal :expected]))]
               request [status events]]
         (is (= {:status 503} (call! offline request))))
       (doseq [extra [{:grant true} {:cursor (:cursor snapshot)}]]
         (is (= {:status 400} (call! reader (update status :read merge extra)))))
       (doseq [other [settings (assoc reader :epoch "other") (assoc-in reader [:context :snapshot :revision] 2)]]
         (is (= {:status 400} (call! other next-page))))
       (doseq [[field request] [["eventId" events] [:nextCursor events] [:cursor status]]]
         (is (= {:status 404} (call! (assoc reader :allow? #(not (contains? % field))) request))))
       (let [stream {"tenantId" (str tenant) "operationId" (str id) "version" "1.0"}]
         (is (= {:ledger/revision 2}
                (operation/expire! (:journal settings) stream (Instant/parse "2027-01-02T00:00:00Z")
                                   {:terminal? true :reconciling? false :hold? false}))))
       (is (= {:status 410 :projection {"operationUrl" path "oldestAvailable" 2}} (call! reader events)))
       (let [checked (atom [])
             public? (fn [value] (swap! checked conj value) (not (contains? value :expired)))]
         (is (= 410 (:status (call! (assoc reader :allow? public?) events))))
         (is (not-any? :expired @checked))
         (is (= [{"operationUrl" path "oldestAvailable" 2}] (filter #(contains? % "operationUrl") @checked))))
       (doseq [field ["operationUrl" "oldestAvailable"]]
         (is (= {:status 404} (call! (assoc reader :allow? #(not (contains? % field))) events))))
       (is (= accepted (call! reader command)))
       (is (= 2 (count (records))))))))

(deftest ^{:stratum 1} test-signed-create-and-replay-through-installed-routes
  (exercise!
   (fn [call! settings records]
     (let [root (.getParent (.toPath (java.io.File. (get-in settings [:journal :directory]))))
           path (.resolve root "credential")
           mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
           owner (update (:owner settings) :identity/tenant merge
                         {:tenant/kind :operator :tenant/display-name "Test" :tenant/created-at #inst "2026"})
           current (atom true)
           limit (atom 1024)
           route! #(call! (assoc settings :owner owner) %)
           config {:owner owner :path path :current? #(and @current (= owner %))
                   :target {:id "installation" :name "Local"} :profiles [:isolation/shared-kernel]
                   :routes {:create route! :status route! :events route!}}
           send! (fn [cmd]
                   (let [raw (client/enrolled-request owner path (Instant/now) 4096 cmd)
                         ports (assoc (capabilities/settings config) :limit 4096 :response-limit @limit)
                         reply (handler/handle ports (update raw :body #(ByteArrayInputStream. %)))]
                     [(:status reply) (json/parse-string (String. ^bytes (:body reply) "UTF-8"))]))
           {:keys [key body]} (:mutation command)
           create [:create key (.getBytes ^String (json/generate-string body) "UTF-8")]]
       (Files/createFile path (into-array FileAttribute [mode]))
       (spit (.toFile path) (apply str (repeat 64 "b")))
       (is (= 200 (first (send! [:capabilities]))))
       (let [[status result :as response] (send! create)
             id (some-> (get result "operationId") parse-uuid)]
         (is (and (= 202 status) (uuid? id)))
         (when id
           (let [[code snapshot] (send! [:status id])
                 [page history] (send! [:events id])]
             (is (= 200 code page))
             (is (= "admitted" (get snapshot "state")))
             (is (= (str id) (get snapshot "operationId") (get-in history ["events" 0 "operationId"])))
             (is (= "sandbox.requested" (get-in history ["events" 0 "type"])))
             (is (= response (send! create)))
             (is (= 2 (count (records))))
             (reset! limit 200)
             (doseq [verb [:events :status]] (is (= [503 {}] (send! [verb id]))))
             (reset! current false)
             (is (= 401 (first (send! [:status id])))))))))))

(deftest ^{:stratum 1} test-policy-unavailable-before-lookup
  (exercise!
   (fn [call! settings records]
     (let [id (:operation-id (call! settings command))
           status (assoc (dissoc command :mutation) :read {:path (str "/v1/operations/" id) :version "1.0"})
           events (update-in status [:read :path] str "/events")
           fresh (assoc-in command [:mutation :key] "new")
           checker (relation/activate {:revision 1 :limits {:work 1 :depth 1 :fan-out 1} :sets {} :bindings {}})
           overloaded (-> settings
                          (assoc-in [:context :checker] checker)
                          (assoc-in [:context :snapshot] (-> (permissions []) (dissoc :actions)
                                                             (assoc :tenant tenant :assignments {[:tenant actor] #{}}))))]
       (is (fn? checker))
       (doseq [offline [overloaded (assoc settings :policy-revision 2) (dissoc settings :policy-revision)
                        (assoc-in settings [:context :snapshot :mapping-revision] 2)]
               request [command fresh status events (assoc-in status [:read :path] (str "/v1/operations/" (random-uuid)))]]
         (is (= {:status 503}
                (with-redefs [ledger/pin-store (fn [& _] (throw (AssertionError. "lookup before policy")))]
                  (call! offline request)))))
       (doseq [request [command fresh status events]]
         (is (= {:status 503} (call! (assoc-in settings [:context :checker] (constantly :indeterminate)) request)))
         (is (= {:status 404} (call! (assoc-in settings [:context :checker] (constantly :deny)) request))))
       (is (= 2 (count (records))))))))

(deftest ^{:stratum 1} test-replay-before-first-observation
  (exercise!
   (fn [call! settings records]
     (is (= {:status 503} (call! (assoc-in settings [:journal :gate] (Semaphore. 0)) command)))
     (let [id (some #(get-in % [:ledger/entry :operation-id]) (records))
           later (assoc settings :clock (constantly (Instant/parse "2026-01-01T00:01:00Z")))
           status (assoc (dissoc command :mutation) :read {:path (str "/v1/operations/" id) :version "1.0"})
           events (update-in status [:read :path] str "/events")
           snapshot (:projection (call! later status))
           page (:projection (call! later events))
           resume (assoc-in events [:read :cursor] (:nextCursor page))]
       (is (uuid? id))
       (is (= [0 1 "admitted" "create" "2026-01-01T00:00:00Z" false]
              ((juxt :position :operationRevision :state :action :requestedAt :cancellable) snapshot)))
       (is (= [] (:events page)))
       (is (and (string? (:nextCursor page)) (= (:cursor snapshot) (:nextCursor page))))
       (is (= 400 (:status (call! later (assoc-in events [:read :cursor] "bad")))))
       (is (= 404 (:status (call! (assoc later :allow? #(not (contains? % :cursor))) status))))
       (is (= 404 (:status (call! later (assoc-in status [:read :path] (str "/v1/operations/" (random-uuid)))))))
       (is (= {:status 202 :operation-id id} (call! later command)))
       (is (= {:status 202 :operation-id id}
              (call! (assoc later :clock #(Instant/parse "2025-12-31T23:59:59Z")) command)))
       (is (= (:requestedAt snapshot) (get-in (call! later status) [:projection :requestedAt])))
       (is (= [[1 (:requestedAt snapshot) (str ((:clock later)))]]
              (mapv (juxt #(get % "position") #(get % "occurredAt") #(get % "recordedAt"))
                    (get-in (call! later resume) [:projection :events]))))))))

(deftest ^{:stratum 1} test-bounded-provisioning-pages
  (exercise!
   (fn [call! settings _]
     (let [id (:operation-id (call! settings command))
           request {:key "sample_1" :version "1.0" :plan-ref "orders" :plan-digest (apply str (repeat 64 "a"))}
           open (ledger/file-ledger (str (.getParent (java.io.File. (get-in settings [:journal :directory]))) "/admission"))
           facts (admission/create-facts! (assoc (:db settings) :ledger open) context request id)
           args [(:journal settings) facts (random-uuid) ((:clock settings))]
           events (assoc (dissoc command :mutation) :read {:path (str "/v1/operations/" id "/events") :version "1.0"})
           limited #(assoc-in %1 [:read :response-limit] %2)
           read-page #(call! settings (limited %2 %1))
           size #(alength ^bytes (.getBytes ^String (json/generate-string %) "UTF-8"))]
       (is (= 2 (:ledger/revision (apply operation/record-provision-allow! args))))
       (is (= 3 (:ledger/revision (apply operation/begin-provision! args))))
       (let [page #(:projection (read-page 1024 %))
             resume #(assoc-in events [:read :cursor] (:nextCursor %))
             pages (take 3 (iterate (comp page resume) (page events)))
             first-page (first pages)
             hide #(fn [item] (not= % (get item "position")))]
         (is (< 1024 (size (:projection (read-page 4096 events)))))
         (is (every? #(<= (size %) 1024) pages))
         (is (= [1 2 3] (mapv #(get % "position") (mapcat :events pages))))
         (is (= first-page (:projection (call! (assoc settings :allow? (hide 2)) (limited events 1024)))))
         (is (= first-page (:projection (read-page (size first-page) events))))
         (is (= {:status 503} (read-page (dec (size first-page)) events)))
         (doseq [[allow? request limit] [[(hide 2) events 4096] [(hide 3) events 4096]
                                         [(hide 2) (resume first-page) 1024] [(hide 1) events 10]
                                         [#(not (:nextCursor %)) events 10] [#(not (:nextCursor %)) events 1024]
                                         [#(not= first-page %) events 1024]]]
           (is (= {:status 404} (call! (assoc settings :allow? allow?) (limited request limit))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-unavailable-admission-entry-during-replay
  (exercise! check-admission-faults!))

(comment (test-unavailable-admission-entry-during-replay))
