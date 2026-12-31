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
(ns ai.miniforge.sandbox.inventory-integration-test
  (:require
   [ai.miniforge.sandbox-http.inventory :as inventory]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} record-for [id]
  (let [project (get-in fx/context [:targets :project :id])
        lease {:lease/tenant-id fx/tenant :lease/task-id (random-uuid) :lease/run-id (random-uuid)
               :lease/environment-uid "provider-private" :lease/generation 2}]
    {:object {:id id :kind :sandbox/environment :tenant fx/tenant :project project}
     :revision 12 :holder fx/actor :session (:session fx/context) :lease-id "lease" :lease lease
     :summary {"environmentId" (str id) "name" "Orders" "definition" "example/orders"
               "project" {"id" (str project) "name" "Local"} "owner" {"name" "Operator"}
               "state" "ready" "access" "active" "cleanup" "pending" "expiresAt" "2026-12-31T00:00:00Z"}
     :detail {"revision" 12 "isolation" {"requested" "shared-kernel" "observed" "shared-kernel"}
              "services" [{"name" "api" "status" "ready"}] "verification" "verified"
              "data" {"kind" "empty"} "cost" {"status" "unknown"}
              "operations" [] "previews" [] "actions" []}}))

(defn- ^{:stratum 0} command [id]
  (let [path (str "/v1/environments" (when id (str "/" id)))]
    (assoc (dissoc fx/command :mutation) :read (cond-> {:path path} id (assoc :version "1.0")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} consistent-inventory
  (let [id (random-uuid)
        row (record-for id)
        other (record-for (random-uuid))
        exposed (:summary row)
        snapshot (merge exposed (:detail row))
        probes (atom 0)
        verdict (atom :allow)
        now (atom (Instant/parse "2026-12-30T23:00:00Z"))
        current {:id id :holder fx/actor :session (:session fx/context) :lease-id "lease"
                 :active {:environment/lease (:lease row) :environment/expires-at (Instant/parse (exposed "expiresAt"))}}
        actor (-> fx/context
                  (assoc-in [:snapshot :tenant] fx/tenant)
                  (assoc :clock #(deref now) :confirm! (fn [_] (swap! probes inc) current)
                         :checker (fn [_ who op object]
                                    (if (= [who op object] [fx/principal :sandbox/read (:object row)]) @verdict :deny))))
        ports {:actor actor :request-session (:session actor) :policy-revision 1 :rows [other row]}
        run! #(inventory/perform! %1 (command %2))
        page #(run! % nil)
        inspect #(run! % id)]
    (is (= {:status 200 :projection {"environments" [exposed]}} (page ports)))
    (is (= {:status 404} (run! ports (get-in other [:object :id]))))
    (is (= {:status 404} (run! ports (random-uuid))))
    (is (zero? @probes))
    (let [result (inspect ports)]
      (is (= 200 (:status (response/render (command id) result))))
      (is (= (assoc snapshot "leaseId" "lease" "leaseGeneration" 2) (:projection result))))
    (is (= 1 @probes))
    (is (= snapshot (:projection (inspect (assoc-in ports [:actor :session] (random-uuid))))))
    (is (= snapshot (:projection (inspect (dissoc ports :request-session)))))
    (is (= snapshot (:projection (inspect (assoc ports :request-session (random-uuid))))))
    (is (= 1 @probes))
    (doseq [path [[:detail] [:detail "cost"] [:detail "services" 0] [:summary] [:summary "project"]]]
      (is (= {:status 503} (inspect (update-in ports (into [:rows 1] path) #(into (sorted-map) %))))))
    (is (= 1 @probes))
    (let [policy (get-in actor [:targets :project])
          retained (assoc (update ports :actor dissoc :targets :session) :policy-project policy)
          seen (atom 0)
          once (fn [snapshot who op object]
                 (if (and (= object (:object row)) (> (swap! seen inc) 1))
                   :indeterminate
                   ((:checker actor) snapshot who op object)))]
      (is (= snapshot (:projection (inspect retained))))
      (is (= (page ports) (page retained)))
      (is (= {:status 503} (inspect (assoc retained :policy-project nil))))
      (is (= snapshot (:projection (inspect (-> ports (update :actor dissoc :session)
                                                (assoc-in [:actor :checker] once))))))
      (is (= 1 @seen)))
    (reset! now (Instant/parse (exposed "expiresAt")))
    (is (= snapshot (:projection (inspect ports))))
    (doseq [decision [:indeterminate nil :unknown]]
      (let [offline (assoc-in ports [:actor :checker] (constantly decision))]
        (is (= {:status 503} (inspect offline)))
        (is (= {:status 503} (run! offline (random-uuid))))
        (is (= {:status 503} (page (assoc offline :rows []))))))
    (let [malformed (sorted-map "wrong" true)]
      (is (= {:status 503} (page malformed)))
      (is (= {:status 400} (inventory/perform! ports malformed)))
      (is (= {:status 400} (inventory/perform! ports (assoc (command nil) :read malformed))))
      (doseq [path [[:actor :targets] [:actor :snapshot] [:actor :targets :project]
                    [:rows 1] [:rows 1 :object] [:rows 1 :summary] [:rows 1 :summary "project"]]]
        (is (= {:status 503} (inspect (assoc-in ports path malformed))))
        (is (= {:status 503} (page (assoc-in ports path malformed))))))
    (doseq [bad [(assoc ports :actor (sorted-map "wrong" true))
                 (assoc-in ports [:actor :principal] (sorted-map "wrong" true))
                 (update ports :actor #(into (sorted-map) %))
                 (update-in ports [:actor :principal] #(into (sorted-map) %))
                 (assoc-in ports [:rows 1 :summary "expiresAt"] "2026-12-31T00:00:00.0000000001Z")
                 (assoc-in ports [:rows 1 :summary "observedAt"] "2026-12-31T00:00:00.1000000000Z")
                 (assoc ports :rows [row row]) (assoc ports :policy-revision 2)
                 (assoc-in ports [:rows 1 :summary "environmentId"] "other")
                 (assoc-in ports [:rows 1 :summary "project" "id"] (str (random-uuid)))
                 (assoc-in ports [:rows 1 :summary "token"] "private")]]
      (is (= {:status 503} (page bad)))
      (is (= {:status 503} (inspect bad))))
    (doseq [extra [{"leaseId" "injected"} {"revision" 13} {"private" "secret"}]]
      (is (= {:status 503} (inspect (update-in ports [:rows 1 :detail] merge extra)))))
    (doseq [unavailable [:indeterminate nil :unknown]]
      (reset! verdict unavailable)
      (is (= {:status 503} (run! ports (random-uuid))))
      (is (= {:status 503} (page ports)))
      (is (= {:status 503} (inspect ports))))
    (reset! verdict :deny)
    (is (= {:status 200 :projection {"environments" []}} (page ports)))
    (is (= {:status 404} (inspect ports)))
    (is (= {:status 401} (inventory/perform! ports (assoc (command id) :caller "other"))))
    (is (= {:status 400} (inventory/perform! ports (assoc-in (command nil) [:read :cursor] "opaque"))))
    (is (= 2 @probes))
    (let [rows (mapv (fn [_] (record-for (random-uuid))) (range 40))
          seen (atom 0)
          checker (fn [_ _ action _] (when (= :sandbox/read action) (swap! seen inc)) :allow)
          many (assoc-in (assoc ports :rows rows) [:actor :checker] checker)]
      (is (= {:status 503} (page many)))
      (is (= 33 @seen))
      (is (= 32 (count (get-in (page (update many :rows subvec 0 32)) [:projection "environments"]))))
      (is (= 2 @probes)))
    (is (= {:status 503} (page (assoc-in ports [:rows 0 :object :tenant] (random-uuid)))))
    (is (= {:status 503} (page (assoc-in ports [:actor :snapshot :tenant] (random-uuid)))))))

(comment (consistent-inventory))
