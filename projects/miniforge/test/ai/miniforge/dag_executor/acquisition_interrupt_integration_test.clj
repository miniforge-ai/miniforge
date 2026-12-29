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
(ns ai.miniforge.dag-executor.acquisition-interrupt-integration-test
  "An interrupt of the thread waiting in `with-acquisition-timeout`: the
   body is cancelled, its result reaches exactly one of the caller and
   `abandon!`, and the caller keeps its interrupt flag. It starts a real
   `/bin/sleep` and runs 50 thread races, so it is a project test."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as oci-acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private body-start-wait-ms
  "How long a test waits for the body to start, the caller to finish, or
   `abandon!` to be called: far longer than a thread takes under load."
  2000)

;; How long the body's command would run if nothing stopped it.
(def ^{:stratum 0} ^:private uncancelled-command-seconds 10)

(defn- ^{:stratum 0} timed-from-held
  "FUT, with a timed deref that first waits up to WAIT-MS for HELD. A
   deadline the caller's timed wait sets then starts once the body is
   held, however late the body's thread runs."
  [fut held wait-ms]
  (reify
    clojure.lang.IDeref
    (deref [_] (deref fut))
    clojure.lang.IBlockingDeref
    (deref [_ ms timeout-value]
      (deref held wait-ms nil)
      (deref fut ms timeout-value))
    java.util.concurrent.Future
    (cancel [_ interrupt?] (.cancel ^java.util.concurrent.Future fut interrupt?))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} interrupted-caller
  "Run `with-acquisition-timeout` with BODY-FN on a thread of its own,
   interrupt that thread once STARTED is delivered, and return what that
   thread caught and whether its interrupt flag was set after."
  [started body-fn abandon!]
  (let [caught (promise)
        caller (Thread. (fn []
                          (try+ (oci-acq/with-acquisition-timeout 60000 body-fn abandon!)
                                (deliver caught [nil false])
                                (catch Object _
                                  (deliver caught [(:throwable &throw-context)
                                                   (.isInterrupted (Thread/currentThread))])))))]
    (.start caller)
    (deref started body-start-wait-ms nil)
    (.interrupt caller)
    (deref caught body-start-wait-ms [:no-result false])))

(defn- ^{:stratum 1} interrupted-as-the-body-returns
  "Run `with-acquisition-timeout` on a thread of its own with a body that
   interrupts that thread, waits until it has taken the interrupt or the
   body is cancelled, and returns RESULT. Returns {:got [:returned value]
   or [:interrupted flag-set?], :abandoned every value abandon! was given,
   :cancelled? true when the caller cancelled the body (it changed the
   state first)}."
  [result]
  (let [caller-of (promise)
        got       (promise)
        abandoned (promise)
        given     (atom [])
        cancels   (atom 0)
        cancel    future-cancel
        body      (fn []
                    (let [^Thread caller @caller-of
                          until (+ (System/nanoTime) (* body-start-wait-ms 1000000))]
                      (.interrupt caller)
                      (while (and (.isInterrupted caller) (not (.isInterrupted (Thread/currentThread)))
                                  (< (System/nanoTime) until)))
                      result))
        abandon!  (fn [r] (swap! given conj r) (deliver abandoned true))
        caller    (Thread. (fn []
                             (try+ (deliver got [:returned (oci-acq/with-acquisition-timeout 60000 body abandon!)])
                                   (catch InterruptedException _
                                     (deliver got [:interrupted (.isInterrupted (Thread/currentThread))])))))]
    (with-redefs [future-cancel (fn [f] (swap! cancels inc) (cancel f))]
      (deliver caller-of caller)
      (.start caller)
      (let [outcome (deref got body-start-wait-ms [:no-result])]
        (when (= :interrupted (first outcome)) (deref abandoned body-start-wait-ms nil))
        {:got outcome :abandoned @given :cancelled? (pos? @cancels)}))))

(defn- ^{:stratum 1} held-after-finishing
  "Run `with-acquisition-timeout` with TIMEOUT-MS on a thread of its own,
   with a body that returns RESULT and a future that is held from
   completing once the body has returned and its result is recorded. The
   caller's timed wait starts only then (`timed-from-held`), so TIMEOUT-MS
   passes after the body has finished. Once it is held, (act caller) runs. Returns {:got [:returned value] or
   [:thrown throwable flag-set?], [:no-result] when the caller has not
   ended within `body-start-wait-ms`, and :abandoned, every value
   abandon! was given}. The future is released after, and is held three
   times that long at most, so a caller that waits for it does not end in
   time."
  [timeout-ms result abandon! act]
  (let [held    (promise)
        release (promise)
        got     (promise)
        given   (atom [])
        calls   (atom 0)
        start   future-call
        caller  (Thread. (fn []
                           (try+ (deliver got [:returned (oci-acq/with-acquisition-timeout
                                                           timeout-ms (constantly result)
                                                           #(do (swap! given conj %) (abandon! %)))])
                                 (catch Object _
                                   (deliver got [:thrown (:throwable &throw-context)
                                                 (.isInterrupted (Thread/currentThread))])))))]
    ;; Only the first future, the body's, is held; `without-interrupt`'s run free.
    (with-redefs [future-call (fn [f]
                                (if (= 1 (swap! calls inc))
                                  (timed-from-held (start (fn [] (let [v (f)]
                                                                   (deliver held true)
                                                                   (deref release (* 3 body-start-wait-ms) nil)
                                                                   v)))
                                                   held (* 3 body-start-wait-ms))
                                  (start f)))]
      (.start caller)
      (deref held body-start-wait-ms nil)
      (act caller)
      (let [outcome (deref got body-start-wait-ms [:no-result])]
        (deliver release true)
        {:got outcome :abandoned @given}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon
  (testing "given the caller interrupted while the body runs a runtime command → InterruptedException with the
            flag set, the command stopped, and the body's late result handed to abandon!"
    (let [started   (promise)
          abandoned (promise)
          sleep     (descriptor/make-descriptor {:executable "/bin/sleep"})
          [thrown flag] (interrupted-caller
                         started
                         (fn []
                           (deliver started true)
                           (let [t0 (System/nanoTime)
                                 r  (oci-run/run-runtime-timed nil sleep (str uncancelled-command-seconds))]
                             (assoc r :ms (quot (- (System/nanoTime) t0) 1000000))))
                         #(deliver abandoned %))
          late      (deref abandoned (* 2 uncancelled-command-seconds 1000) :not-abandoned)]
      (is (instance? InterruptedException thrown))
      (is (true? flag))
      (is (= 130 (:exit late)))
      (is (< (:ms late 0) (* 1000 (dec uncancelled-command-seconds))))))
  (testing "given the caller interrupted while a body that ignores interrupts runs → the ok result it returns
            later handed to abandon!"
    (let [started   (promise)
          abandoned (promise)
          late      {:ok? true :data {:environment-id "late"}}
          [thrown flag] (interrupted-caller
                         started
                         (fn []
                           (deliver started true)
                           (try+ (Thread/sleep 5000) (catch InterruptedException _))
                           late)
                         #(deliver abandoned %))]
      (is (instance? InterruptedException thrown))
      (is (true? flag))
      (is (= late (deref abandoned 5000 :not-abandoned)))))
  (testing "given the caller interrupted as the body returns, 50 times → the result reaches exactly one of the
            caller and abandon!, and a caller that got the InterruptedException has its flag set"
    (let [late {:ok? true :data {:environment-id "raced"}}]
      (dotimes [_ 50]
        (let [{:keys [got abandoned] :as run} (interrupted-as-the-body-returns late)]
          (is (case (first got)
                :returned    (and (= late (second got)) (empty? abandoned))
                :interrupted (and (true? (second got)) (= [late] abandoned))
                false)
              (pr-str run)))))))

(deftest ^{:stratum 2} test-a-body-that-has-finished-is-not-waited-for-again
  (let [done {:ok? true :data {:environment-id "done"}}]
    (testing "given the deadline passing after the body has finished but before its future completes → the
              caller gets the body's result at once, and abandon! is not called"
      (is (= {:got [:returned done] :abandoned []}
             (held-after-finishing 20 done (constantly nil) (constantly nil)))))
    (testing "given the caller interrupted after the body has finished but before its future completes →
              InterruptedException with the flag set, and the result handed to abandon! at once"
      (let [{[kind thrown flag] :got abandoned :abandoned}
            (held-after-finishing 60000 done (constantly nil) #(.interrupt ^Thread %))]
        (is (= :thrown kind))
        (is (instance? InterruptedException thrown))
        (is (true? flag))
        (is (= [done] abandoned))))
    (testing "given the same, with an abandon! that throws → InterruptedException with the flag set, and that
              throw suppressed on it"
      (let [boom (ex-info "abandon boom" {})
            {[kind thrown flag] :got abandoned :abandoned}
            (held-after-finishing 60000 done (fn [_] (throw boom)) #(.interrupt ^Thread %))]
        (is (= :thrown kind))
        (is (instance? InterruptedException thrown))
        (is (true? flag))
        (is (some #{boom} (some-> ^Throwable thrown .getSuppressed)))
        (is (= [done] abandoned))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.acquisition-interrupt-integration-test)
  :leave-this-here)
