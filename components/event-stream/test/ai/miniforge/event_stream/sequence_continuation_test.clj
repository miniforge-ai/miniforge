;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.sequence-continuation-test
  "A resumed run continues the sequence numbers its earlier processes
   published (N3 §3.21)."
  (:require [ai.miniforge.event-stream.interface :as es]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} saved-event
  "An event of run `wf-id` as `es/read-workflow-events-by-id` returns it
   from disk, numbered `sequence-number`."
  [wf-id sequence-number]
  {:event/type :workflow/phase-started
   :event/id (random-uuid)
   :workflow/id wf-id
   :event/sequence-number sequence-number})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-resumed-run-continues-after-its-persisted-events
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)]
    (testing "after the highest number, in any order, duplicates included"
      (is (= 3 (es/continue-sequence! stream wf-id (map (partial saved-event wf-id) [0 2 1 0])))))
    (testing "the next event takes that number"
      (is (= 3 (:event/sequence-number (es/phase-started stream wf-id :implement)))))
    (testing "another run on the stream keeps its own sequence"
      (is (= 0 (:event/sequence-number (es/workflow-started stream (random-uuid))))))))

(deftest ^{:stratum 1} a-run-without-persisted-numbers-starts-at-zero
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)]
    (is (= 0 (es/continue-sequence! stream wf-id nil)))
    (testing "an event with no number, and one whose number is not an integer, are ignored"
      (is (= 0 (es/continue-sequence! stream wf-id
                                      [(dissoc (saved-event wf-id 0) :event/sequence-number)
                                       (saved-event wf-id "7")]))))
    (is (= 0 (:event/sequence-number (es/workflow-started stream wf-id))))))

(deftest ^{:stratum 1} the-stream-counter-is-never-lowered
  (let [stream (es/create-event-stream {:sinks []})
        wf-id (random-uuid)
        built-on-this-stream 5]
    (dotimes [_ built-on-this-stream] (es/phase-started stream wf-id :plan))
    (is (= built-on-this-stream (es/continue-sequence! stream wf-id [(saved-event wf-id 1)])))
    (is (= built-on-this-stream (:event/sequence-number (es/phase-completed stream wf-id :plan))))))

(comment ::sequence-continuation)
