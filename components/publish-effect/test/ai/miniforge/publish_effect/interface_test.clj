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
(ns ai.miniforge.publish-effect.interface-test
  (:require
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory now payload target write writer]]
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   (java.time LocalDate)))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private proposal
  "What the writer's write proposes, as an authority is asked for it."
  (let [{:operation/keys [key payload-hash]} (write)]
    {:workflow-run/id         (:run-id writer)
     :publish/tenant-id       (:tenant-id writer)
     :publish/stage-id        (:stage-id writer)
     :publish/operation-key   key
     :publish/target          target
     :publish/target-revision "7"
     :publish/payload-hash    payload-hash}))

(deftest ^{:stratum 0} test-a-key-names-who-writes-what-where
  (let [key-of (fn [identity content] (:operation/key (write content identity)))
        key    (key-of {} payload)]
    (is (= key (key-of {} {:title "other content"})))
    (doseq [other [{:tenant-id (random-uuid)} {:run-id (random-uuid)} {:stage-id (random-uuid)}
                   {:target "handbook/travel"} {:target-revision "8"} {:target-revision nil}]]
      (is (not= key (key-of other payload)) (pr-str other)))
    (testing "an earlier write gives its own"
      (is (= key (key-of {:run-id (random-uuid) :key key} payload))))))

(deftest ^{:stratum 0} test-a-write-that-cannot-be-named-is-refused
  (doseq [operation [(write {} {:target " "})
                     (write {} {:target nil})
                     (write {} {:target-revision ""})
                     (write {:on (LocalDate/of 2026 12 14)})
                     (write {:title (Object.)})]]
    (is (= :invalid-input (:anomaly/type operation)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-local-authority-grants-one-write
  (let [{:keys [authorize! current-grant]} (publish-effect/local-authority (new-directory))
        effect-id (random-uuid)
        {:keys [grant-id envelope]} (authorize! effect-id proposal now)
        allows?   (fn [scope]
                    (grant/authorized? (grant/authorize (current-grant grant-id)
                                                        {:effect/scope (assoc scope :effect/id effect-id)
                                                         :usage/count  1}
                                                        now)))]
    (is (allows? proposal))
    (is (not (allows? (assoc proposal :publish/target "handbook/travel"))))
    (testing "with a decision that the write's commit accepts"
      (let [directory (new-directory)]
        (fx/propose! directory
                     {:effect-id    effect-id
                      :effect-class :effect/publish
                      :grant-id     grant-id
                      :envelope-id  (:envelope/id envelope)
                      :envelope     envelope
                      :proposal     proposal}
                     now)
        (is (= :succeeded
               (:effect/state (fx/commit-current! directory effect-id grant-id current-grant (constantly now)
                                                  (constantly {:effect/outcome :succeeded})))))))
    (testing "a write that is not named in full gets no grant"
      (is (= :invalid-input (:anomaly/type (authorize! (random-uuid) (dissoc proposal :publish/target) now)))))))

(comment
  (in-own-directory test-the-local-authority-grants-one-write))
