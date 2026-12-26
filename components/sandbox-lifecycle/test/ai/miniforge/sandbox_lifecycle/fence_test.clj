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
(ns ai.miniforge.sandbox-lifecycle.fence-test
  (:require
   [ai.miniforge.sandbox-lifecycle.inspection-test :as fx]
   [ai.miniforge.sandbox-lifecycle.interface.inspection :as api]
   [ai.miniforge.sandbox-lifecycle.mutation-test :as wire]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} arguments
  {:sandbox/exec {"argv" ["true"]} :sandbox/clone {"destinationProject" "other"}
   :sandbox/reset {"confirm" true} :sandbox/preview {"lifetimeSeconds" 9}
   :sandbox/write-file {"path" "a/b" "content" "YQ=="}})

(defn ^{:stratum 0} allow [actor permission]
  (assoc actor :checker (fn [snapshot principal action target]
                          (if (= action permission) :allow
                              ((:checker actor) snapshot principal action target)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} command [id action]
  (wire/read-body (str "/v1/environments/" id "/actions/" (name action)) ["K"]
                  (json/generate-string {"version" "1.0" "arguments" (arguments action)
                                         "expectedRevision" 15 "leaseId" "L" "leaseGeneration" 3})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-the-right-action-on-the-route-object
  (let [{:keys [id actor row]} (fx/fixture)]
    (doseq [action (keys arguments)]
      (let [request (command id action)
            check #(api/check-fence id % row request)]
        (is (= :forbidden (check actor)))
        (doseq [permission (keys arguments)]
          (is (= (if (= action permission) :matched :forbidden) (check (allow actor permission)))))
        (is (= :not-found (check (assoc actor :checker (constantly :deny)))))
        (is (= :unavailable (check (assoc actor :checker (constantly :indeterminate)))))))))

(deftest ^{:stratum 2} recheck-after-inspection
  (let [{:keys [id actor row current]} (fx/fixture)
        live (allow actor :sandbox/exec)
        request (command id :sandbox/exec)
        check #(api/check-fence id %1 %2 request)]
    (is (= {:environmentId id :revision 15 :leaseId "L" :leaseGeneration 3} (api/inspect id live row)))
    (is (= :matched (check live row)))
    (is (= :conflict (check live (update row :revision inc))))
    (doseq [other [(assoc live :session (random-uuid))
                   (assoc live :confirm! (constantly (assoc current :lease-id "next")))
                   (assoc live :confirm! (constantly (update-in current [:active :environment/lease :lease/generation] inc)))
                   (assoc live :clock (constantly (Instant/parse "2026-01-01T00:00:05Z")))]]
      (is (= :conflict (check other row))))
    (is (= :not-found (check (update-in live [:snapshot :revision] inc) row)))
    (is (= :forbidden (check actor (update row :revision inc))))
    (doseq [field ["expectedRevision" "leaseId" "leaseGeneration"]]
      (is (= :conflict (api/check-fence id live row (assoc-in request [:body field] (if (= field "leaseId") "old" 1))))))))

(deftest ^{:stratum 2} reject-unbound-or-misrouted-intents-before-probing
  (let [{:keys [id actor row]} (fx/fixture)
        request (command id :sandbox/exec)
        calls (atom 0)
        caller (assoc actor :checker (fn [& _] (swap! calls inc) :allow))]
    (doseq [invalid [nil (sorted-map "x" true) (dissoc request :key) (assoc request :key "")
                     (assoc request :actor actor) (assoc request :body (sorted-map :id 1))
                     (assoc-in request [:body "arguments"] (sorted-map :id 1))
                     (command (str (random-uuid)) :sandbox/exec)
                     (assoc request :path (str (:path request) "/"))
                     (assoc request :path (:path (command id :sandbox/reset)))
                     (assoc request :path (str "/v1/environments/" id "/actions/destroy"))]]
      (is (= :invalid (api/check-fence id caller row invalid))))
    (is (zero? @calls))))

(deftest ^{:stratum 2} distinguish-outages-from-stale-bindings
  (let [{:keys [id actor row]} (fx/fixture)
        live (allow actor :sandbox/exec)
        request (command id :sandbox/exec)
        attempts (atom 0)
        outage (fn [& _] (throw (java.io.IOException. "private")))
        check #(api/check-fence id % row request)]
    (doseq [confirm! [outage (constantly :indeterminate)]]
      (is (= :unavailable (check (assoc live :confirm! confirm!)))))
    (doseq [failed [outage (constantly :indeterminate)]]
      (is (= :unavailable
             (check (assoc live :checker (fn [s p a o] (if (= a :sandbox/read) :allow (failed s p a o)))
                           :confirm! (fn [_] (swap! attempts inc)))))))
    (is (zero? @attempts))
    (is (= :conflict (api/check-fence id live (assoc row :lease (sorted-map "field" 3)) request)))
    (is (= :invalid (api/check-fence id live row (assoc request :path (str "/v1/environments/" id "/actions/bogus")))))))
