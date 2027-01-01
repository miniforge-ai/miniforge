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
(ns ai.miniforge.sandbox.local-actions-integration-test
  (:require
   [ai.miniforge.sandbox-client.interface.operations :as client]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.local-routes :as routes]
   [ai.miniforge.sandbox.action-result-checks :as results]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream File)
           (java.nio.file Files)
           (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ask [verb id]
  (let [args (case verb :clone {"destinationProject" "copy"} :reset {"confirm" true})
        body {"version" "1.0" "expectedRevision" 1 "leaseId" "current" "leaseGeneration" 1 "arguments" args}]
    [verb (str id) "attempt" (.getBytes ^String (json/generate-string body) "UTF-8")]))

(defn- ^{:stratum 0} paired [owner path service session]
  (let [bound (routes/bind service #{:activity :reset :clone :status :events})
        installed {:owner owner :path path :target {:id "local" :name "Local"} :current? (partial = owner)
                   :profiles [:isolation/shared-kernel]
                   :routes (update-vals bound #(partial % session))}
        server (assoc (capabilities/settings installed) :limit 8192)
        send! (fn [req]
                (let [result (handler/handle server (update req :body #(ByteArrayInputStream. %)))]
                  (select-keys result [:status :body])))]
    {:path path :enrollment owner :limit 8192 :profile :isolation/shared-kernel :send! send!
     :pins {:target "local" :tenant (str fx/tenant) :operator (str fx/actor)}}))

(defn- ^{:stratum 0} fixture [id]
  (let [lease {:lease/tenant-id fx/tenant :lease/run-id (random-uuid)
               :lease/task-id (random-uuid) :lease/environment-uid "private" :lease/generation 1}
        project (get-in fx/context [:targets :project :id])]
    {:object {:kind :sandbox/environment :id id :project project :tenant fx/tenant}
     :lease lease :revision 1 :holder fx/actor :lease-id "current" :session (:session fx/context)}))

(defn- ^{:stratum 0} trace! [settings live id]
  (let [read! #(client/invoke! settings %)
        cmd [:activity (str id)]
        page (read! cmd)
        token (get-in page [:value "nextCursor"])
        next-page (conj cmd token)
        before @live]
    (is (= :read (:outcome page)))
    (is (string? token))
    (is (= [] (get-in page [:value "events"])))
    (is (= page (read! next-page)))
    (is (= {:outcome :invalid} (read! (conj cmd "bad?"))))
    (is (= {:outcome :invalid} (read! (conj next-page 0))))
    (swap! live update-in [:context :snapshot :revision] inc)
    (is (= {:outcome :invalid} (read! next-page)))
    (swap! live assoc-in [:timeline :environment!] (constantly :deny))
    (is (= {:outcome :missing} (read! cmd)))
    (reset! live before)))

(defn- ^{:stratum 0} observation [id n]
  {"version" "1.0" "type" "sandbox.transition" "tenantId" (str fx/tenant) "position" n
   "operationId" (str (random-uuid)) "environmentId" id "eventId" (str (random-uuid))
   "producer" "controller" "occurredAt" "2026-12-31T00:00:00Z" "recordedAt" "2026-12-31T00:00:00Z"
   "payload" {"from" "queued" "to" "failed" "revision" 0 "attemptRef" "attempt"}})

(defn- ^{:stratum 0} lost! [settings live fence id row]
  (let [before @live]
    (doseq [drop-at [:environment! :load! :event!]]
      (let [calls (atom [])
            step (fn [action result]
                   (fn [& _]
                     (when-not (.isHeldByCurrentThread fence) (.lock fence))
                     (when (and (= drop-at action) (not-any? #{action} @calls)) (.unlock fence))
                     (swap! calls conj action)
                     result))]
        (try
          (swap! live update :timeline assoc :environment! (step :environment! :allow)
                 :load! (step :load! [row]) :event! (step :event! :allow))
          (is (= {:outcome :unavailable} (client/invoke! settings [:activity (str id)])))
          (is (= drop-at (peek @calls)))
          (is (not (.isHeldByCurrentThread fence)))
          (finally
            (when-not (.isHeldByCurrentThread fence) (.lock fence))
            (reset! live before)))))))

(defn- ^{:stratum 0} reject! [settings live fence request]
  (let [before @live
        call! #(client/invoke! settings request)
        release! (fn [_ _] (.unlock fence) :allow)]
    (try
      (swap! live assoc-in [:actions :approve!] (constantly :deny))
      (is (= {:outcome :refused} (call!)))
      (reset! live (update before :rows conj (first (:rows before))))
      (is (= {:outcome :uncertain} (call!)))
      (reset! live (assoc-in before [:actions :approve!] release!))
      (is (= {:outcome :uncertain} (call!)))
      (is (not (.isHeldByCurrentThread fence)))
      (finally
        (when-not (.isHeldByCurrentThread fence) (.lock fence))
        (reset! live before)))
    (swap! live assoc-in [:actions :approve!] (constantly :deny))
    (is (= {:outcome :refused} (call!)))
    (reset! live before)))

(defn- ^{:stratum 0} recover! [service settings live id reset clone]
  (let [call! #(client/invoke! settings %)
        send! (:send! settings)
        lose! (fn [req] (let [reply (send! req)] (when-not (= 202 (:status reply)) reply)))
        lost (client/invoke! (assoc settings :send! lose!) reset)
        a (call! reset)
        b (call! clone)]
    (is (= {:outcome :uncertain} lost))
    (is (= :accepted (:outcome a) (:outcome b)))
    (is (not= a b))
    (swap! live update-in [:rows 0 :revision] inc)
    (doseq [[request reply field] [[reset a "environmentId"] [clone b "sourceEnvironmentId"]]]
      (let [op (some-> (get-in reply [:value "operationId"]) parse-uuid)
            page (call! [:events op])]
        (is (uuid? op))
        (is (= reply (call! request)))
        (is (= :pending (:outcome (call! [:status op]))))
        (is (= :read (:outcome page)))
        (is (= (str id) (get-in page [:value "events" 0 field])))
        (is (= 1 (count (get-in page [:value "events"]))))))
    (swap! live update-in [:rows 0 :revision] dec)
    (doseq [reply [a b]] (results/finish! service live reply call! settings))
    (swap! live assoc-in [:actions :read!] (constantly :deny))
    (doseq [[request reply] [[clone b] [reset a]]]
      (let [op (some-> (get-in reply [:value "operationId"]) parse-uuid)]
        (doseq [cmd [request [:status op] [:events op]]]
          (is (= {:outcome :missing} (call! cmd))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [{:keys [ports target fence journal]} _ _]
  (let [dir (:directory ports)
        owner {:identity/caller "operator" :identity/principal fx/principal
               :identity/tenant {:tenant/id fx/tenant :tenant/kind :operator
                                 :tenant/display-name "Example" :tenant/created-at #inst "2026"}}
        context (-> fx/context (assoc-in [:snapshot :tenant] fx/tenant)
                    (update-in [:snapshot :actions] conj :sandbox/reset :sandbox/clone))
        id (random-uuid)
        row (fixture id)
        db (w/storage dir "actions")
        current {:id id :lease-id "current" :holder fx/actor :session (:session context)
                 :active {:environment/lease (:lease row) :environment/expires-at (.plusSeconds w/epoch 60)}}
        live (atom {:target target :context context :rows [row]
                    :timeline {:custody (:custody journal) :limit 1 :scan-limit 4 :load! (constantly [])
                               :event! (constantly :allow) :environment! #(if (= id (:environment %)) :allow :deny)}
                    :allow? (constantly true) :confirm! (constantly current)
                    :policy-project (get-in context [:targets :project])
                    :actions (assoc (select-keys db [:expected :directory]) :custody (:custody journal)
                                    :plan-digest fx/digest :approve! (constantly :allow) :read! (constantly :allow))})
        service {:fence fence :receipt-registry {:fence fence} :target target :owner owner :clock (:clock ports) :epoch "private" :policy-revision 1
                 :resolve! (fn [_] @live) :db ports :journal journal}
        key-path (.toPath (File. (.getParentFile (File. dir)) "operator.key"))
        path (Files/createFile key-path (into-array FileAttribute
                                                    [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))]
    (spit (.toFile path) (apply str (repeat 64 "b")))
    (.lock fence)
    (try
      (let [settings (paired owner path service (:session context))]
        (trace! settings live id)
        (lost! settings live fence id (observation (str id) 1))
        (reject! settings live fence (ask :reset id))
        (recover! service settings live id (ask :reset id) (ask :clone id)))
      (finally (.unlock fence)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} resume-signed-requests
  (w/exercise! exchange!))

(comment (resume-signed-requests))
