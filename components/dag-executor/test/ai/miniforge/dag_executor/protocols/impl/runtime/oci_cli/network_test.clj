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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network-test
  "The isolated per-capsule network's create and label-checked removal
   (N11-delta-2 §5.8.2, §5.8.9), with the runtime CLI stubbed."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(defn- ^{:stratum 0} run
  "Calls `f` with the runtime CLI answering each argv from `answers` (a fn of
   the argv). Returns `[result argvs]`."
  [answers f]
  (let [calls (atom [])]
    (with-redefs [oci-run/run-runtime-timed (fn [_ms _d & args]
                                              (swap! calls conj (vec args))
                                              (merge {:exit 0 :out "" :err ""} (answers (vec args))))]
      [(f) @calls])))

(deftest ^{:stratum 0} the-network-is-named-for-the-capsule
  (is (= "miniforge-task-0123abcd-net" (network/network-name-for "miniforge-task-0123abcd"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} only-a-runtime-that-advertises-isolation-can-have-one
  (is (result/ok? (network/check-isolated podman)))
  (let [r (network/check-isolated (descriptor/make-descriptor {:runtime-kind :docker}))]
    (is (= :egress/capability-missing (get-in r [:error :code])))))

(deftest ^{:stratum 1} create-uses-the-registry-options-and-the-ownership-label
  (let [[r [argv]] (run (constantly {}) #(network/create-network! podman "n1" "attempt-1"))]
    (is (result/ok? r))
    (is (= ["network" "create" "--opt" "isolate=strict"
            "--label" "ai.miniforge.launch-attempt=attempt-1" "n1"]
           argv))))

(deftest ^{:stratum 1} removal-checks-the-label-and-never-forces
  (testing "a network this attempt owns is removed without -f"
    (let [[r calls] (run (fn [argv] (if (= "ls" (second argv)) {:out "n1\n"} {}))
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= {:released? true} (result/unwrap r)))
      (is (= ["network" "rm" "n1"] (last calls)))))
  (testing "a network with the name but another owner stays, and counts as gone"
    (let [[r calls] (run (fn [argv] (if (= "ls" (second argv)) {:out ""} {}))
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= {:released? true} (result/unwrap r)))
      (is (not-any? #(= "rm" (second %)) calls))))
  (testing "a network still in use fails release, naming its containers"
    (let [[r] (run (fn [argv]
                     (case (second argv)
                       "ls"      {:out "n1\n"}
                       "rm"      {:exit 2 :err "network is being used"}
                       "inspect" {:out "other-capsule "}))
                   #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-in-use (get-in r [:error :code])))
      (is (= ["other-capsule"] (get-in r [:error :data :containers])))))
  (testing "a runtime that cannot list fails release rather than guessing"
    (let [[r calls] (run (constantly {:exit 125}) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (= 1 (count calls))))))
