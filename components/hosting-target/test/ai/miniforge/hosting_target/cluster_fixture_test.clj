;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-fixture-test
  "A cluster passes a check only when it passed in every run of every suite
   that has it. The suites are stand-ins here: they need a cluster."
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]
   [ai.miniforge.hosting-target.cluster-fixture :as sut]
   [ai.miniforge.hosting-target.cluster-stand-ins :as stand-ins]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} create-pod
  "A call that makes a pod, as the provider's: its arguments and input."
  [["create" "-f" "-"] "{\"kind\":\"Pod\"}"])

(defn- ^{:stratum 0} by-outcome [results]
  (update-vals (group-by :check/outcome results) #(set (map :check/id %))))

(defn- ^{:stratum 0} runs-of
  "What each run found of `check`."
  [results check]
  (set (get-in (first (filter #(= check (:check/id %)) results)) [:check/detail :check/runs])))

(defn- ^{:stratum 0} found
  "What the fixture finds of `cluster`, over stand-in suites."
  [cluster kubectl suites]
  (stand-ins/call-with kubectl suites #(sut/run {:cluster-fixture/cluster cluster})))

(deftest ^{:stratum 0} the-contract-suite-reports-the-checks-named-for-it-test
  (testing "given the provider kept in memory, whose every check runs → the suite reports each check named, and no other"
    (let [results (environment/run-conformance {:make-provider environment/fake-provider
                                                :make-partial-provider environment/fake-provider})]
      (is (= (:cluster-contract cluster-checks/suites) (map :check/id results))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-check-passes-when-it-passed-in-every-run-test
  (testing "given suites that pass at each isolation level → every check passed, and no detail repeats what a suite saw"
    (let [results (found stand-ins/cluster (stand-ins/answers) {})]
      (is (= {:check/passed (set cluster-checks/checks)} (by-outcome results)))
      (is (= (set (for [suite [:cluster-contract :cluster-egress]
                        level [:isolation/shared-kernel :isolation/dedicated-kernel]]
                    {:run/suite suite :run/scope level :check/outcome :check/passed}))
             (runs-of results :check/cleanup-confirmed)))
      (is (not (re-find #"do-not-report" (pr-str results)))))))

(deftest ^{:stratum 1} one-run-that-failed-fails-its-check-test
  (testing "given a check that fails at one level of one suite → it failed, and the detail says where"
    (let [cleanup-failed (assoc-in (stand-ins/passing :cluster-egress) [2 :check/outcome] :check/failed)
          egress (fn [{:keys [isolation]}]
                   (if (= :isolation/dedicated-kernel isolation) cleanup-failed (stand-ins/passing :cluster-egress)))
          results (found stand-ins/cluster (stand-ins/answers) {:egress egress})]
      (is (= #{:check/cleanup-confirmed} (:check/failed (by-outcome results))))
      (is (= [{:run/suite :cluster-egress :run/scope :isolation/dedicated-kernel :check/outcome :check/failed}]
             (remove #(= :check/passed (:check/outcome %)) (runs-of results :check/cleanup-confirmed)))))))

(deftest ^{:stratum 1} a-check-that-did-not-run-is-unrun-test
  (testing "given an egress suite with no receivers to try → its checks are unrun, though the contract's run of two passed"
    (let [egress (constantly [{:check/id :check/egress-confined :check/outcome :check/unrun :check/detail {}}])
          results (found stand-ins/cluster (stand-ins/answers) {:egress egress})]
      (is (= (set (:cluster-egress cluster-checks/suites)) (:check/unrun (by-outcome results)))))))

(deftest ^{:stratum 1} an-answer-that-cannot-be-read-fails-its-suite-test
  (doseq [[given refusal trouble]
          [["an anomaly" (constantly (assoc (anomaly/anomaly :unavailable "secret" {}) :anomaly/subtype :anomalies.test/unread)) :anomalies.test/unread]
           ["an exception" (fn [_] (throw (IllegalStateException. "secret"))) "java.lang.IllegalStateException"]
           ["a check twice" (constantly (into (stand-ins/passing :cluster-refusal) (stand-ins/passing :cluster-refusal))) nil]
           ["an unknown check" (constantly [{:check/id :check/new :check/outcome :check/passed}]) nil]]]
    (testing (str "given " given " from the refusal suite → each of its checks failed, and no other")
      (let [results (found stand-ins/cluster (stand-ins/answers) {:refusal refusal})]
        (is (= (set (:cluster-refusal cluster-checks/suites)) (:check/failed (by-outcome results))))
        (is (= #{{:run/suite :cluster-refusal :run/scope :cluster/all :check/outcome :check/failed :run/trouble trouble}}
               (runs-of results :check/host-access-refused)))
        (is (not (re-find #"secret" (pr-str results))))))))

(deftest ^{:stratum 1} a-cluster-that-cannot-be-named-is-not-called-test
  (let [no-suite (fn [_] (throw (AssertionError. "a suite ran")))
        suites {:contract no-suite :refusal no-suite :egress no-suite}
        named-right (stand-ins/answers)]
    (doseq [[given cluster kubectl reason]
            [["no settings" nil named-right :settings-invalid]
             ["a setting it does not know" (assoc stand-ins/cluster :cluster/vendor "any") named-right :settings-invalid]
             ["no kubeconfig" (update stand-ins/cluster :cluster/settings dissoc :kubernetes/kubeconfig) named-right :settings-invalid]
             ["a kubeconfig for another server" stand-ins/cluster (stand-ins/answers "https://127.0.0.1:7443") :server-unconfirmed]]]
      (testing (str "given " given " → no suite runs, and every check failed for that reason")
        (let [results (found cluster kubectl suites)]
          (is (= {:check/failed (set cluster-checks/checks)} (by-outcome results)))
          (is (= #{{:cluster/unusable reason}} (set (map :check/detail results)))))))))

(deftest ^{:stratum 1} the-contract-suite-gets-a-provider-that-stops-part-way-test
  (testing "given the two providers of the contract suite → one makes pods, and the other is refused them and nothing else"
    (let [runners (atom [])
          contract (fn [{:keys [make-provider make-partial-provider]}]
                     (swap! runners conj [(make-provider) (make-partial-provider)])
                     (stand-ins/passing :cluster-contract))]
      (with-redefs [kubernetes/create-provider (fn [_settings runner] runner)]
        (found stand-ins/cluster (stand-ins/answers) {:contract contract}))
      (let [[whole stopping] (first @runners)
            exit (fn [runner [args stdin]] (:kubectl/exit (runner {} args stdin)))]
        (is (= (count (get-in stand-ins/cluster [:cluster/settings :kubernetes/runtimes])) (count @runners)))
        (with-redefs [kubernetes/kubectl-run (stand-ins/answers)]
          (is (= [0 1 0] [(exit whole create-pod) (exit stopping create-pod) (exit stopping [["get" "pods"] nil])])))))))
