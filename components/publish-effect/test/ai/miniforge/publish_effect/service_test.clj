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
(ns ai.miniforge.publish-effect.service-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.publish-effect.fixtures :refer [target write]]
   [ai.miniforge.publish-effect.service :as service]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} answering
  "A service that gives `answer` to everything, or does it when it is a
   function."
  [answer]
  (let [f (if (fn? answer) answer (constantly answer))]
    {:write! f :find-operation f :revision f}))

(def ^{:stratum 0} ^:private no-answer
  "What is no answer about a write, by what is wrong with it."
  {"nothing"       nil
   "no status"     {:operation/target-revision "8"}
   "another status" {:operation/status :queued}
   "an anomaly"    (anomaly/anomaly :timeout "no answer in 30 s" {})
   "a throw"       (fn [_] (throw (ex-info "connection reset" {})))})

(def ^{:stratum 0} ^:private payload-hash (:operation/payload-hash (write)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-only-the-service-settles-a-write
  (is (= {:effect/outcome  :succeeded
          :effect/observed {:operation/status :applied :operation/target-revision "8"}}
         (service/write-report (answering {:operation/status          :applied
                                           :operation/target-revision "8"
                                           :session/token             "not kept"})
                               (write))))
  (is (= {:effect/outcome :failed :effect/failure "quota"}
         (service/write-report (answering {:operation/status :refused :operation/error "quota"}) (write))))
  (doseq [[why answer] no-answer]
    (testing why
      (let [{:effect/keys [outcome failure]} (service/write-report (answering answer) (write))]
        (is (= :unknown-outcome outcome))
        (is (not (str/blank? failure)))))))

(deftest ^{:stratum 1} test-a-target-that-moved
  (is (nil? (service/moved (answering "7") (write))))
  (is (nil? (service/moved (answering #(throw (ex-info "not asked" {:target %})))
                           (assoc (write) :operation/target-revision nil))))
  (doseq [answer ["8" nil 7 (get no-answer "an anomaly") (get no-answer "a throw")]]
    (is (str/includes? (service/moved (answering answer) (write)) target))))

(deftest ^{:stratum 1} test-what-became-of-a-key
  (doseq [[answer matched?] [[{:operation/status :absent} false]
                             [{:operation/status :applied :operation/payload-hash payload-hash} true]
                             [{:operation/status :applied :operation/payload-hash "another"} false]]]
    (is (= {:effect/observed answer :effect/matched? matched?}
           (service/observation (answering answer) (write) payload-hash))))
  (doseq [[why answer] (assoc no-answer "applied, with no hash" {:operation/status :applied})]
    (testing why
      (is (= :unavailable (:anomaly/type (service/observation (answering answer) (write) payload-hash)))))))

(deftest ^{:stratum 1} test-an-attempt-that-was-stopped
  (let [report #(service/late-report (answering %) (write) "The target moved.")]
    (is (= {:effect/outcome :failed :effect/failure "The target moved."} (report {:operation/status :absent})))
    (is (= :failed (:effect/outcome (report {:operation/status :applied :operation/payload-hash "another"}))))
    (is (= :succeeded (:effect/outcome (report {:operation/status :applied :operation/payload-hash payload-hash}))))
    (let [{:effect/keys [outcome failure]} (report nil)]
      (is (= :unknown-outcome outcome))
      (is (str/starts-with? failure "The target moved.")))))

(deftest ^{:stratum 1} test-an-interrupt-is-left-for-the-caller
  (let [interrupted (answering (fn [_] (throw (InterruptedException.))))]
    (doseq [ask [#(service/write-report interrupted (write))
                 #(service/moved interrupted (write))
                 #(service/observation interrupted (write) payload-hash)]]
      (ask)
      (is (true? (Thread/interrupted))))))

(comment
  (service/moved (answering "8") (write)))
