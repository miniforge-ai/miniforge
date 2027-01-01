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
(ns ai.miniforge.agent-environment-kubernetes.confirmed-input-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.process :as process]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exchange! [greeting check!]
  (let [script "printf '%s' $1; cat"
        child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" script "fixture" greeting]))
        input {:confirm! check! :supply! (constantly "sample")}
        limits {:max-bytes 128 :deadline-ms 1500 :grace-ms 100}]
    (process/awaited child input limits)))

(deftest ^{:stratum 0} test-setup-cannot-restart-an-expired-operation
  (doseq [input [nil "sample" {:confirm! (constantly true) :supply! (constantly "sample")}]]
    (let [child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" "printf '!'; cat"]))
          limits {:max-bytes 128 :deadline-ms 1500 :deadline-nanos (dec (System/nanoTime)) :grace-ms 100}]
      (is (= :timed-out (:outcome (process/awaited child input limits))))
      (is (not (.isAlive child))))))

(deftest ^{:stratum 0} test-diagnostics-before-the-marker
  (doseq [limit [262145 128]]
    (let [script "printf '%262144s' x >&2; printf '!'; cat"
          child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" script]))
          input {:confirm! (constantly true) :supply! (constantly "sample")}
          limits {:max-bytes limit :deadline-ms 3000 :grace-ms 100}
          result (process/awaited child input limits)]
      (if (= 128 limit)
        (is (= :overflowed (:outcome result)))
        (is (= [:exited 0 "ok\nsample" 262144]
               [(:outcome result) (:exit result) (:out result) (count (:err result))])))
      (is (not (.isAlive child))))))

(deftest ^{:stratum 0} test-overflow-stops-guarded-input
  ;; Keep the child alive while the drain reports overflow, as during stop grace.
  (doseq [[stage expected] [[:waiting []] [:checking [:check]] [:supplying [:check :supply]]]]
    (let [child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" "printf '!'; cat"]))
          overflow (atom (= stage :waiting))
          calls (atom [])
          input {:confirm! #(do (swap! calls conj :check) (reset! overflow (= stage :checking)) true)
                 :supply! #(do (swap! calls conj :supply) (reset! overflow true) "sample")}
          limits {:max-bytes 512 :deadline-ms 1500 :grace-ms 100}
          drain! subprocess/drain-stream
          stdout (.getInputStream child)]
      (with-redefs [subprocess/overflowed? (fn [_] @overflow)
                    subprocess/drain-stream (fn [stream opts]
                                              (when (identical? stdout stream) (swap! calls conj :released))
                                              (drain! stream opts))]
        (is (= :overflowed (:outcome (process/awaited child input limits))))
        (is (= expected @calls))
        (is (not (.isAlive child)))))))

(deftest ^{:stratum 0} test-no-pending-private-write-for-a-stalled-reader
  (let [script "printf '!'; sleep 2; cat"
        child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" script]))
        input {:confirm! (constantly true) :supply! (constantly (.repeat "x" 262144))}
        limits {:max-bytes 100 :deadline-ms 500 :grace-ms 100}]
    (is (= :unconfirmed (:outcome (process/awaited child input limits))))
    (is (not (.isAlive child))))
  (doseq [[size expected] [[509 :exited] [510 :unconfirmed]]]
    (let [child (.start (ProcessBuilder. ^java.util.List ["sh" "-c" "printf '!'; cat"]))
          input {:confirm! (constantly true) :supply! (constantly (.repeat "x" size))}
          limits {:max-bytes 512 :deadline-ms 1500 :grace-ms 100}]
      (is (= expected (:outcome (process/awaited child input limits)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-hold-input-until-the-open-channel-is-confirmed
  (testing "the same open connection"
    (let [checks (atom 0)
          allow! #(do (swap! checks inc) true)]
      (is (= :unconfirmed (:outcome (exchange! "X" allow!))))
      (is (zero? @checks))
      (is (= :unconfirmed (:outcome (exchange! "!" (constantly false)))))
      (is (= :unconfirmed (:outcome (exchange! "!" (constantly :allow)))))
      (is (= :unconfirmed (:outcome (exchange! "!" #(throw (ex-info "unavailable" {}))))))
      (is (= {:outcome :exited :exit 0 :out "ok\nsample" :err ""} (exchange! "!" allow!)))
      (is (= 1 @checks)))))
