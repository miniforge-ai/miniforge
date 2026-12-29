;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.qualification-test
  (:require [ai.miniforge.agent-environment.interface :as environment]
            [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.hosting-target.cluster :as cluster]
            [ai.miniforge.hosting-target.criteria :as criteria]
            [ai.miniforge.hosting-target.fixtures :refer [config kubeconfig-reply results default-refusal default-egress endpoint-runner]]
            [ai.miniforge.hosting-target.qualification :as sut]
            [ai.miniforge.qualification.interface :as qualification]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} by-id [scenario]
  (into {} (map (juxt :criterion/id identity)) (:scenario/results scenario)))

(deftest ^{:stratum 0} the-command-composes-provider-and-network-fixtures-test
  (let [invoked (atom [])
        target (assoc config :cluster/other-class "another-runtime" :cluster/egress-check-answer-ms 900000)
        create (fn [settings runner]
                 (swap! invoked conj [:provider (runner settings ["get" "namespace"] nil)])
                 :provider)
        refusal (fn [settings runner opts]
                  (swap! invoked conj [:refusal (runner settings ["auth" "can-i"] nil) opts])
                  (results :cluster-refusal))
        egress (fn [opts]
                 (is (= :provider ((:make-provider opts))))
                 (is (= [(:cluster/allowed target) (:cluster/refused target) 900000 kubernetes/api-server]
                        ((juxt :allowed :refused :egress-check-answer-ms :receivers-in) opts)))
                 (results :cluster-egress))
        runner (fn [settings args _]
                 (if (= "config" (first args))
                   (kubeconfig-reply (:cluster/server target))
                   (:kubernetes/server settings)))]
    (with-redefs [kubernetes/kubectl-run runner
                  kubernetes/create-provider create
                  kubernetes/run-refusal-checks refusal
                  environment/run-egress-conformance egress]
      (let [scenario (sut/scenario target)]
        (is (= #{:status/pass} (set (map :criterion/status (:scenario/results scenario)))))
        (is (= [[:refusal (:cluster/server target) {:other-class "another-runtime"}]
                [:provider (:cluster/server target)] [:provider (:cluster/server target)]]
               @invoked))))))

(deftest ^{:stratum 0} other-principals-are-asked-as-themselves-test
  (let [target (assoc config :cluster/other-principals {"stranger" {:kubernetes/context "stranger"}})
        asked (atom nil)
        refusal (fn [settings _ opts] (reset! asked ((get-in opts [:other-principals "stranger"]) settings ["auth" "whoami"] nil)) (results :cluster-refusal))
        runner (fn [settings args _] (if (= "config" (first args)) (kubeconfig-reply (:cluster/server target)) ((juxt :kubernetes/context :kubernetes/server) settings)))]
    (with-redefs [kubernetes/kubectl-run runner
                  kubernetes/create-provider (constantly :provider)
                  kubernetes/run-refusal-checks refusal
                  environment/run-egress-conformance default-egress]
      (testing "given a principal in the target file → the check asks as it, at the provider's server"
        (is (= #{:status/pass} (set (map :criterion/status (:scenario/results (sut/scenario target))))))
        (is (= ["stranger" (:cluster/server target)] @asked))))))

(deftest ^{:stratum 0} the-narrow-gate-writes-build-bound-evidence-test
  (let [out (.toFile (Files/createTempDirectory "hosting-target-qualification" (into-array FileAttribute [])))
        build {:build/git-sha (apply str (repeat 40 "a"))
               :build/clean? true
               :build/deps-hash (apply str (repeat 64 "b"))}]
    (try
      (with-redefs [kubernetes/kubectl-run endpoint-runner
                    kubernetes/run-refusal-checks default-refusal
                    environment/run-egress-conformance default-egress]
        (let [{:keys [report paths] :as result}
              (qualification/run-gate! (criteria/gate) #(sut/scenario config)
                                       {:out-dir (.getPath out) :command ["clojure"] :build-fn (constantly build)})]
          (is (= :hosting-target/cluster-confinement-egress (:report/gate-id report)))
          (is (= :verdict/pass (:report/verdict report)))
          (is (= 0 (qualification/exit-code result)))
          (is (= #{:target/owner} (set (map #(get-in % [:criterion/observed :target/origin]) (:report/criteria report)))))
          (is (= #{:target/local}
                 (set (map #(get-in % [:criterion/observed :target/origin])
                           (:scenario/results (sut/scenario (assoc config :target/origin :target/local)))))))
          (is (every? #(.isFile (io/file %)) (vals paths)))
          (is (not (str/includes? (pr-str report) "do-not-report")))
          (is (not (str/includes? (pr-str report) (:cluster/server config))))
          (is (not (str/includes? (pr-str report) (get-in config [:cluster/settings :kubernetes/kubeconfig]))))))
      (finally (run! io/delete-file (reverse (file-seq out)))))))

(deftest ^{:stratum 0} no-shared-fallback-for-hosted-egress-test
  (let [settings (-> (:cluster/settings config)
                     (assoc :kubernetes/worker-egress {:gateway [{:ip "192.0.2.4" :port 443}]
                                                       :dns [{:ip "192.0.2.53" :port 53}]})
                     (update :kubernetes/runtimes dissoc :isolation/dedicated-kernel))]
    (with-redefs [environment/run-egress-conformance default-egress]
      (let [probe (cluster/probe settings endpoint-runner config cluster/worker-scope)]
        (is (= [:check/unrun] (mapv :check/outcome probe)))))))

(deftest ^{:stratum 0} inventory-and-check-outcomes-are-independent-test
  (let [full (results :cluster-egress)
        statuses #(mapv :criterion/status (criteria/suite-rows :cluster-egress [:a] {:a %} {}))]
    (is (= [:status/pass :status/unrun :status/pass :status/pass]
           (statuses (assoc-in full [0 :check/outcome] :check/unrun))))
    (is (= [:status/fail :status/fail :status/pass :status/unrun]
           (statuses (assoc-in (pop full) [0 :check/outcome] :check/failed))))
    (doseq [bad [nil [] (conj full (first full)) (assoc-in full [0 :check/id] :check/unknown)
                 (assoc-in full [0 :check/outcome] :check/invalid)]]
      (is (= :status/fail (first (statuses bad)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} status [scenario id]
  (get-in (by-id scenario) [id :criterion/status]))

(deftest ^{:stratum 1} hosted-scope-cannot-borrow-a-generic-pass-test
  (let [endpoints {:gateway [{:ip "192.0.2.4" :port 8443}] :dns [{:ip "192.0.2.53" :port 53}]}
        target (assoc-in config [:cluster/settings :kubernetes/worker-egress] endpoints)
        worker (fn [{:keys [hosted-worker? isolation allowed refused]}]
                 (if hosted-worker?
                   (do
                     (is (= :isolation/dedicated-kernel isolation))
                     (is (= (:cluster/refused config) refused))
                     (is (= #{{:receiver/host "192.0.2.4" :receiver/port 8443}
                              {:receiver/host "192.0.2.53" :receiver/port 53}} (set (vals allowed))))
                     [{:check/id :check/egress-confined :check/outcome :check/unrun}])
                   (results :cluster-egress)))]
    (with-redefs [kubernetes/kubectl-run endpoint-runner
                  kubernetes/run-refusal-checks default-refusal
                  environment/run-egress-conformance worker]
      (let [scenario (sut/scenario target)
            row (get (by-id scenario) :cluster-egress/egress-confined)]
        (is (= :status/unrun (:criterion/status row)))
        (is (= {:isolation/shared-kernel :status/pass :isolation/dedicated-kernel :status/pass
                :egress/hosted-worker :status/unrun}
               (get-in row [:criterion/observed :check/status-by-scope])))))))

(deftest ^{:stratum 1} each-level-contributes-to-egress-qualification-test
  (let [run-levels (atom [])
        run (fn [opts]
              (swap! run-levels conj (:isolation opts))
              (cond-> (results :cluster-egress)
                (= :isolation/dedicated-kernel (:isolation opts))
                (assoc-in [0 :check/outcome] :check/failed)))]
    (with-redefs [kubernetes/kubectl-run endpoint-runner
                  kubernetes/run-refusal-checks default-refusal
                  environment/run-egress-conformance run]
      (let [scenario (sut/scenario config)
            row (get (by-id scenario) :cluster-egress/egress-confined)]
        (is (= #{:isolation/shared-kernel :isolation/dedicated-kernel} (set @run-levels)))
        (is (= :status/fail (:criterion/status row)))
        (is (= {:isolation/shared-kernel :status/pass :isolation/dedicated-kernel :status/fail}
               (get-in row [:criterion/observed :check/status-by-scope])))
        (is (not (str/includes? (pr-str (:scenario/results scenario)) "do-not-report")))))))

(deftest ^{:stratum 1} inventory-requires-every-check-in-each-scope-test
  (doseq [[suite checks] criteria/suites
          omitted checks]
    (let [full (results suite)
          subset (filterv #(not= omitted (:check/id %)) full)
          rows (criteria/suite-rows suite [:a :b] {:a full :b subset} {})
          missing (keyword (name suite) (name omitted))
          row (get (by-id {:scenario/results rows}) missing)]
      (is (= :status/fail (:criterion/status (first rows))))
      (is (= :status/unrun (:criterion/status row)))
      (is (= {:a :status/pass :b :status/unrun}
             (get-in row [:criterion/observed :check/status-by-scope])))
      (is (not (str/includes? (pr-str rows) "do-not-report"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-throwing-fixture-fails-without-emitting-its-message-test
  (with-redefs [kubernetes/kubectl-run endpoint-runner
                kubernetes/run-refusal-checks (fn [& _] (throw (IllegalStateException. "synthetic-owner-only-message")))
                environment/run-egress-conformance default-egress]
    (let [scenario (sut/scenario config)]
      (is (= :status/fail (status scenario :cluster-refusal/fixture-results)))
      (is (= :status/unrun (status scenario :cluster-refusal/host-access-refused)))
      (is (= :status/pass (status scenario :cluster-egress/egress-confined)))
      (is (not (str/includes? (pr-str (:scenario/results scenario)) "synthetic-owner-only-message"))))))

(deftest ^{:stratum 2} a-missing-configured-isolation-cannot-qualify-test
  (with-redefs [kubernetes/kubectl-run endpoint-runner
                kubernetes/run-refusal-checks default-refusal
                cluster/egress-results (constantly {:isolation/shared-kernel (results :cluster-egress)})]
    (let [scenario (sut/scenario config)]
      (is (= :status/fail (status scenario :cluster-egress/fixture-results)))
      (is (= :status/unrun (status scenario :cluster-egress/egress-confined))))))

(deftest ^{:stratum 2} the-explicit-cluster-endpoint-is-required-test
  (let [calls (atom [])
        runner (fn [settings args _]
                 (swap! calls conj [settings args])
                 (kubeconfig-reply "https://127.0.0.1:7443"))]
    (with-redefs [kubernetes/kubectl-run runner]
      (is (= :status/fail (status (sut/scenario config) :target/configured)))
      (is (= 1 (count @calls)))
      (is (= ["config" "view" "--minify"] (take 3 (second (first @calls)))))))
  (with-redefs [kubernetes/kubectl-run (fn [& _] (throw (AssertionError. "Unexpected network call")))]
    (is (= :status/fail (status (sut/scenario (assoc-in config [:cluster/settings :kubernetes/kubeconfig] 9))
                                :target/configured)))))

(deftest ^{:stratum 2} missing-or-unrecognised-results-are-not-a-pass-test
  (let [unrun (constantly [{:check/id :check/egress-confined :check/outcome :check/unrun :check/detail {}}])
        unknown (fn [& _] (conj (results :cluster-refusal) {:check/id :check/new-check :check/outcome :check/passed}))]
    (with-redefs [kubernetes/kubectl-run endpoint-runner
                  kubernetes/run-refusal-checks unknown
                  environment/run-egress-conformance unrun]
      (let [scenario (sut/scenario config)]
        (is (= :status/fail (status scenario :cluster-refusal/fixture-results)))
        (is (= :status/fail (status scenario :cluster-egress/fixture-results)))
        (is (= :status/unrun (status scenario :cluster-egress/egress-confined)))
        (is (= :status/unrun (status scenario :cluster-egress/cleanup-confirmed)))))))

(comment
  (criteria/gate))
