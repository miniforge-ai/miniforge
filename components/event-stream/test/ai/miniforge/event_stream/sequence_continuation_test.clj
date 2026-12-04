;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.sequence-continuation-test
  "A resumed run continues the sequence numbers its earlier processes
   published (N3 §3.21)."
  (:require [ai.miniforge.event-stream.interface :as es]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-resumed-run-continues-after-its-persisted-events
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)]
    (testing "after the highest number, in any order, duplicates included"
      (is (= 3 (es/continue-sequence! stream wf-id
                                      [{:event/sequence-number 0} {:event/sequence-number 2}
                                       {:event/sequence-number 1} {:event/sequence-number 0}]))))
    (testing "the next event takes that number"
      (is (= 3 (:event/sequence-number (es/phase-started stream wf-id :implement)))))
    (testing "another run on the stream keeps its own sequence"
      (is (= 0 (:event/sequence-number (es/workflow-started stream (random-uuid))))))))

(deftest ^{:stratum 0} a-run-without-persisted-numbers-starts-at-zero
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)]
    (is (= 0 (es/continue-sequence! stream wf-id nil)))
    (is (= 0 (es/continue-sequence! stream wf-id [{:event/type :workflow/started}
                                                  {:event/sequence-number "7"}])))
    (is (= 0 (:event/sequence-number (es/workflow-started stream wf-id))))))

(deftest ^{:stratum 0} the-stream-counter-is-never-lowered
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)
        built-on-this-stream 5]
    (dotimes [_ built-on-this-stream] (es/phase-started stream wf-id :plan))
    (is (= built-on-this-stream (es/continue-sequence! stream wf-id [{:event/sequence-number 1}])))
    (is (= built-on-this-stream (:event/sequence-number (es/phase-completed stream wf-id :plan))))))

(comment ::sequence-continuation)
