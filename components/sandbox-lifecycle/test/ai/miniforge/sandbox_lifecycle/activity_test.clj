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
(ns ai.miniforge.sandbox-lifecycle.activity-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-lifecycle.fixtures :as event]
   [ai.miniforge.sandbox-lifecycle.interface.activity :as activity]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} scope
  {:tenant (parse-uuid (event/base "tenantId")) :environment (random-uuid)
   :session (random-uuid) :principal (random-uuid) :caller "local" :authorization (apply str (repeat 64 "b"))})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} record-for [position]
  (assoc (event/sample "sandbox.transition") "environmentId" (str (:environment scope))
         "eventId" (str (random-uuid)) "position" position))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} resume-only-the-authorized-projection
  (let [[a b c] (mapv record-for [3 4 5])
        custody (signing/memory-custody)
        rows (atom [a b c])
        ports {:scan-limit 8 :custody custody :load! (fn [_] @rows) :environment! (constantly :allow)
               :event! (fn [_ item] (if (= b item) :deny :allow))}
        read! #(activity/read! %1 scope %2 1)
        page (read! ports nil)
        context (assoc (select-keys scope [:caller :authorization :principal])
                       :stream (assoc (select-keys a ["tenantId" "operationId"]) "version" "1.0"))
        token (get page "nextCursor")
        next-page (read! ports token)
        end (get next-page "nextCursor")]
    (is (string? token))
    (is (string? (cursor/issue custody context 1)))
    (doseq [key [:environment :tenant]]
      (let [other (assoc scope key (random-uuid))]
        (is (= :invalid (activity/read! (assoc ports :load! (constantly [])) other
                                        (get (read! (assoc ports :load! (constantly [])) nil) "nextCursor") 1)))))
    (is (= (str (:environment scope)) (get page "environmentId")))
    (is (= [(select-keys a ["eventId" "operationId" "occurredAt" "type"])] (get page "events")))
    (is (= [(get c "eventId")] (mapv #(get % "eventId") (get next-page "events"))))
    (is (= [] (get (read! ports end) "events")))
    (is (nil? (cursor/verify custody context token)))
    (is (= :invalid (read! ports (cursor/issue custody context 1))))
    (is (= :invalid (read! ports (str token "="))))
    (is (= :invalid (read! (assoc ports :custody (signing/memory-custody)) token)))
    (doseq [updated [(assoc scope :session (random-uuid)) (assoc scope :principal (random-uuid))
                     (assoc scope :caller "other") (assoc scope :authorization (apply str (repeat 64 "c")))]]
      (is (= :invalid (activity/read! ports updated token 1))))
    (swap! rows conj (record-for 6))
    (is (= 1 (count (get (read! ports end) "events"))))
    (is (= :invalid (read! (assoc ports :event! (constantly :allow)) end)))
    (reset! rows [c])
    (is (= :invalid (read! ports token)))
    (doseq [bad [[a a] [(dissoc a "environmentId")] [a (assoc b "tenantId" (str (random-uuid)))]
                 [a (assoc c "environmentId" (str (random-uuid)))] [a (dissoc c "payload")]]]
      (reset! rows bad)
      (is (= :unavailable (read! ports nil))))))

(deftest ^{:stratum 2} withdraw-before-and-during-read
  (let [rows [(record-for 1) (record-for 2)]
        allowed (atom :deny)
        calls (atom 0)
        ports {:scan-limit 8 :custody (signing/memory-custody) :load! (fn [_] (swap! calls inc) rows)
               :environment! (fn [_] @allowed) :event! (constantly :allow)}
        read! #(activity/read! % scope nil 2)]
    (is (= :not-found (read! ports)))
    (reset! allowed :indeterminate)
    (is (= :unavailable (read! ports)))
    (is (zero? @calls))
    (reset! allowed :allow)
    (is (= :unavailable (read! (assoc ports :event! (fn [_ row] (when (= row (first rows)) :allow))))))
    (is (= :not-found (read! (assoc ports :event! (fn [_ _] (reset! allowed :deny) :allow)))))))

(deftest ^{:stratum 2} bounded-and-fail-closed
  (let [events [(record-for 1) (record-for 2)]
        ports {:scan-limit 2 :custody (signing/memory-custody) :load! (constantly events)
               :environment! (constantly :allow) :event! (constantly :allow)}
        read! #(activity/read! % scope nil 1)
        token (get (read! ports) "nextCursor")
        down (reify protocol/KeyCustody
               (key-id [_] nil) (sign [_ _] nil) (verify [_ _ _] (anomaly/anomaly :unavailable "offline" {})))]
    (doseq [bad [nil 1 0 -1 2.0]]
      (is (= :unavailable (read! (assoc ports :scan-limit bad)))))
    (doseq [bad [nil 0 33 -1 1.5]]
      (is (= :unavailable (activity/read! ports scope nil bad))))
    (doseq [bad [nil {} (assoc scope :extra true) (dissoc scope :caller)]]
      (is (= :unavailable (activity/read! ports bad nil 1))))
    (is (= :unavailable (read! (dissoc ports :custody))))
    (is (= :unavailable (read! (sorted-map "wrong" true))))
    (is (= :unavailable (read! (into (sorted-map) ports))))
    (is (= :unavailable (read! (assoc ports :custody down))))
    (is (= :unavailable (activity/read! (assoc ports :custody down) scope token 1)))
    (is (= :unavailable (read! (assoc ports :load! (fn [_] (throw (java.io.IOException.)))))))))
