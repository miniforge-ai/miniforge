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
(ns ai.miniforge.pipeline-run-store.transition-test
  "A run's state through every change, with no store behind it."
  (:require
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.pipeline-run-store.run-fixtures
    :refer [at child-of-extract finish later new-run stage-id start]]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} statuses
  "{stage-name status} for every stage of `state`."
  [state]
  (into {} (map (juxt :stage/name :stage/status)) (vals (:run/stages state))))

(defn- ^{:stratum 0} reason [refused]
  [(:anomaly/type refused) (get-in refused [:anomaly/data :refusal/reason])])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-run-from-its-first-stage-to-its-end
  (let [begun    (new-run)
        running  (start begun (stage-id "Extract"))
        done     (reduce #(-> %1 (start (stage-id %2)) (finish (stage-id %2) :succeeded))
                         begun ["Extract" "Check" "Publish"])
        ended    (run-store/end-run done {:status :completed :at later})]
    (is (every? (partial m/validate run-store/RunState) [begun running done ended]))
    (is (= {"Extract" :pending "Check" :pending "Publish" :pending} (statuses begun)))
    (is (= {"Extract" :running "Check" :pending "Publish" :pending} (statuses running)))
    (is (= [{:attempt/number 1 :attempt/epoch 1 :attempt/repeatable? true :attempt/started-at at}]
           (get-in running [:run/stages (stage-id "Extract") :stage/attempts])))
    (is (= (mapv stage-id ["Extract" "Check" "Publish"]) (:run/ended-stages done)))
    (is (= [:completed later] ((juxt :run/status :run/ended-at) ended)))))

(deftest ^{:stratum 1} test-a-stage-starts-only-when-it-is-ready
  (let [begun (new-run)
        ended (run-store/end-run (-> begun (start (stage-id "Extract")) (finish (stage-id "Extract") :permanent-failure))
                                 {:status :failed :at later})]
    (testing "not before the stage it depends on has completed, nor twice"
      (is (= [:conflict :state/stage-not-ready] (reason (start begun (stage-id "Check")))))
      (is (= [:conflict :state/stage-not-ready]
             (reason (-> begun (start (stage-id "Extract")) (start (stage-id "Extract")))))))
    (testing "not a stage the run does not have"
      (is (= [:conflict :state/stage-unknown] (reason (start begun (random-uuid))))))
    (testing "not in a run that has ended"
      (is (= [:conflict :state/run-ended] (reason (start ended (stage-id "Check"))))))))

(deftest ^{:stratum 1} test-a-new-owner-takes-over
  (let [take-over  #(run-store/take-over % {:pid 200 :at later})
        running    (start (new-run) (stage-id "Extract"))
        taken      (take-over running)
        publishing (-> (reduce #(-> %1 (start (stage-id %2)) (finish (stage-id %2) :succeeded))
                               (new-run) ["Extract" "Check"])
                       (start (stage-id "Publish") false))]
    (is (= {:owner/epoch 2 :owner/pid 200 :owner/claimed-at later} (:run/owner taken)))
    (testing "an interrupted attempt that is repeatable runs again, as the next attempt"
      (is (= {"Extract" :pending "Check" :pending "Publish" :pending} (statuses taken)))
      (is (= [[1 1 :interrupted] [2 2 nil]]
             (map (juxt :attempt/number :attempt/epoch :attempt/outcome)
                  (get-in (start taken (stage-id "Extract")) [:run/stages (stage-id "Extract") :stage/attempts])))))
    (testing "the earlier owner's attempt can no longer end the stage"
      (let [stale (run-store/running-attempt running (stage-id "Extract"))]
        (is (= [:conflict :state/attempt-stale]
               (reason (run-store/end-attempt taken stale {:outcome :succeeded :at later}))
               (reason (run-store/end-attempt (start taken (stage-id "Extract")) stale
                                              {:outcome :succeeded :at later}))))))
    (testing "an interrupted attempt that is not repeatable leaves its stage unknown, and stops the run"
      (is (= {"Extract" :completed "Check" :completed "Publish" :unknown} (statuses (take-over publishing))))
      (is (= {"Extract" :unknown "Check" :skipped "Publish" :skipped}
             (statuses (take-over (start (new-run) (stage-id "Extract") false))))))
    (is (every? (partial m/validate run-store/RunState) [taken (take-over publishing)]))
    (testing "a run that has ended keeps its owner"
      (is (= [:conflict :state/run-ended]
             (reason (take-over (run-store/end-run (finish running (stage-id "Extract") :cancelled)
                                                   {:status :cancelled :at later}))))))))

(deftest ^{:stratum 1} test-a-run-does-not-end-with-a-stage-open
  (doseq [open [(new-run) (start (new-run) (stage-id "Extract"))]]
    (let [refused (run-store/end-run open {:status :completed :at later})]
      (is (= [:conflict :state/run-unfinished] (reason refused))))))

(deftest ^{:stratum 1} test-a-run-completes-only-when-every-stage-did
  (let [extract (stage-id "Extract")
        stopped {:failed    (-> (new-run) (start extract) (finish extract :permanent-failure))
                 :cancelled (-> (new-run) (start extract) (finish extract :cancelled))
                 :unknown   (-> (new-run) (start extract false) (run-store/take-over {:pid 200 :at later}))}]
    (doseq [[status state] stopped]
      (testing (str "a run with a stage that is " status)
        (is (= status (get (statuses state) "Extract")))
        (is (= (repeat 2 [:conflict :state/run-unfinished])
               (map #(reason (run-store/end-run state {:status % :at later})) [:completed :partial])))
        (is (= :failed (:run/status (run-store/end-run state {:status :failed :at later}))))))))

(deftest ^{:stratum 1} test-children-join-the-run
  (let [children [(child-of-extract "Notes #1") (child-of-extract "Notes #2")]
        ids      (mapv :stage/id children)
        spawned  (-> (new-run) (start (stage-id "Extract")) (finish (stage-id "Extract") :succeeded children))]
    (is (m/validate run-store/RunState spawned))
    (testing "each keeps its definition, and depends only on its parent"
      (is (= children (map #(get-in spawned [:run/stages % :stage/definition]) ids)))
      (is (= [[(stage-id "Extract")] [(stage-id "Extract")]]
             (map #(get-in spawned [:run/stages % :stage/dependencies]) ids))))
    (testing "a stage that depends on the parent waits for them"
      (is (= [:conflict :state/stage-not-ready] (reason (start spawned (stage-id "Check")))))
      (is (= :running
             (get (statuses (-> (reduce #(-> %1 (start %2) (finish %2 :succeeded)) spawned ids)
                                (start (stage-id "Check"))))
                  "Check"))))
    (testing "a child that the run already has is refused"
      (is (= [:conflict :state/child-exists]
             (reason (-> spawned (start (first ids)) (finish (first ids) :succeeded children))))))))

(deftest ^{:stratum 1} test-a-stage-that-does-not-complete-stops-the-run
  (doseq [[outcome status] {:permanent-failure :failed :transient-failure :failed :cancelled :cancelled}]
    (is (= {"Extract" status "Check" :skipped "Publish" :skipped}
           (statuses (-> (new-run)
                         (start (stage-id "Extract"))
                         (finish (stage-id "Extract") outcome [(child-of-extract "Notes #1")])))))))

(deftest ^{:stratum 1} test-a-run-with-a-failed-stage-starts-nothing-more
  (let [children    [(child-of-extract "Notes #1") (child-of-extract "Notes #2")]
        [one other] (map :stage/id children)
        failed      (-> (new-run)
                        (start (stage-id "Extract"))
                        (finish (stage-id "Extract") :succeeded children)
                        (start one)
                        (start other)
                        (finish one :permanent-failure))]
    (testing "a stage that was running beside it, and whose owner then died, does not run again"
      (is (= {"Extract" :completed "Notes #1" :failed "Notes #2" :skipped "Check" :skipped "Publish" :skipped}
             (statuses (run-store/take-over failed {:pid 200 :at later})))))
    (testing "what that stage spawns when it succeeds is recorded, and skipped"
      (let [late     {:stage/id (random-uuid) :stage/name "Late" :stage/dependencies [other]}
            finished (finish failed other :succeeded [late])]
        (is (= [:completed :skipped] (map (statuses finished) ["Notes #2" "Late"])))
        (is (= late (get-in finished [:run/stages (:stage/id late) :stage/definition])))))))

(deftest ^{:stratum 1} test-a-failed-stage-that-is-tried-again
  (let [extract   (stage-id "Extract")
        end       (fn [state outcome]
                    (run-store/end-attempt state (run-store/running-attempt state extract)
                                           {:outcome outcome :at later :retry-at later}))
        waiting   (-> (new-run) (start extract) (end :transient-failure))
        retry-at  #(get-in % [:run/stages extract :stage/retry-at])
        restarted (start (run-store/take-over waiting {:pid 200 :at later}) extract)]
    (is (m/validate run-store/RunState waiting))
    (testing "it waits, the ones after it are not skipped, and a later owner knows until when"
      (is (= {"Extract" :pending "Check" :pending "Publish" :pending} (statuses waiting)))
      (is (= [] (:run/ended-stages waiting)))
      (is (= later (retry-at waiting) (retry-at (run-store/take-over waiting {:pid 200 :at later})))))
    (testing "once it has started, which its owner may do before that time, it waits for nothing"
      (is (.isBefore at later))
      (is (nil? (retry-at restarted)))
      (is (= [:transient-failure nil]
             (map :attempt/outcome (get-in restarted [:run/stages extract :stage/attempts])))))
    (testing "only a transient failure is tried again"
      (doseq [outcome [:succeeded :permanent-failure :cancelled]]
        (is (= [:conflict :state/not-retryable] (reason (end (start (new-run) extract) outcome))))))
    (testing "a stage that waits is skipped when another one fails, before or after it"
      (let [children    [(child-of-extract "Notes #1") (child-of-extract "Notes #2")]
            [one other] (map :stage/id children)
            both        (-> (new-run) (start extract) (finish extract :succeeded children) (start one) (start other))
            retry       #(run-store/end-attempt % (run-store/running-attempt % one)
                                                {:outcome :transient-failure :at later :retry-at later})
            fail        #(finish % other :permanent-failure)]
        (doseq [stopped [(fail (retry both)) (retry (fail both))]]
          (is (= [:skipped :failed] (map (statuses stopped) ["Notes #1" "Notes #2"])))
          (is (nil? (get-in stopped [:run/stages one :stage/retry-at]))))))))

(deftest ^{:stratum 1} test-a-stage-that-is-not-running-cannot-end
  (let [extract (stage-id "Extract")]
    (doseq [state [(new-run) (-> (new-run) (start extract) (finish extract :succeeded))]]
      (is (= [:conflict :state/attempt-stale] (reason (finish state extract :succeeded)))))))

(deftest ^{:stratum 1} test-an-attempt-belongs-to-one-execution
  (testing "two runs of one plan, each at its first attempt"
    (let [extract   (stage-id "Extract")
          [one two] (repeatedly 2 #(start (new-run) extract))
          attempt   (run-store/running-attempt one extract)]
      (is (= [:conflict :state/attempt-stale]
             (reason (run-store/end-attempt two attempt {:outcome :succeeded :at later}))))
      (is (= :completed (get (statuses (run-store/end-attempt one attempt {:outcome :succeeded :at later})) "Extract"))))))

(comment
  (statuses (new-run)))
