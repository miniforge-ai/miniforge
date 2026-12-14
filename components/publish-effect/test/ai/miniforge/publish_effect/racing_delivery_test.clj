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
(ns ai.miniforge.publish-effect.racing-delivery-test
  "Deliveries of one write that overlap: an earlier attempt that arrives
   late, two that start at once, and what changes while one waits."
  (:require
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory now payload write]]
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [ai.miniforge.publish-effect.service-fixtures
    :refer [documents effects losing-answers records refusing service silent unreachable]]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} status [effects service operation]
  (:operation/status (publish-effect/deliver! effects service operation)))

(defn- ^{:stratum 0} before
  "`service`, which first does `f` when it is asked for what is under `k`."
  [service k f]
  (update service k (fn [ask] (fn [& args] (f) (apply ask args)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-first-attempt-asks-for-no-earlier-one
  (is (= :refused (status (effects)
                          (assoc (service (documents)) :revision (constantly "8") :find-operation unreachable)
                          (write)))))

(deftest ^{:stratum 1} test-an-interrupted-write-leaves-the-interrupt
  (let [ended (status (effects)
                      (assoc (service (documents)) :write! (fn [_] (throw (InterruptedException.))))
                      (write))]
    (is (= [:unknown true] [ended (Thread/interrupted)]))))

(deftest ^{:stratum 1} test-a-write-that-arrives-late-is-found
  (doseq [[why late asked expected states]
          [["it is ours" #((:write! %) (write)) identity :applied [:reconciled :succeeded]]
           ["it is ours, and the service no longer says" #((:write! %) (write)) silent :unknown
            [:reconciled :unknown-outcome]]
           ["it is another's" #((:write! %) (write {:title "Leave" :days 30} {:run-id (random-uuid)})) identity
            :refused [:failed :reconciled]]]]
    (testing (str "the target moves after the service had no write with the key, and " why)
      (let [docs  (documents)
            known (effects)
            reach (service docs)
            moved (atom reach)]
        (status known (assoc reach :write! unreachable) (write))
        (is (= expected
               (status known
                       (-> reach
                           (before :revision #(do (late reach) (swap! moved asked)))
                           (assoc :find-operation (fn [key] ((:find-operation @moved) key))))
                       (write))))
        (is (= states (records known)))
        (is (= 1 (count (:applied @docs))))
        (when (= :unknown expected)
          (is (= :applied (status known reach (write))) "and it is asked again later"))))))

(deftest ^{:stratum 1} test-two-that-start-at-once
  (doseq [[why other expected] [["the same write" (write) :applied]
                                ["other content" (write {:title "Leave" :days 30}) :conflict]]]
    (testing why
      (let [docs    (documents)
            known   (effects)
            first!  (fn [& _] (publish-effect/deliver! known (losing-answers (service docs)) other))
            overrun (update known :authorize! (fn [authorize!] (fn [& args] (first!) (apply authorize! args))))]
        (is (= expected (status overrun (service docs) (write))))
        (is (= 1 (:requests @docs)) "only the first one is sent")
        (is (= 1 (count (records known))))))))

(deftest ^{:stratum 1} test-one-that-another-goes-on-with
  (doseq [[why first-try] {"and finds it applied"   losing-answers
                           "and sends it once more" #(assoc % :write! unreachable)}]
    (testing (str "another process settles the open attempt first, " why)
      (let [docs  (documents)
            known (effects)
            reach (service docs)
            other #(status known (losing-answers reach) (write))]
        (status known (first-try reach) (write))
        (is (= :applied (status known (before reach :find-operation other) (write))))
        (is (= 1 (:requests @docs)))))))

(deftest ^{:stratum 1} test-a-grant-revoked-while-the-revision-is-read
  (let [docs   (documents)
        grants (new-directory)
        known  (merge (effects) (publish-effect/local-authority grants))
        issued (atom nil)
        known  (update known :authorize! (fn [authorize!] (fn [& args] (reset! issued (apply authorize! args)))))
        revoke #(grant/revoke-stored! grants (:grant-id @issued) :revocation/operator now)]
    (is (= :refused (status known (before (service docs) :revision revoke) (write))))
    (is (= 0 (:requests @docs)))))

(deftest ^{:stratum 1} test-an-earlier-key-is-for-the-same-write
  (doseq [[earlier reach] {"applied" identity, "open" losing-answers, "refused" #(refusing % "quota")}
          [why change]    {"tenant" {:tenant-id (random-uuid)} "revision" {:target-revision "8"}
                           "target" {:target "handbook/travel"}}]
    (testing (str "an earlier write that is " earlier ", and another " why)
      (let [docs  (documents)
            known (effects)
            key   (:operation/key (publish-effect/deliver! known (reach (service docs)) (write)))
            sent  (:requests @docs)]
        (is (= :conflict (status known (silent (service docs)) (write payload (assoc change :key key)))))
        (is (= :conflict (status known (service docs) (write payload (assoc change :key key)))))
        (is (= sent (:requests @docs)))))))

(comment
  (status (effects) (service (documents)) (write)))
