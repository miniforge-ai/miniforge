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
(ns ai.miniforge.relation-checker.activation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.relation-checker.fixtures :as fixture]
   [ai.miniforge.relation-checker.interface :as checker]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} reject-invalid-activation
  (doseq [[problem invalid]
          {:floating (assoc-in fixture/policy [:sets fixture/developer :includes] #{[:roles/reader :latest]})
           :missing (update fixture/policy :sets dissoc fixture/reader)
           :cycle (assoc-in fixture/policy [:sets fixture/reader :includes] #{fixture/developer})
           :wrong-kind (assoc-in fixture/policy [:sets fixture/reader :kind] :sandbox/project)
           :unknown-kind (assoc-in fixture/policy [:sets fixture/reader :kind] :job/run)
           :wrong-action (assoc-in fixture/policy [:sets fixture/reader :allow] #{:sandbox/create})
           :unknown-binding (assoc-in fixture/policy [:bindings [fixture/tenant fixture/issuer "dev"] 0 :set] [:roles/reader 2])
           :no-scope (assoc-in fixture/policy [:bindings [fixture/tenant fixture/issuer "dev"] 0 :project] nil)
           :restriction (assoc-in fixture/policy [:sets fixture/reader :except] :weekends)
           :malformed (assoc fixture/policy :bindings {[:bad " " "dev"] {}})
           :depth (assoc-in fixture/policy [:limits :depth] 1)
           :work (assoc-in fixture/policy [:limits :work] 1)}]
    (testing (name problem)
      (is (anomaly/anomaly? (checker/activate invalid)))))
  (is (fn? (checker/activate fixture/policy))))

(deftest ^{:stratum 0} includes-cannot-remove-creator-restriction
  (let [wider (assoc-in fixture/policy [:sets fixture/reader :allow] #{:sandbox/exec})]
    (is (anomaly/anomaly? (checker/activate wider)))))

(deftest ^{:stratum 0} bound-each-group-and-charge-every-binding
  (let [a {:project fixture/project :set fixture/developer}
        b (assoc a :object (random-uuid))
        c (assoc a :object (random-uuid))
        path [:bindings [fixture/tenant fixture/issuer "dev"]]
        policy (assoc-in fixture/policy path [a b])]
    (doseq [bad [[] [a a] [a b c] [a (dissoc b :project)] [a (assoc b :set [:roles/missing 1])]]]
      (is (anomaly/anomaly? (checker/activate (assoc-in fixture/policy path bad)))))
    ;; Three visits in round one and two in round two, plus both bindings.
    (is (anomaly/anomaly? (checker/activate (assoc-in policy [:limits :work] 6))))
    (is (fn? (checker/activate (assoc-in policy [:limits :work] 7))))))

(deftest ^{:stratum 0} identify-publisher-errors-without-returning-assignments
  (let [binding [:bindings [fixture/tenant fixture/issuer "dev"]]
        policy fixture/policy
        missing [:roles/missing 4]
        project {:kind :sandbox/project :includes #{} :allow #{} :deny #{} :own #{}}
        location {:group-index 0 :binding-index 0}
        include [:sets fixture/reader :includes]]
    (doseq [[invalid diagnostic]
            [[(update policy :sets dissoc fixture/reader) {:reason :missing-pin :pin fixture/reader}]
             [(assoc-in policy include #{fixture/developer}) {:reason :cycle}]
             [(assoc-in policy include #{fixture/reader fixture/developer missing})
              {:reason :limit :limit :fan-out :pin fixture/reader}]
             [(assoc-in policy [:sets fixture/reader] project)
              {:reason :incompatible-kind :pin fixture/reader :included-by fixture/developer}]
             [(-> policy (assoc-in [:sets fixture/developer] project)
                  (assoc-in (into binding [0 :object]) (random-uuid)))
              (assoc location :reason :invalid-binding :pin fixture/developer)]
             [(assoc-in policy [:limits :depth] 1) {:reason :limit :limit :depth}]
             [(assoc-in policy [:limits :work] 3) {:reason :limit :limit :work}]
             [(assoc-in policy [:limits :work] 0) {:reason :invalid-limit :limit :work}]
             [(assoc-in policy [:sets fixture/reader :allow] #{:sandbox/create})
              {:reason :invalid-action :pin fixture/reader}]
             [(assoc-in policy [:sets fixture/reader :allow] #{:sandbox/exec})
              {:reason :creator-widening :pin fixture/developer}]
             [(assoc-in policy (into binding [0 :set]) missing)
              (assoc location :reason :missing-pin :pin missing)]
             [(assoc-in policy (into binding [0 :project]) nil) (assoc location :reason :invalid-binding)]
             [(assoc-in policy [:bindings [fixture/tenant fixture/issuer "second"]]
                        [{:project fixture/project :set fixture/reader} {:project nil :set fixture/developer}])
              {:reason :invalid-binding :group-index 1 :binding-index 1}]
             [(update-in policy binding #(conj % (first %))) {:reason :duplicate-binding :group-index 0}]
             [(assoc-in policy binding (vec (repeat 3 (first (get-in policy binding)))))
              {:reason :limit :limit :fan-out :group-index 0}]
             [(assoc-in policy [:sets fixture/reader :unexpected] "private") {:reason :invalid-set :pin fixture/reader}]
             [nil {:reason :invalid-policy}]]]
      (let [failure (checker/activate invalid)]
        (is (= :invalid-input (:anomaly/type failure)))
        (is (= diagnostic (select-keys (:anomaly/data failure) (keys diagnostic))))
        (is (not-any? #{fixture/tenant fixture/project fixture/issuer "dev" "private"}
                      (tree-seq coll? seq failure)))))))
