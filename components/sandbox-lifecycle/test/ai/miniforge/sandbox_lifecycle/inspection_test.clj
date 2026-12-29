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
(ns ai.miniforge.sandbox-lifecycle.inspection-test
  (:require
   [ai.miniforge.sandbox-lifecycle.fence :as fence]
   [ai.miniforge.sandbox-lifecycle.inspection :as current]
   [ai.miniforge.sandbox-lifecycle.interface.inspection :as inspection]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fixture []
  (let [id (random-uuid) tenant (random-uuid) person (random-uuid) session (random-uuid)
        now (Instant/parse "2026-01-01T00:00:00Z")
        lease {:lease/tenant-id tenant :lease/run-id (random-uuid) :lease/task-id (random-uuid)
               :lease/environment-uid "provider-uid" :lease/generation 3}
        object {:id id :project (random-uuid) :tenant tenant :kind :sandbox/environment}
        row {:object object :revision 15 :lease lease :lease-id "L" :holder person :session session}
        current {:id id :lease-id "L" :holder person :session session
                 :active {:environment/lease lease :environment/expires-at (.plusSeconds now 5)}}
        snapshot {:tenant tenant :revision 7}
        principal {:principal/id person :principal/tenant-id tenant}
        checker (fn [snap who action target]
                  (if (= [snapshot principal :sandbox/read object] [snap who action target]) :allow :deny))]
    {:id (str id) :row row :current current
     :actor {:principal principal :session session :snapshot snapshot :checker checker :clock (constantly now)
             :confirm! #(when (= % object) current)}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} require-discovery-before-checking-the-lease
  (let [{:keys [id row actor]} (fixture)
        probes (atom 0)
        context (assoc actor :confirm! (fn [_] (swap! probes inc)))
        view #(inspection/inspect id % row)]
    (doseq [other [nil (sorted-map "actor" nil) (assoc context :principal (sorted-map "person" true))
                   (assoc-in context [:principal :principal/id] (random-uuid))
                   (assoc-in context [:snapshot :tenant] (random-uuid))
                   (update-in context [:snapshot :revision] inc) (assoc context :checker (constantly :deny))]]
      (is (= :not-found (view other))))
    (doseq [check [(constantly :indeterminate) (fn [& _] (throw (java.io.IOException. "private")))]]
      (is (= :unavailable (view (assoc context :checker check)))))
    (is (= :not-found (inspection/inspect (str (random-uuid)) context row)))
    (doseq [other [(sorted-map "row" true) (assoc row :revision -1) (assoc row :revision 9007199254740992)]]
      (is (= :not-found (inspection/inspect id context other))))
    (is (zero? @probes))))

(deftest ^{:stratum 1} omit-both-fences-unless-the-current-holder-is-confirmed
  (let [{:keys [id row current actor]} (fixture)
        public {:environmentId id :revision 15}
        view #(inspection/inspect id % row)
        probes (atom 0)]
    (is (= (assoc public :leaseId "L" :leaseGeneration 3) (view actor)))
    (doseq [reader [(assoc actor :session (random-uuid)) (dissoc actor :session)]]
      (is (= public (view (assoc reader :confirm! (fn [_] (swap! probes inc)))))))
    (is (zero? @probes))
    (doseq [other [nil (sorted-map "id" true) (dissoc current :active)
                   (assoc current :id (random-uuid)) (assoc current :holder (random-uuid))
                   (assoc current :lease-id "rotated") (assoc current :session (random-uuid))
                   (assoc-in current [:active :environment/expires-at] ((:clock actor)))
                   (assoc-in current [:active :environment/lease] (sorted-map "lease" true))
                   (assoc-in current [:active :environment/lease :lease/environment-uid] "other")
                   (update-in current [:active :environment/lease :lease/generation] inc)]]
      (is (= public (view (assoc actor :confirm! (constantly other))))))
    (doseq [field [:lease/run-id :lease/task-id :lease/tenant-id]]
      (let [other (assoc-in current [:active :environment/lease field] (random-uuid))]
        (is (= public (view (assoc actor :confirm! (constantly other)))))))
    (is (= public (view (assoc actor :confirm! (fn [_] (throw (java.io.IOException. "private")))))))
    (is (= public (inspection/inspect id actor (dissoc row :lease))))))

(deftest ^{:stratum 1} reject-invalid-bindings-even-when-both-sources-agree
  (let [{:keys [id actor row current]} (fixture)
        public {:environmentId id :revision 15}
        matching (fn [lease]
                   (inspection/inspect id (assoc actor :confirm! (constantly (assoc-in current [:active :environment/lease] lease)))
                                       (assoc row :lease lease)))]
    (doseq [lease [(assoc (:lease row) :lease/generation 0)
                   (assoc (:lease row) :lease/generation 9007199254740992)
                   (assoc (:lease row) :lease/tenant-id (random-uuid))
                   (assoc (:lease row) :lease/environment-uid "  ")
                   (dissoc (:lease row) :lease/task-id)
                   (assoc (:lease row) :grant "private")]]
      (is (= public (matching lease))))
    (let [now (atom ((:clock actor)))
          confirm! (fn [_] (reset! now (get-in current [:active :environment/expires-at])) current)]
      (is (= public (inspection/inspect id (assoc actor :confirm! confirm! :clock #(deref now)) row))))))

(deftest ^{:stratum 1} confirmation-outages-withhold-both-fields
  (let [{:keys [id actor row]} (fixture)
        unavailable (fn [& _] (throw (java.io.IOException. "private")))]
    (doseq [context [(assoc actor :confirm! (constantly :indeterminate))
                     (assoc actor :confirm! unavailable)
                     (assoc actor :clock unavailable)
                     (dissoc actor :confirm!)
                     (assoc actor :clock (constantly nil))]]
      (is (= {:environmentId id :revision 15} (inspection/inspect id context row))))))

(deftest ^{:stratum 1} invalid-input-stops-at-the-public-interface
  (let [{:keys [id actor row]} (fixture)]
    (with-redefs [current/inspect (fn [& _] :unexpected)
                  fence/check-fence (fn [& _] :unexpected)]
      (is (= :not-found (inspection/inspect id nil row)))
      (is (= :not-found (inspection/inspect id actor (assoc row :revision -1))))
      (is (= :invalid (inspection/check-fence id actor row {}))))))
