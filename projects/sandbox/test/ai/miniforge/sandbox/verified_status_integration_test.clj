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
(ns ai.miniforge.sandbox.verified-status-integration-test
  (:require
   [ai.miniforge.file-durability.interface :as disk]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-cli.application :as cli]
   [ai.miniforge.sandbox-cli.main :as main]
   [ai.miniforge.sandbox-client.interface.operations :as client]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-lifecycle.interface.acquisition :as acquisition]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [ai.miniforge.sandbox-lifecycle.interface.verification :as verification]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)
   (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} small-limit
  "Use the minimum response budget so a full create needs more than one exchange."
  1024)

(defn- ^{:stratum 0} installation [path]
  (let [tenant (random-uuid) principal (random-uuid)
        owner {:identity/caller "operator"
               :identity/tenant {:tenant/id tenant :tenant/kind :operator
                                 :tenant/display-name "Example" :tenant/created-at #inst "2026"}
               :identity/principal {:principal/id principal :principal/tenant-id tenant
                                    :principal/kind :human :principal/display-name "Owner"}}]
    {:path path :enrollment owner :profile :isolation/shared-kernel
     :pins {:tenant (str tenant) :operator (str principal) :target "installation"}}))

(defn- ^{:stratum 0} transitions [ports tenant id]
  (let [now (Instant/parse "2026-12-27T12:00:00Z")
        facts {:tenant tenant :operation id :event (random-uuid) :request (random-uuid)
               :digest (apply str (repeat 64 "a")) :producer "controller" :policy "v1"}
        attempt (random-uuid)
        receipt {:operation-id id :outcome :acquired :environment-id (random-uuid) :generation 1}
        proof {:verifier (random-uuid) :evidence (random-uuid) :status :passed}
        submit! #(verification/record! ports facts attempt receipt %1 %2 now)]
    [#(operation/start-create! ports facts now)
     #(operation/record-provision-allow! ports facts attempt now)
     #(operation/begin-provision! ports facts attempt now)
     #(acquisition/record! ports facts attempt receipt now)
     #(submit! :begin nil) #(submit! :observe proof) #(submit! :finish proof)]))

(defn- ^{:stratum 0} transport [{:keys [enrollment path pins profile limit offer-events?]} routes]
  (fn [raw]
    (let [config {:owner enrollment :path path :current? #(= enrollment %)
                  :target {:id (:target pins) :name "Local"} :profiles [profile]
                  :routes (if (and offer-events? (not (offer-events?))) (dissoc routes :events) routes)}
          settings (assoc (capabilities/settings config) :limit limit)
          reply (handler/handle settings (update raw :body #(ByteArrayInputStream. %)))]
      (select-keys reply [:status :body]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} history! [ports {:keys [pins]} id]
  (let [context {:stream {"tenantId" (:tenant pins) "operationId" (str id) "version" "1.0"}
                 :principal (parse-uuid (:operator pins)) :caller "operator" :authorization (apply str (repeat 64 "b"))}
        read! #(operation/read! ports context % (constantly true))]
    ;; Save a real, cursor-bound response at each append, then replay those exact pages.
    (loop [[write! & more] (transitions ports (parse-uuid (:tenant pins)) id) cursor nil pages {}]
      (if write!
        (do
          (is (= {:ledger/revision (inc (count pages))} (write!)))
          (let [page (read! {:cursor cursor})]
            (recur more (:nextCursor page) (assoc pages cursor page))))
        {:snapshot (read! :snapshot) :pages pages :all (read! {:cursor nil})}))))

(defn- ^{:stratum 1} exercise! [check!]
  (let [dir (Files/createTempDirectory "status-" (make-array FileAttribute 0))
        file (.resolve dir "credential")
        mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
        directory (str (.resolve dir "journal"))]
    (try
      (Files/createFile file (into-array FileAttribute [mode]))
      (spit (.toFile file) (apply str (repeat 64 "b")))
      (check! (installation file)
              {:directory directory :expected (store/store-identity! (ledger/file-ledger directory) true)
               :gate (Semaphore. Integer/MAX_VALUE) :custody (signing/memory-custody)})
      (finally (doseq [f (reverse (file-seq (.toFile dir)))] (Files/delete (.toPath f)))))))

(defn- ^{:stratum 1} status! [settings id snapshot page!]
  (let [calls (atom [])
        routes {:status (constantly {:status 200 :projection snapshot})
                :events #(page! (get-in % [:read :cursor]))}
        send! (transport settings routes)
        request! (fn [{:keys [target] :as raw}]
                   (swap! calls conj target)
                   (if (and (:expiry settings) (.contains ^String target "/events?cursor="))
                     (:expiry settings)
                     (send! raw)))
        call! #(client/invoke! (assoc settings :send! request!) %)
        result (cli/run! {:limit (:limit settings) :call! call!} ["status" (str id)] (ByteArrayInputStream. (byte-array 0)))
        ;; Capture and clear before the test reporter can consume the interrupt.
        interrupted? (Thread/interrupted)]
    (is (every? #{"/v1/capabilities"} (take-nth 2 @calls)))
    [(:exit result) (json/parse-string (:stdout result)) (count @calls) interrupted?]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} verify-the-initial-create-only-after-authenticated-replay
  (exercise!
   (fn [settings ports]
     (let [id (random-uuid)
           {:keys [snapshot pages all]} (history! ports settings id)
           original settings
           admit! (fn [pins operation]
                    (when (= id operation) {:pins pins :operation operation :action :sandbox/create}))
           settings (assoc settings :action-receipt! admit!)
           run! (partial status! (assoc settings :limit small-limit) id snapshot)
           page #(hash-map :status 200 :projection %)
           first-page (pages nil)
           next-page (pages (:nextCursor first-page))
           reused (assoc-in next-page [:events 0 "eventId"] (get-in first-page [:events 0 "eventId"]))
           expected {"outcome" "verified" "result" (json/parse-string (json/generate-string snapshot))}]
       (doseq [lookup [nil (constantly nil)
                       (fn [pins op] (assoc (admit! pins op) :operation (random-uuid)))
                       (fn [pins op] (assoc (admit! pins op) :action :sandbox/clone))
                       (fn [pins op] (assoc (admit! pins op) :action :sandbox/reset))]]
         (let [opts (assoc original :limit small-limit :action-receipt! lookup)
               [exit failure n] (status! opts id snapshot (comp page pages))]
           (is (= [1 "uncertain" 2] [exit (get-in failure ["error" "code"]) n]))))
       (is (= [0 expected 16 false] (run! (comp page pages))))
       (is (= [0 expected 4 false] (status! (assoc settings :limit 8192) id snapshot (constantly (page all)))))
       (doseq [[reply code] [[{:status 401} "unauthenticated"] [{:status 404} "missing"]
                             [{:status 503} "uncertain"] [(page reused) "resync"]
                             [(page (assoc next-page :nextCursor (:nextCursor first-page))) "resync"]
                             [(page first-page) "resync"] [(page (assoc first-page :events [])) "resync"]]]
         (let [[exit body calls] (run! #(if % reply (page first-page)))]
           (is (pos? exit))
           (is (= code (get-in body ["error" "code"])))
           (is (nil? (get body "result")))
           (is (= 6 calls))))
       (let [expired {"operationUrl" (str "/v1/operations/" id) "oldestAvailable" 3}
             wire {:status 410 :body (.getBytes ^String (json/generate-string expired) "UTF-8")}
             [exit body calls] (status! (assoc settings :limit small-limit :expiry wire) id snapshot (comp page pages))]
         (is (= [1 "resync" 6 nil] [exit (get-in body ["error" "code"]) calls (get body "result")])))
       (let [altered (assoc snapshot :cursor "wrong")
             [exit body] (status! (assoc settings :limit small-limit) id altered (comp page pages))]
         (is (= 1 exit))
         (is (= "uncertain" (get-in body ["error" "code"])))
         (is (= {"operationId" (str id)} (get-in body ["error" "details"]))))))))

(deftest ^{:stratum 2} recheck-the-offer-and-preserve-cancellation-during-replay
  (exercise!
   (fn [settings ports]
     (let [id (random-uuid)
           {:keys [snapshot pages]} (history! ports settings id)
           first-reply {:status 200 :projection (pages nil)}
           offer? (atom true)
           opts (assoc settings :limit small-limit :offer-events? #(deref offer?)
                       :action-receipt! (fn [pins op] (when (= op id) {:pins pins :operation id :action :sandbox/create})))
           withdraw! (fn [_] (reset! offer? false) first-reply)
           [exit failure calls] (status! opts id snapshot withdraw!)]
       (is (= [1 "uncertain" 5] [exit (get-in failure ["error" "code"]) calls]))
       (is (= {"operationId" (str id)} (get-in failure ["error" "details"])))
       (reset! offer? true)
       (let [[code body n] (status! opts id (dissoc snapshot :environmentId) (constantly first-reply))]
         (is (= [1 "uncertain" 2 nil] [code (get-in body ["error" "code"]) n (get body "result")])))
       (let [cancel! (fn [_] (.interrupt (Thread/currentThread)) first-reply)
             [code body n interrupted?] (status! opts id snapshot cancel!)]
         (is interrupted?)
         (is (= 130 code))
         (is (= "interrupted" (get-in body ["error" "code"])))
         (is (= 4 n)))))))

(deftest ^{:stratum 2} installed-create-survives-a-new-command
  (exercise!
   (fn [{:keys [path pins] :as settings} ports]
     (let [dir (.toRealPath (.getParent path) (make-array java.nio.file.LinkOption 0))
           profile (merge pins {:schema 1 :caller "operator" :created-ms 1700000000000
                                :operator-name "Owner" :tenant-name "Example" :target-name "Local"
                                :profile :isolation/shared-kernel :limit 8192 :timeout-ms 3000})
           config (.resolve dir "local.edn")
           secret (.resolve dir "operator.key")
           id (random-uuid)
           {:keys [snapshot all]} (history! ports settings id)
           send! (transport (assoc settings :limit 8192 :path secret)
                            {:create (constantly {:status 202 :operation-id id})
                             :status (constantly {:status 200 :projection snapshot})
                             :events (constantly {:status 200 :projection all})})
           body {"version" "1.0" "arguments" {"planRef" "orders" "planDigest" (apply str (repeat 64 "f"))}}
           run! (fn [args value]
                  (let [bytes (.getBytes ^String value "UTF-8")
                        result (main/execute! dir args (ByteArrayInputStream. bytes))]
                    (json/parse-string (:stdout result))))
           read! #(run! ["status" (str id)] "")
           create! #(run! ["create" "--key" "intent"] (json/generate-string body))
           status! #(get (read!) "outcome")
           submit! #(get (create!) "outcome")
           recover! (fn [result]
                      (is (= "uncertain" (get-in result ["error" "code"])))
                      (is (= (str id) (get-in result ["error" "details" "operationId"]))))]
       (doseq [[file content] [[secret (apply str (repeat 64 "b"))] [config (pr-str profile)]]]
         (Files/createFile file (into-array FileAttribute
                                            [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
         (spit (.toFile file) content))
       (with-redefs [socket/exchange! (fn [_ _ _ req] (send! req))]
         (is (not= "verified" (status!)))
         (let [file (.resolve dir (str "create-" id ".receipt"))
               partial! (fn [tmp _] (spit tmp "incomplete") (throw (java.io.IOException. "lost write")))]
           (let [fatal (Error. "write failed")
                 fail! (fn [tmp _]
                         (Files/delete (.toPath tmp))
                         (Files/createDirectory (.toPath tmp) (make-array FileAttribute 0))
                         (spit (java.io.File. tmp "occupied") "fixture")
                         (throw fatal))]
             (with-redefs [disk/write-temporary-bytes! fail!]
               (is (identical? fatal (try (submit!) (catch Error error error))))
               (is (instance? java.nio.file.DirectoryNotEmptyException (first (.getSuppressed fatal))))))
           (with-redefs [disk/write-temporary-bytes! partial!]
             (recover! (create!))
             (is (not (.exists (.toFile file)))))
           (with-redefs [disk/write-temporary-bytes! (fn [& _] (throw (SecurityException. "private")))]
             (recover! (create!)))
           (with-redefs [disk/confirm! (constantly nil)]
             (recover! (create!))
             (recover! (read!)))
           (with-redefs [disk/confirm! (fn [& _] (throw (SecurityException. "private")))]
             (recover! (create!))
             (recover! (read!)))
           (let [sent (atom false)]
             (with-redefs [disk/sync-ancestry! (constantly nil)
                           socket/exchange! (fn [_ _ _ req] (reset! sent true) (send! req))]
               (is (not= "accepted" (submit!)))
               (is (false? @sent))))
           (is (.exists (.toFile file))))
         (is (= "accepted" (submit!)))
         (is (= "verified" (status!)))
         (is (= "accepted" (submit!)))
         (is (= "verified" (status!)))
         (let [receipt (.resolve dir (str "create-" id ".receipt"))
               copy (.resolve dir "another")
               private! #(Files/setPosixFilePermissions receipt (PosixFilePermissions/fromString %))]
           (private! "rw-r-----")
           (is (not= "verified" (status!)))
           (private! "rw-------")
           (Files/createLink copy receipt)
           (is (not= "verified" (status!)))
           (is (not= "accepted" (submit!)))
           (is (.exists (.toFile copy)))
           (Files/delete copy)
           (is (= "verified" (status!)))
           (let [orphan (.resolveSibling receipt (str (.getFileName receipt) "." (random-uuid) ".tmp"))]
             (Files/createLink orphan receipt)
             (is (= "accepted" (submit!)))
             (is (not (.exists (.toFile orphan)))))
           (is (= "verified" (status!)))
           (spit (.toFile receipt) "foreign")
           (is (not= "verified" (status!)))
           (is (not= "accepted" (submit!)))
           (is (= "foreign" (slurp (.toFile receipt))))))))))
