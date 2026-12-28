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
(ns ai.miniforge.publish-effect.racing-delivery-integration-test
  "What else happens while a write is delivered: an earlier attempt arrives
   late, another delivery of the same write starts, another process holds
   the key, or somebody else settles the attempt."
  (:require
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory now payload target write]]
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [ai.miniforge.publish-effect.messages :as msg]
   [ai.miniforge.publish-effect.service-fixtures :refer [documents effects records service silent status unreachable]]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private target-moved
  "What a delivery says once a late write has moved the target on from revision 7, which its own write expects."
  (msg/t :write/target-moved {:target target :found 8 :expected 7}))

(def ^{:stratum 0} ^:private grant-inactive
  "The outcome a revoked grant has when it is checked again, as the refusal names it."
  (name :inactive))

(def ^{:stratum 0} ^:private nothing-attempted
  "How effect-transaction, whose wording this is, ends its refusal when no grant can be read."
  "no effect was attempted")

(defn- ^{:stratum 0} before
  "`service`, which first does `f` when it is asked for what is under `k`."
  [service k f]
  (update service k (fn [ask] (fn [& args] (f) (apply ask args)))))

(defn- ^{:stratum 0} interrupted! [_operation]
  (throw (InterruptedException.)))

(defn- ^{:stratum 0} later-run
  "The write a later run makes when it goes on with `operation`."
  [operation]
  (write payload {:run-id (random-uuid) :key (:operation/key operation)}))

(defn- ^{:stratum 0} elsewhere
  "A write of the same payload to another target, which nothing has written."
  []
  (write payload {:target "handbook/travel" :target-revision nil}))

(defn- ^{:stratum 0} settle!
  "Settle the one attempt `known` has on record, as somebody else would who
   asked the service and was told `observed`."
  [known observed]
  (let [attempt  (first (fx/list-records (:directory known)))
        matched? (= :applied (:operation/status observed))]
    (fx/reconcile! (:directory known) attempt (constantly {:effect/observed observed :effect/matched? matched?}) now)))

(defn- ^{:stratum 0} noting!
  "The grant `authorize!` gives for `args`, also put into the atom `issued`."
  [issued authorize! & args]
  (reset! issued (apply authorize! args)))

(defn- ^{:stratum 0} unchanged [effects service _grants]
  [effects service])

(defn- ^{:stratum 0} without-grant [effects service _grants]
  [(assoc effects :current-grant (constantly nil)) service])

(deftest ^{:stratum 0} test-a-key-that-another-process-delivers
  (testing "another process holds the key's lock → unknown, nothing is sent, and the write goes through afterwards"
    (let [docs    (documents)
          known   (effects)
          deliver #(publish-effect/deliver! known (service docs) (write))
          busy    (fx/with-record-lock (:directory known) (:operation/key (write)) deliver)]
      (is (= :unknown (:operation/status busy)))
      (is (str/includes? (:operation/error busy) (msg/t :operation/busy)))
      (is (= 0 (:requests @docs)))
      (is (= :applied (status known (service docs) (write)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-interrupted-write-leaves-the-interrupt
  (testing "the service's write is interrupted → unknown, and the thread's interrupt flag is still set"
    (let [ended (status (effects) (assoc (service (documents)) :write! interrupted!) (write))
          flag  (Thread/interrupted)]
      (is (= :unknown ended))
      (is (true? flag)))))

(defn- ^{:stratum 1} revoking
  "`effects`, whose grants are in the directory `grants`, and `service`, when
   each grant is revoked while the target's revision is read."
  [effects service grants]
  (let [issued  (atom nil)
        revoke! #(grant/revoke-stored! grants (:grant-id @issued) :revocation/operator now)]
    [(update effects :authorize! #(partial noting! issued %))
     (before service :revision revoke!)]))

(defn- ^{:stratum 1} with-late-arrival
  "`service`, which the write `late` reaches as the target's revision is
   read. From then on it says what became of a write as (asked service) does."
  [service late asked]
  (let [now-on  (atom service)
        arrive! #(do ((:write! service) late) (swap! now-on asked))
        find    #((:find-operation @now-on) %)]
    (assoc (before service :revision arrive!) :find-operation find)))

(deftest ^{:stratum 1} test-one-delivery-of-a-key-at-a-time
  (doseq [[why other expected requests] [["the same write" (write) :unknown 1]
                                         ["a later run that goes on with it" (later-run (write)) :unknown 1]
                                         ["another write" (elsewhere) :applied 2]]
          during                        [:revision :write!]]
    (testing (str why " starts during " during " → unknown for the same key, applied for another")
      (let [docs    (documents)
            known   (effects)
            reach   (service docs)
            overlap (atom nil)
            start!  #(reset! overlap (status known reach other))]
        (is (= :applied (status known (before reach during start!) (write))))
        (is (= expected @overlap))
        (is (= requests (:requests @docs)))
        (is (= :applied (status known reach other)) "it finds the write once the first one has ended")))))

(deftest ^{:stratum 1} test-an-attempt-that-is-settled-while-it-is-sent
  (doseq [[observed expected] [[{:operation/status :applied} :applied]
                               [{:operation/status :absent} :unknown]]]
    (testing (str "somebody else records " observed " for the attempt while its write is made → " expected)
      (let [docs  (documents)
            known (effects)
            reach (before (service docs) :write! #(settle! known observed))]
        (is (= expected (status known reach (write))))
        (is (= :applied (status known (service docs) (write))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-write-that-arrives-late-is-found
  (doseq [[whose late asked expected] [["ours" (write) identity :applied]
                                       ["ours, and the service no longer says" (write) silent :unknown]
                                       ["another's" (write payload {:stage-id (random-uuid)}) identity :refused]]
          [why stop left said]        [["the target moves" unchanged :failed target-moved]
                                       ["the grant is revoked" revoking :failed grant-inactive]
                                       ["the grant is gone" without-grant :proposed nothing-attempted]]]
    (testing (str "the service had no such write, then one arrives that is " whose ", and " why " → " expected)
      (let [docs   (documents)
            grants (new-directory)
            known  (merge (effects) (publish-effect/local-authority grants))
            reach  (service docs)
            _      (status known (assoc reach :write! unreachable) (write))
            later  (with-late-arrival reach late asked)
            [stopped-effects stopped-service] (stop known later grants)
            ended  (publish-effect/deliver! stopped-effects stopped-service (write))]
        (is (= expected (:operation/status ended)))
        (is (or (= :applied expected) (str/includes? (:operation/error ended) said)) "it says what stopped it")
        (is (= [left :reconciled] (records known)))
        (is (= 1 (:requests @docs)))))))

(deftest ^{:stratum 2} test-a-late-write-nobody-could-tell-of-is-asked-for-again
  (testing "the late write is ours and the service could not say so → a later delivery finds it, sending nothing"
    (let [docs  (documents)
          known (effects)
          reach (service docs)]
      (status known (assoc reach :write! unreachable) (write))
      (is (= :unknown (status known (with-late-arrival reach (write) silent) (write))))
      (is (= :applied (status known reach (write))))
      (is (= 1 (:requests @docs))))))
