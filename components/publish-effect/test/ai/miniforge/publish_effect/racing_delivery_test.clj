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
  "What else happens while a write is delivered: an earlier attempt arrives
   late, another delivery of the same write starts, or a grant is revoked."
  (:require
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory now payload write]]
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [ai.miniforge.publish-effect.service-fixtures
    :refer [documents effects losing-answers records refusing service silent unreachable]]
   [clojure.string :as str]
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

(defn- ^{:stratum 1} revoking
  "`effects`, whose grants are in directory `grants`, and `service`, when each
   grant is revoked while the revision is read."
  [effects service grants]
  (let [issued (atom nil)]
    [(update effects :authorize! (fn [authorize!] (fn [& args] (reset! issued (apply authorize! args)))))
     (before service :revision #(grant/revoke-stored! grants (:grant-id @issued) :revocation/operator now))]))

(deftest ^{:stratum 1} test-a-first-attempt-asks-for-no-earlier-one
  (is (= :refused (status (effects)
                          (assoc (service (documents)) :revision (constantly "8") :find-operation unreachable)
                          (write)))))

(deftest ^{:stratum 1} test-an-interrupted-write-leaves-the-interrupt
  (let [ended (status (effects)
                      (assoc (service (documents)) :write! (fn [_] (throw (InterruptedException.))))
                      (write))]
    (is (= [:unknown true] [ended (Thread/interrupted)]))))

(deftest ^{:stratum 1} test-one-delivery-of-a-key-at-a-time
  (doseq [[why other expected] [["the same write" (write) :unknown]
                                ["a later run that goes on with it"
                                 (write payload {:run-id (random-uuid) :key (:operation/key (write))}) :unknown]
                                ["another write" (write payload {:target "handbook/travel" :target-revision nil}) :applied]]
          during               [:revision :write!]]
    (testing (str why " starts during " during)
      (let [docs    (documents)
            known   (effects)
            reach   (service docs)
            overlap (atom nil)]
        (is (= :applied (status known (before reach during #(reset! overlap (status known reach other))) (write))))
        (is (= expected @overlap))
        (is (= (if (= :applied expected) 2 1) (:requests @docs)))
        (is (= :applied (status known reach other)) "it finds the write once the first one has ended")))))

(deftest ^{:stratum 1} test-a-key-that-another-process-delivers
  (let [docs  (documents)
        known (effects)
        busy  (fx/with-record-lock (:directory known) (:operation/key (write))
                                   #(publish-effect/deliver! known (service docs) (write)))]
    (is (= :unknown (:operation/status busy)))
    (is (str/includes? (:operation/error busy) "another delivery of it is under way"))
    (is (= 0 (:requests @docs)))
    (is (= :applied (status known (service docs) (write))))))

(deftest ^{:stratum 1} test-an-attempt-that-is-settled-while-it-is-sent
  (doseq [[observed expected] {{:operation/status :applied} :applied, {:operation/status :absent} :unknown}]
    (let [docs    (documents)
          known   (effects)
          settle! #(fx/reconcile! (:directory known)
                                  (first (fx/list-records (:directory known)))
                                  (constantly {:effect/observed observed :effect/matched? (= :applied expected)})
                                  now)]
      (is (= expected (status known (before (service docs) :write! settle!) (write))))
      (is (= :applied (status known (service docs) (write)))))))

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-write-that-arrives-late-is-found
  (doseq [[whose late asked expected] [["ours" (write) identity :applied]
                                       ["ours, and the service no longer says" (write) silent :unknown]
                                       ["another's" (write payload {:stage-id (random-uuid)}) identity :refused]]
          [why stop left]             [["the target moves" (fn [effects service _] [effects service]) :failed]
                                       ["the grant is revoked" revoking :failed]
                                       ["the grant is gone"
                                        (fn [effects service _] [(assoc effects :current-grant (constantly nil)) service])
                                        :proposed]]]
    (testing (str why " once the service has said that it has no such write, and one arrives that is " whose)
      (let [docs    (documents)
            grants  (new-directory)
            known   (merge (effects) (publish-effect/local-authority grants))
            reach   (service docs)
            now-on  (atom reach)
            arrive! #(do ((:write! reach) late) (swap! now-on asked))
            later   (assoc (before reach :revision arrive!) :find-operation #((:find-operation @now-on) %))]
        (status known (assoc reach :write! unreachable) (write))
        (let [[effects service] (stop known later grants)]
          (is (= expected (status effects service (write)))))
        (is (= [left :reconciled] (records known)))
        (is (= 1 (:requests @docs)))
        (when (= :unknown expected)
          (is (= :applied (status known reach (write))) "and it is asked again later"))))))

(comment
  (status (effects) (service (documents)) (write)))
