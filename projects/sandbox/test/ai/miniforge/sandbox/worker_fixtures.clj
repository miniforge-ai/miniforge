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
(ns ai.miniforge.sandbox.worker-fixtures
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.operations :as operations]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [clojure.test :refer [is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)
   (java.util.concurrent Semaphore)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} epoch (Instant/parse "2026-01-01T00:00:00Z"))

(defn ^{:stratum 0} storage [root name]
  (let [directory (str root "/" name)
        ledger (ledger/file-ledger directory)]
    {:directory directory :ledger ledger :gate (Semaphore. Integer/MAX_VALUE)
     :expected (store/store-identity! ledger true)}))

(defn- ^{:stratum 0} operation-id! [prior db service]
  (let [request {:key "delayed" :version "1.0" :plan-ref "orders" :plan-digest fx/digest}]
    (if prior
      (:operation-id (admission/accept-create! db (assoc fx/context :requested-at prior) request))
      (:operation-id (operations/perform! service fx/command)))))

(defn- ^{:stratum 0} snapshot! [service events operation]
  (let [query (assoc-in events [:read :path] (str "/v1/operations/" operation))
        answer (operations/perform! service query)]
    (when (= 200 (:status answer)) (:projection answer))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} controller [target leases receipts]
  {:target target :provider (environment/fake-provider)
   :acting {:acting/tenant-id fx/tenant :acting/principal-id fx/actor :acting/established-at (str epoch)}
   :leases leases :expected (store/store-identity! (ledger/file-ledger leases) true)
   :persist! (fn [& _] (is false "unexpected artifact"))
   :emit! (fn [item] (swap! receipts conj item))})

(defn ^{:stratum 1} plan [target {:keys [scope request]}]
  (let [expires (.plusSeconds epoch 60)
        digest (apply str (repeat 64 "b"))
        limits {:limits/cpu-millicores 100 :limits/memory-mib 256 :limits/ephemeral-storage-mib 256}
        env {:environment/contract-version environment/contract-version
             :environment/principal-id fx/actor :environment/template-hash (:plan-digest request)
             :environment/policy-hash digest :environment/isolation :isolation/shared-kernel
             :environment/limits limits :environment/expires-at expires}
        resolved (merge scope env)]
    {:policy :allow :expires-at expires :target target :environment resolved}))

(defn ^{:stratum 1} scenario! [prior run!]
  (let [path (Files/createTempDirectory "local-create-" (make-array FileAttribute 0))
        root (.getCanonicalFile (.toFile path))
        custody (signing/memory-custody)]
    (try
      (with-redefs [signing/runtime-custody (constantly custody)]
        (let [db (dissoc (storage root "admissions") :directory)
              journal (assoc (dissoc (storage root "journal") :ledger) :custody custody)
              clock (constantly epoch)
              service {:db db :context fx/context :epoch "install" :policy-revision 1 :allow? (constantly true)
                       :owner {:identity/caller "operator" :identity/principal fx/principal
                               :identity/tenant {:tenant/id fx/tenant}}
                       :clock clock :journal journal}
              id (operation-id! prior db service)
              path (str "/v1/operations/" id "/events")
              events (assoc (dissoc fx/command :mutation) :read {:version "1.0" :path path})
              ports (assoc db :directory (str root "/control") :clock clock)
              read! (partial snapshot! service events)]
          (is (uuid? id))
          (run! {:ports ports :snapshot! read!
                 :journal journal :tenant fx/tenant :target (random-uuid) :fence (ReentrantLock.)}
                id #(get-in (operations/perform! service events) [:projection :events]))))
      (finally (doseq [f (reverse (file-seq root))] (Files/delete (.toPath f)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exercise! [run!] (scenario! nil run!))

(comment (plan (random-uuid) {}))
