;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.launch-exclusion-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.execution-grant.interface :as grant]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms
  "Bound a failed coordination point even on a loaded runner."
  10000)

(def ^{:stratum 0 :private true} observation-ms
  "Allow the caller and competing writer to return early if exclusion is broken."
  200)

(defn- ^{:stratum 0} signals []
  {:entered (promise) :release (promise) :withdrawn (promise)
   :worker (promise) :finished (promise) :storage (Object.)})

(defn- ^{:stratum 0} until [p limit]
  (deref p limit ::timeout))

(defn- ^{:stratum 0} withdraw! [reason limit]
  (case reason
    :timeout (deref (promise) 0 :withdrawn)
    :interrupt (do
                 (.interrupt (Thread/currentThread))
                 (try+
                   (deref (promise) limit :missed)
                   (catch InterruptedException _
                     (.interrupt (Thread/currentThread))
                     :withdrawn)))))

(deftest ^{:stratum 0 :integration true} callbacks-retained-after-return-cannot-use-storage
  (let [late (atom nil)
        calls (atom [])]
    (with-redefs [grant/with-run-attempt! (fn [_ _ _ prepare] (reset! late prepare) :withdrawn)]
      (is (= :withdrawn (exclusion/invoke! nil nil nil #(swap! calls conj :prepared))))
      (is (anomaly/anomaly? (@late))))
    (with-redefs [grant/with-run-attempt! (fn [_ _ _ prepare] (reset! late (prepare)) :uncertain)]
      (is (= :uncertain (exclusion/invoke! nil nil nil (constantly #(swap! calls conj :started)))))
      (is (anomaly/anomaly? (@late))))
    (is (empty? @calls))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} return-early! [{:keys [entered worker withdrawn]} reason stage _ _ _ prepare]
  (deliver worker (future
                    (let [handoff (prepare)]
                      (when (= :handoff stage) (handoff)))))
  (is (= :entered (until entered timeout-ms)))
  (let [result (withdraw! reason timeout-ms)]
    (deliver withdrawn result)
    result))

(defn- ^{:stratum 1} block! [{:keys [entered release finished]}]
  (deliver entered :entered)
  (is (= :release (until release timeout-ms)))
  (deliver finished :finished)
  (constantly :sent))

(deftest ^{:stratum 1 :integration true} critical-callback-failures-reach-the-waiting-caller
  (doseq [stage [:prepare :handoff] cause [(Error.) (InterruptedException.)]]
    (let [fail! #(throw (java.io.IOException. ^Throwable cause))
          prepare (if (= stage :prepare) fail! (constantly fail!))
          submit! (fn [_ _ _ check!]
                    (let [worker (future (let [start! (check!)] (if (fn? start!) (start!) start!)))]
                      (try+ (until worker timeout-ms) (finally (future-cancel worker)))))
          result (try+
                   (with-redefs [grant/with-run-attempt! submit!]
                     (exclusion/invoke! nil nil nil prepare))
                   (catch Throwable thrown thrown))
          interrupted? (Thread/interrupted)]
      (is (identical? cause result))
      (is (= (instance? InterruptedException cause) interrupted?)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} early-return-keeps-the-writer-out-until-the-worker-leaves
  (doseq [reason [:timeout :interrupt] stage [:prepare :handoff]]
    (let [{:keys [storage withdrawn release finished worker] :as state} (signals)
          blocked (partial block! state)
          prepare (if (= :handoff stage) (constantly blocked) blocked)]
      (with-redefs [grant/with-run-attempt! (partial return-early! state reason stage)]
        (let [caller (future
                       (locking storage
                         [(exclusion/invoke! nil nil nil prepare) (Thread/interrupted)]))]
          (try+
            (is (= :withdrawn (until withdrawn timeout-ms)))
            (let [writer (future (locking storage (realized? finished)))]
              (is (= ::blocked (deref writer observation-ms ::blocked)))
              (deliver release :release)
              (is (= [:withdrawn (= :interrupt reason)] (until caller timeout-ms)))
              (is (true? (until writer timeout-ms)))
              (is (not= ::timeout (until (until worker timeout-ms) timeout-ms))))
            (finally (deliver release :release))))))))

(comment ::no-sleeps-or-provider-waits)
