;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.launch-queue-integration-test
  (:require [ai.miniforge.file-durability.boundary.launch-ticket :as ticket]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [ai.miniforge.file-durability.record-call-fixtures :as fixture]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [clojure.test :refer [deftest is use-fixtures]]
            [slingshot.slingshot :refer [try+]]))

(use-fixtures :each qualification/with-lifetimes!)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reserve! [directory id]
  (let [root (qualification/qualify! directory)
        request (record/request :reserve {:record/id id})]
    (is (= :created (:record/status (durability/operate-record! root request fixture/budget))))
    (partial durability/with-current-record! root id fixture/budget (ref false))))

(defn- ^{:stratum 0} observe-queue! [other-id waiting await! turn]
  (when (= other-id (:id turn)) (deliver waiting true))
  (await! turn))

(defn- ^{:stratum 0} hold! [entered release]
  (deliver entered true)
  (fixture/await-signal release))

(defn- ^{:stratum 0} check-next! [submit! waiting release]
  (let [prepared (promise)
        prepare! (fn [reply] (deliver prepared true) (constantly (:record/status reply)))
        pending (future (submit! prepare!))]
    (try+
      (is (= true (fixture/await-signal waiting)))
      (is (not (realized? prepared)))
      (deliver release :released)
      (is (= :observed (fixture/await-signal pending)))
      (finally (deliver release :released) (future-cancel pending)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-roots! [left right]
  (let [other-id (str (random-uuid))
        first! (reserve! left record/id)
        second! (reserve! right other-id)
        entered (promise)
        release (promise)
        waiting (promise)
        owner (future (first! (constantly (partial hold! entered release))))]
    (try+
      (is (= true (fixture/await-signal entered)))
      (with-redefs [ticket/await! (partial observe-queue! other-id waiting ticket/await!)]
        (check-next! second! waiting release))
      (is (= :released (fixture/await-signal owner)))
      (finally (deliver release :released) (future-cancel owner)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-distinct-runs-in-separate-roots-get-ordered-turns
  (support/with-root #(support/with-root (partial check-roots! %))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.launch-queue-integration-test))
