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
(ns ai.miniforge.publish-effect.delivery-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory payload target write writer]]
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [ai.miniforge.publish-effect.service-fixtures
    :refer [documents effects losing-answers records refusing service silent unreachable]]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} status [effects service operation]
  (:operation/status (publish-effect/deliver! effects service operation)))

(defn- ^{:stratum 0} requests
  "How many writes `documents` got, and the target's revision."
  [documents]
  ((juxt :requests #(get-in % [:revisions target])) @documents))

(deftest ^{:stratum 0} test-the-intent-is-on-disk-before-the-write
  (let [known (effects)
        seen  (atom nil)
        spy   (assoc (service (documents)) :write! (fn [_]
                                                     (reset! seen (fx/list-records (:directory known)))
                                                     {:operation/status :applied}))
        wanted (write)]
    (publish-effect/deliver! known spy wanted)
    (let [[{:effect/keys [state proposal grant-id]} & others] @seen]
      (is (nil? others))
      (is (= :committing state))
      (is (some? grant-id))
      (is (= {:workflow-run/id         (:run-id writer)
              :publish/tenant-id       (:tenant-id writer)
              :publish/stage-id        (:stage-id writer)
              :publish/operation-key   (:operation/key wanted)
              :publish/target          target
              :publish/target-revision "7"
              :publish/payload-hash    (:operation/payload-hash wanted)}
             proposal)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-write-is-made-once
  (let [docs  (documents)
        known (effects)]
    (is (= {:operation/key (:operation/key (write)) :operation/status :applied}
           (publish-effect/deliver! known (service docs) (write))))
    (testing "delivered again, with the revision that the first write gave the target"
      (is (= :applied (status known (service docs) (write))))
      (is (= :applied (status known (silent (service docs)) (write))) "the record says so without the service")
      (is (= [1 8] (requests docs)))
      (is (= [:succeeded] (records known))))))

(deftest ^{:stratum 1} test-a-lost-answer-is-asked-for
  (let [docs  (documents)
        known (effects)
        key   (:operation/key (write))]
    (is (= {:operation/key key :operation/status :unknown :operation/error "connection reset"}
           (publish-effect/deliver! known (losing-answers (service docs)) (write))))
    (is (= [:unknown-outcome] (records known)))
    (testing "a later run that goes on with the write finds it and makes no other"
      (is (= :applied (status known (service docs) (write payload {:run-id (random-uuid) :key key}))))
      (is (= [1 8] (requests docs)))
      (is (= [:reconciled] (records known))))))

(deftest ^{:stratum 1} test-a-write-the-service-never-got-is-sent-under-the-same-key
  (let [docs  (documents)
        known (effects)]
    (is (= :unknown (status known (assoc (service docs) :write! unreachable) (write))))
    (is (= [0 7] (requests docs)))
    (is (= :applied (status known (service docs) (write))))
    (is (= [1 8] (requests docs)))
    (is (= [(:operation/key (write))] (keys (:applied @docs))))
    (is (= [:reconciled :succeeded] (records known)))))

(deftest ^{:stratum 1} test-an-outcome-nobody-can-tell-stays-open
  (let [docs  (documents)
        known (effects)]
    (status known (losing-answers (service docs)) (write))
    (doseq [[why unable] {"says nothing"       (silent (service docs))
                          "cannot be reached"  (assoc (service docs) :find-operation unreachable)
                          "gives no status"    (assoc (service docs) :find-operation (constantly nil))
                          "gives no hash"      (assoc (service docs) :find-operation
                                                      (constantly {:operation/status :applied}))}]
      (testing (str "the service " why)
        (is (= :unknown (status known unable (write))))
        (is (= [1 8] (requests docs)))
        (is (= [:unknown-outcome] (records known)))))
    (is (= :applied (status known (service docs) (write))))))

(deftest ^{:stratum 1} test-a-key-is-for-one-payload
  (let [docs  (documents)
        known (effects)
        other (write {:title "Leave" :days 30})]
    (doseq [[why before] {"was applied"                  (service docs)
                          "was applied, and nobody knew" (losing-answers (service (documents)))
                          "was refused"                  (refusing (service docs) nil)}]
      (testing (str "the first payload " why)
        (let [known (effects)]
          (status known before (write))
          (reset! docs @(documents))
          (is (= :conflict (status known (service docs) other)))
          (is (= [0 7] (requests docs))))))
    (testing "the service holds another payload under the key than the one that was sent"
      (status known (losing-answers (service docs)) (write))
      (swap! docs update :applied update-vals (constantly "another hash"))
      (is (= :conflict (status known (service docs) (write)))))))

(deftest ^{:stratum 1} test-what-the-service-refuses-may-be-sent-again
  (let [docs  (documents)
        known (effects)
        full  (refusing (service docs) "quota")]
    (is (= {:operation/status :refused :operation/error "quota"}
           (dissoc (publish-effect/deliver! known full (write)) :operation/key)))
    (testing "but not before it says that it has no such write"
      (is (= :unknown (status known (silent (service docs)) (write))))
      (is (= [:failed] (records known))))
    (is (= :applied (status known (service docs) (write))))
    (is (= [:failed :succeeded] (records known)))))

(deftest ^{:stratum 1} test-an-answer-that-cannot-be-recorded
  (let [docs  (documents)
        known (effects)
        reach (service docs)
        vague (update reach :write! #(comp (fn [answer] (assoc answer :operation/target-revision (Object.))) %))]
    (is (= :unknown (status known vague (write))))
    (is (= [:committing] (records known)))
    (is (= :applied (status known reach (write))) "the service still has it")
    (is (= [1 8] (requests docs)))))

(deftest ^{:stratum 1} test-nothing-is-sent-without-records
  (let [docs  (documents)
        known (assoc (effects) :directory "/dev/null/effects")
        ended (publish-effect/deliver! known (service docs) (write))]
    (is (= :unknown (:operation/status ended)) "an earlier attempt may be on record there")
    (is (string? (:operation/error ended)))
    (is (= [0 7] (requests docs)))))

(deftest ^{:stratum 1} test-nothing-is-sent-once-a-check-fails
  (doseq [[why change] {"the target moved"           [:service {:revision (constantly "8")}]
                        "the target is gone"         [:service {:revision (constantly nil)}]
                        "the revision is not known"  [:service {:revision unreachable}]
                        "another process owns the run" [:effects {:owner? (constantly false)}]
                        "the grant is gone"          [:effects {:current-grant (constantly nil)}]
                        "the write is not allowed"
                        [:effects {:authorize! (constantly (anomaly/anomaly :unauthorized "not by you" {}))}]}]
    (testing why
      (let [docs    (documents)
            [on with] change
            known   (cond-> (effects) (= :effects on) (merge with))
            reached (cond-> (service docs) (= :service on) (merge with))
            ended   (publish-effect/deliver! known reached (write))]
        (is (= :refused (:operation/status ended)))
        (is (string? (:operation/error ended)))
        (is (= [0 7] (requests docs)))))))

(deftest ^{:stratum 1} test-a-revoked-grant-stops-the-write-it-was-for
  (let [docs      (documents)
        grants    (new-directory)
        authority (publish-effect/local-authority grants)
        revoking  (fn [effect-id proposal at]
                    (let [allowed ((:authorize! authority) effect-id proposal at)]
                      (grant/revoke-stored! grants (:grant-id allowed) :revocation/operator at)
                      allowed))
        known     (merge (effects) authority)]
    (is (= :refused (status (assoc known :authorize! revoking) (service docs) (write))))
    (is (= [0 7] (requests docs)))
    (testing "a new grant allows the next attempt"
      (is (= :applied (status known (service docs) (write))))
      (is (= [:failed :succeeded] (records known))))))

(deftest ^{:stratum 1} test-an-interrupt-is-left-for-the-caller
  (let [docs  (documents)
        known (effects)]
    (status known (losing-answers (service docs)) (write))
    (let [ended (status known (assoc (service docs) :find-operation (fn [_] (throw (InterruptedException.)))) (write))
          flag  (Thread/interrupted)]
      (is (= :unknown ended))
      (is (true? flag)))))

(deftest ^{:stratum 1} test-a-later-attempt-whose-record-is-damaged
  (let [docs   (documents)
        known  (effects)
        ids    #(set (map :effect/id (fx/list-records (:directory known))))
        refuse #(status known (refusing (service docs) "quota") (write))
        _      (refuse)
        before (ids)
        _      (refuse)
        later  (first (remove before (ids)))]
    (spit (io/file (:directory known) (str later ".edn")) "{:effect/id")
    (is (= :unknown (status known (service docs) (write))) "what it was to write cannot be read")
    (is (= [0 7] (requests docs)))))

(deftest ^{:stratum 1} test-a-write-whose-record-was-lost
  (let [docs (documents)]
    (status (effects) (service docs) (write))
    (testing "an empty store, after the write moved the target"
      (is (= :applied (status (effects) (service docs) (write))))
      (is (= :unknown (status (effects) (silent (service docs)) (write))) "nobody can say that it was refused")
      (is (= [1 8] (requests docs))))))

(deftest ^{:stratum 1} test-an-earlier-write-without-a-record-is-not-sent
  (let [docs (documents)]
    (is (= :unknown (status (effects) (service docs) (write payload {:key (random-uuid)}))))
    (is (= [0 7] (requests docs)))))

(comment
  (status (effects) (service (documents)) (write)))
