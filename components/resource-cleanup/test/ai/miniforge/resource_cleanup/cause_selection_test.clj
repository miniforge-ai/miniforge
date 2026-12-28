;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.cause-selection-test
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.channels ClosedByInterruptException FileLockInterruptionException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} io-failure? [failure] (instance? java.io.IOException failure))

(defn- ^{:stratum 0} thrown-on
  "What `propagate!` throws for `args`, and whether it left the thread
   interrupted; reading that clears it."
  [propagate! & args]
  (let [thrown (try+ (apply propagate! args)
                 (catch Object _ (:throwable &throw-context)))]
    [thrown (Thread/interrupted)]))

(defn- ^{:stratum 0} keeping
  "`failure`, with `other` as a suppressed failure."
  [failure other]
  (doto ^Throwable failure (.addSuppressed other)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} selection-preserves-cause-identity-and-terminates-on-cycles
  (let [cause (java.io.IOException. "fixture IO")
        wrapper (Exception. "fixture wrapper" cause)
        other (Exception. "fixture other")]
    (is (identical? cause (cleanup/find-cause io-failure? wrapper)))
    (is (nil? (cleanup/find-cause io-failure? nil)))
    (.initCause cause other)
    (.initCause other wrapper)
    (is (nil? (cleanup/find-cause (constantly false) wrapper)))))

(deftest ^{:stratum 1} what-ends-the-work-is-thrown-on-from-causes-and-suppressed-failures
  (doseq [[stop interrupted?] [[(InterruptedException. "fixture interruption") true] [(Error. "fixture fatal") false]]
          [given failure] [["itself" stop]
                           ["a cause" (ex-info "fixture wrapper" {} stop)]
                           ["suppressed" (keeping (AssertionError. "fixture assertion") stop)]
                           ["suppressed on a cause" (ex-info "fixture wrapper" {} (keeping (Exception. "fixture cause") stop))]]]
    (testing (str "given a " (.getName (class stop)) " as " given " → it is thrown on, and an interrupt stays set")
      (is (= [stop interrupted?] (thrown-on cleanup/propagate-stop! failure)))))
  (testing "given a failed assertion, a cycle or nil → nothing is thrown"
    (let [cause (Exception. "fixture cause") wrapper (Exception. "fixture wrapper" cause)]
      (.addSuppressed cause wrapper)
      (doseq [failure [(ex-info "fixture wrapper" {} (AssertionError. "fixture assertion")) wrapper nil]]
        (is (= [nil false] (thrown-on cleanup/propagate-stop! failure)))))))

(deftest ^{:stratum 1} a-thread-left-interrupted-is-an-interrupt
  (doseq [[given propagate! args] [["an ordinary failure" cleanup/propagate-stop! [(Exception. "fixture failure")]]
                                   ["no failure" cleanup/propagate-interrupt! []]]]
    (testing (str "given " given ", and the thread's flag set → an interrupt is thrown, and the flag stays set")
      (.interrupt (Thread/currentThread))
      (let [[thrown interrupted?] (apply thrown-on propagate! args)]
        (is (instance? InterruptedException thrown))
        (is interrupted?))))
  (testing "given a thread that is not interrupted → nothing is thrown"
    (is (= [nil false] (thrown-on cleanup/propagate-interrupt!)))))

(deftest ^{:stratum 1} an-interrupted-file-operation-is-an-interrupt
  (doseq [failure [(ClosedByInterruptException.) (FileLockInterruptionException.)]]
    (is (= [failure true] (thrown-on cleanup/propagate-stop! (ex-info "fixture wrapper" {} failure))))))

(comment ::shared-cause-selection)
