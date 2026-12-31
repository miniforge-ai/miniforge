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
(ns ai.miniforge.sandbox-lifecycle.action-result-checks
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as request]
   [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observation [id {:keys [lease operation-id action request digest correlation]}]
  (let [copy? (= :sandbox/clone action)
        fresh (assoc lease :lease/task-id (random-uuid) :lease/run-id (random-uuid)
                     :lease/environment-uid "new" :lease/generation 1)]
    {:operation operation-id :attempt correlation :digest digest :source id
     :target (if copy? (str (:lease/task-id fresh)) id)
     :lease (if copy? fresh lease)
     :project (when copy? (get-in request [:body "arguments" "destinationProject"]))
     :verifier (random-uuid) :evidence (random-uuid) :status (if copy? :passed :failed)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} complete! [ports journal row item page!]
  (let [op (:operation-id item)
        id (str (get-in row [:object :id]))
        proof (observation id item)
        copy? (= :sandbox/clone (:action item))
        run! (fn [config step observed]
               (let [observe! (fn [original] (when (= original item) observed))]
                 (request/complete! (assoc config :observe-result! observe!) journal row op step)))
        advance #(run! ports % proof)]
    (is (nil? (advance :finish)))
    (is (nil? (advance :observe)))
    (doseq [invalid [nil (assoc proof :extra true) (assoc proof :operation (random-uuid))
                     (assoc proof :attempt (random-uuid)) (assoc proof :digest "other")
                     (assoc proof :source (str (random-uuid))) (assoc proof :status :unknown)
                     (assoc proof :project "wrong") (assoc proof :target (str (random-uuid)))
                     (assoc-in proof [:lease :lease/tenant-id] (random-uuid))]]
      (is (nil? (run! ports :begin invalid))))
    (let [current (get-in ports [:actor :clock])
          calls (atom 0)
          backwards #(if (<= (swap! calls inc) 2) (.plusSeconds (current) 1) (current))
          grant (atom :allow)
          withdrawn (assoc ports :approve! (fn [& _] @grant)
                           :observe-result! (fn [_] (reset! grant :deny) proof))]
      (is (nil? (request/complete! withdrawn journal row op :begin)))
      (is (nil? (run! (assoc-in ports [:actor :clock] backwards) :begin proof)))
      (reset! calls 0)
      (let [late #(if (< (swap! calls inc) 5) (current) (.plusSeconds (current) 8640000))]
        (is (nil? (run! (assoc-in ports [:actor :clock] late) :begin proof)))))
    (is (= 2 (count (:events (page!)))))
    (is (= 3 (advance :begin)))
    (is (= 3 (advance :begin)))
    (is (nil? (advance :finish)))
    (is (nil? (request/claim! ports journal row op)))
    (is (nil? (run! ports :observe (update proof :status {:passed :failed :failed :passed}))))
    (when copy?
      (is (nil? (run! ports :observe (assoc-in proof [:lease :lease/run-id] (random-uuid)))))
      (is (nil? (run! ports :observe (assoc-in proof [:lease :lease/environment-uid] "reused")))))
    (is (= 4 (advance :observe)))
    (is (nil? (run! ports :finish (assoc proof :evidence (random-uuid)))))
    (is (nil? (run! (assoc ports :approve! (constantly :deny)) :finish proof)))
    (is (= 4 (count (:events (page!)))))
    (is (= 5 (advance :finish)))
    (is (= 5 (advance :finish)))
    (is (nil? (advance :observe)))
    (let [events (:events (page!))]
      (is (= 5 (count events)))
      (is (= (if copy? "ready" "failed") (get-in events [4 "payload" "to"])))
      (is (= (str (:evidence proof)) (get-in events [3 "payload" "evidenceRef"])))
      (doseq [event (drop 2 events)]
        (is (= (:target proof) (get event "environmentId")))
        (is (= (when copy? id) (get event "sourceEnvironmentId")))))))

(comment (complete! {} {} nil nil nil))
