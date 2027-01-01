;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-test
  (:require [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.run-control-fixtures :as fixture]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} lost-reply {:anomaly/data {:launch/outcome :uncertain}})

(defn- ^{:stratum 0} unexpected! [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} fail-after-start! [failure submit!]
  (submit!)
  (throw+ failure))

(defn- ^{:stratum 0} await-then-fail! [entered finish fatal]
  (deliver entered true)
  (is (true? (deref finish fixture/wait-ms :timeout)))
  (throw+ fatal))

(defn- ^{:stratum 0} capture-fatal! [submit!]
  (try+ (submit!) nil (catch Error error error)))

(defn- ^{:stratum 0} delayed! [entered finish handle prepared]
  (is (= ::prepared prepared))
  (deliver entered true)
  (is (true? (deref finish fixture/wait-ms :timeout)))
  handle)

(defn- ^{:stratum 0} start-and-clear! [permit!]
  (try+ (launch/start! permit! #(http/start! ::prepared))
        (finally (is (Thread/interrupted)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-interrupted-caller-never-queues-a-launch
  (let [events (atom [])
        permit! (fn [submit!] (swap! events conj :queued) (submit!))]
    (with-redefs [http/start! (fn [_] (swap! events conj :started))]
      (.interrupt (Thread/currentThread))
      (is (nil? (start-and-clear! permit!)))
      (is (empty? @events)))))

(deftest ^{:stratum 1} test-fatal-start-survives-failed-permit-exit
  (let [fatal (AssertionError.)
        failure (java.io.IOException.)
        permit! (partial fail-after-start! failure)
        start! #(throw+ fatal)]
    (is (identical? fatal (capture-fatal! (partial launch/start! permit! start!))))
    (is (= [failure] (vec (.getSuppressed fatal))))))

(defn- ^{:stratum 1} interrupt-after-start! [submit!]
  (submit!)
  (.interrupt (Thread/currentThread))
  lost-reply)

(deftest ^{:stratum 1} test-unclaimed-refusal-is-not-an-uncertain-submission
  (is (nil? (launch/start! (constantly nil) unexpected!)))
  (let [handle (launch/start! (constantly lost-reply) unexpected!)]
    (is (some? handle))
    (is (nil? (launch/observe! unexpected! handle)))))

(deftest ^{:stratum 1} test-closed-or-repeated-callback-cannot-start-another-request
  (let [starts (atom 0)
        saved (promise)
        start! #(swap! starts inc)
        permit! (fn [submit!] (deliver saved submit!) (submit!) (submit!))]
    (is (= 1 (launch/start! permit! start!)))
    (is (nil? ((deref saved fixture/wait-ms unexpected!))))
    (is (= 1 @starts)))
  (let [saved (promise)]
    (is (nil? (launch/start! #(do (deliver saved %) nil) unexpected!)))
    (is (nil? ((deref saved fixture/wait-ms unexpected!))))))

(defn- ^{:stratum 1} lose-reply! [sender entered submit!]
  (reset! sender (future (submit!)))
  (is (true? (deref entered fixture/wait-ms :timeout)))
  lost-reply)

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-late-error-remains-with-the-sender
  (let [entered (promise) finish (promise) sender (atom nil)
        fatal (AssertionError.)
        start! (partial await-then-fail! entered finish fatal)
        permit! #(lose-reply! sender entered (partial capture-fatal! %))]
    (try+
      (let [result (launch/start! permit! start!)]
        (is (some? result))
        (is (nil? (launch/observe! unexpected! result)))
        (deliver finish true)
        (is (identical? fatal (deref @sender fixture/wait-ms :timeout))))
      (finally
        (deliver finish true)
        (when-let [work @sender] (future-cancel work))))))

(deftest ^{:stratum 2} test-late-transport-is-released-once-after-an-uncertain-reply
  (let [entered (promise) finish (promise) sender (atom nil)
        released (atom []) pending (Object.)
        guard! (partial lose-reply! sender entered)]
    (with-redefs [http/start! (partial delayed! entered finish {::http/pending pending})
                  transport/release! #(swap! released conj %)]
      (try+
        (let [result (launch/start! guard! #(http/start! ::prepared))]
          (is (some? result))
          (is (nil? (launch/observe! unexpected! result)))
          (is (empty? @released))
          (deliver finish true)
          (is (not= :timeout (deref @sender fixture/wait-ms :timeout)))
          (is (= [pending] @released)))
        (finally
          (deliver finish true)
          (when-let [work @sender] (future-cancel work)))))))

(deftest ^{:stratum 2} test-interrupt-cannot-lose-an-already-owned-handle
  (let [handle {::http/pending (Object.)}]
    (with-redefs [http/start! (constantly handle) transport/release! unexpected!]
      (let [result (start-and-clear! interrupt-after-start!)]
        (is (identical? handle (launch/observe! identity result)))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-launch-test))
