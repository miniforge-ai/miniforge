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
(ns ai.miniforge.sandbox.completion-integration-test
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-http.completion :as completion]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.verification-store :as verification-store]
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} start! [{:keys [control spec state events verified snapshot! advance!]}]
  (is (nil? (advance! control :begin)))
  (is (empty? @(:calls state)))
  (is (nil? (baseline/deliver! control spec)))
  (is (= [:seed] @(:calls state)))
  (is (= 4 (count (events))))
  (is (nil? (advance! control :observe)))
  (is (nil? (advance! control :finish)))
  (is (= 4 (count (events))))
  (is (nil? @verified))
  (doseq [bad [{:operationId (str (random-uuid))} {:environmentId (str (random-uuid))}
               {:state "ready"} {:action "reset"} {:operationRevision 4} {:position 5}]]
    (let [altered #(merge (snapshot! %) bad)]
      (is (nil? (advance! (assoc control :snapshot! altered) :begin)))))
  (is (= 4 (count (events))))
  (is (= [:seed] @(:calls state)))
  (is (= 5 (advance! control :begin)))
  (is (= 5 (advance! control :begin)))
  (is (= 5 (count (events)))))

(defn- ^{:stratum 0} lose-lock! [{:keys [control seal! events advance!]}]
  (let [{:keys [fence ports]} control
        current! access/current!
        sealed? (atom false)
        drop? (atom false)
        check! (fn [& args]
                 (let [answer (apply current! args)]
                   (when @sealed? (reset! drop? true))
                   answer))
        clock #(do (when (compare-and-set! drop? true false) (.unlock fence)) ((:clock ports)))
        changed (-> control
                    (assoc :seal! #(do (reset! sealed? true) (seal! %1 %2)))
                    (assoc-in [:ports :clock] clock))]
    (try
      (with-redefs [access/current! check!]
        (is (nil? (advance! changed :observe)))
        (is (not (.isHeldByCurrentThread fence))))
      (finally (when-not (.isHeldByCurrentThread fence) (.lock fence))))
    (is (= 5 (count (events))))))

(defn- ^{:stratum 0} observe! [{:keys [control seal! events advance!]}]
  (doseq [bad [(constantly nil) #(assoc (seal! %1 %2) :status :unrun)
               #(assoc (seal! %1 %2) :pod (str (random-uuid))) #(assoc (seal! %1 %2) :verifier (random-uuid))
               #(assoc-in (seal! %1 %2) [:ticket :generation] 2)]]
    (is (nil? (advance! (assoc control :seal! bad) :observe))))
  (is (= 5 (count (events))))
  (let [drop! (fn [record allowed?] (seal! record allowed?) nil)]
    (is (nil? (advance! (assoc control :seal! drop!) :observe)))
    (is (= 5 (count (events)))))
  (is (= 6 (advance! control :observe)))
  (is (= 6 (advance! control :observe))))

(defn- ^{:stratum 0} finish! [{:keys [service control state events open seal! advance! evidence]}]
  (let [other (w/storage (get-in service [:ports :directory]) "other")
        wrong (assoc (open) :directory (:directory other))
        alternative (merge (open) (dissoc other :ledger))]
    (doseq [bad [wrong alternative (assoc (open) :attest! (fn [_ _] (random-uuid)))]]
      (is (nil? (advance! (assoc control :seal! (partial verification-store/seal! bad)) :finish))))
    (is (empty? (store/entries (:ledger other)))))
  (let [lost! #(do (reset! (:permission state) false) (seal! %1 %2))]
    (is (nil? (advance! (assoc control :seal! lost!) :finish)))
    (is (= 6 (count (events))))
    (reset! (:permission state) true))
  (is (nil? (advance! (assoc control :seal! #(assoc (seal! %1 %2) :evidence (random-uuid))) :finish)))
  (is (= 7 (advance! control :finish)))
  (is (= 7 (advance! control :finish)))
  (let [rows (events)]
    (is (= 7 (count rows)))
    (is (= (str evidence) (get-in rows [5 "payload" "evidenceRef"])))
    (is (= "ready" (get-in rows [6 "payload" "to"])))
    (is (= 1 (count (filter #{:seed} @(:calls state)))))))

(defn- ^{:stratum 0} attest! [evidence verified record original]
  (is (or (nil? original) (= evidence original)))
  (compare-and-set! verified nil record)
  (when (= @verified record) evidence))

(defn- ^{:stratum 0} snapshot! [service spec events operation]
  (is (= operation (get-in spec [:binding :ticket :operation])))
  (let [row ((:snapshot! service) operation)]
    (is (= (count (events)) (:position row)))
    row))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify! [service spec state events]
  (let [verified (atom nil)
        verifier (random-uuid)
        evidence (random-uuid)
        location (w/storage (get-in service [:ports :directory]) "verification")
        custody (get-in service [:journal :custody])
        attest (partial attest! evidence verified)
        open (fn [] (assoc (dissoc location :ledger) :custody custody :attest! attest))
        seal! (fn [record create?] (verification-store/seal! (open) record create?))
        snapshot (partial snapshot! service spec events)
        control (assoc service :snapshot! snapshot :verifier verifier :seal! seal!)
        session {:control control :spec spec :service service :state state :events events
                 :verified verified :evidence evidence :snapshot! snapshot :open open :seal! seal!
                 :advance! (fn [cfg step] (completion/record! cfg spec step))}]
    (start! session)
    (lose-lock! session)
    (observe! session)
    (finish! session)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-confirm-evidence-after-reopening-the-store
  (fixtures/exercise! verify!))

(comment (test-confirm-evidence-after-reopening-the-store))
