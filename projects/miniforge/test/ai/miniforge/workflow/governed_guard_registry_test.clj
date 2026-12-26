;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-guard-registry-test
  "Every phase and gate the product's source registers is either on the
   governed guard's allow-list or listed here as reviewed and refused. The
   test loads every source namespace in components/ and bases/ that defines
   a phase or gate method (`method-namespaces`). A phase or gate added
   later fails this test until someone decides whether it reads the host
   worktree; a component this project cannot load fails it too."
  (:require
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.workflow.governed-host-reads :as sut]
   [clojure.java.io :as io]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused-phases
  "Registered phases reviewed and left refused in a governed run: each
   reads or changes the host worktree, or runs work there, or is not yet
   traced."
  #{:explore :implement :verify :review :release :pr-monitor :observe
    :compliance-scan :compliance-classify :compliance-plan :compliance-execute
    :deploy :provision :validate
    :sec-parse-scan :sec-classify :sec-trace-source :sec-verify-docs :sec-generate-exclusions
    :opsv/discover :opsv/plan :opsv/synthesize :opsv/execute :opsv/actuate :opsv/converge :opsv/verify})

(def ^{:stratum 0} refused-gates
  "Registered gates reviewed and left refused in a governed run."
  #{:behavioral :coverage :tests-pass :test :format :load :stale-references
    :policy-pack :policy-review :policy-verify :precommit-discipline
    :quality-check :release-ready :review-approved
    :deploy-healthy :health-check :provision-validated
    :opsv/abort-gate :opsv/actuation-gate :opsv/blast-radius-gate :opsv/environment-gate
    :opsv/evidence-completeness-gate :opsv/instrumentation-gate
    :opsv/recovery-effect-gate :opsv/recovery-plan-gate})

(def ^{:stratum 0} governed
  "A governed run's context with all of its capsule wiring."
  {:execution/mode :governed :execution/executor ::capsule :execution/environment-id "env-1"
   :execution/execute-fn (fn [& _] {:ok? true :data {:exit-code 0}})})

(defn- ^{:stratum 0} defined-in-src?
  "True when method `f` was defined by a namespace whose file is a src
   file (`<brick>/src/<path>`): a test's own phases and gates are not the
   product's."
  [f]
  (let [path (-> (first (str/split (.getName (class f)) #"\$")) (str/replace "-" "_") (str/replace "." "/"))]
    (boolean (some (fn [ext] (some-> (io/resource (str path ext)) str (str/ends-with? (str "/src/" path ext))))
                   [".clj" ".cljc"]))))

(defn- ^{:stratum 0} method-namespaces
  "Every namespace under components/*/src and bases/*/src whose source
   defines a phase or gate method (a defmethod of `get-phase-interceptor`,
   `get-phase-interceptor-method` or `get-gate`, metadata allowed), from
   the repository root `root`."
  [root]
  (sort (for [brick-kind ["components" "bases"]
              brick (.listFiles (io/file root brick-kind))
              :let [src (io/file brick "src")]
              :when (.isDirectory src)
              f (file-seq src)
              :when (and (re-find #"\.cljc?$" (.getName f))
                         (re-find (re-pattern (str "\\(defmethod\\s+(?:\\^\\{[^}]*\\}\\s+)?(?:[\\w.-]+/)?"
                                                   "(?:get-phase-interceptor(?:-method)?|get-gate)\\s"))
                                  (slurp f)))]
          (-> (subs (str f) (inc (count (str src))))
              (str/replace #"\.cljc?$" "") (str/replace "/" ".") (str/replace "_" "-") symbol))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} loaded
  "The method namespaces, required: the integration runner starts in
   projects/miniforge, two levels below the repository root."
  (let [nss (method-namespaces (io/file (System/getProperty "user.dir") "../.."))]
    (apply require nss)
    nss))

(defn- ^{:stratum 1} registered
  "The dispatch values multimethod `mm` has a method for in the product's
   source, :default left out."
  [mm]
  (set (for [[k f] (methods mm) :when (and (not= :default k) (defined-in-src? f))] k)))

(deftest ^{:stratum 1} each-allowed-phase-runs-with-its-own-default-gates-test
  (testing "the registry's interceptor, its gates merged from the phase's defaults, is allowed"
    (doseq [p sut/capsule-safe-phases]
      (is (nil? (sut/refusal (phase/get-phase-interceptor {:phase p}) governed)) (str p))))
  (testing "a refused phase's registry interceptor is refused"
    (is (= :implement (:phase (sut/refusal (phase/get-phase-interceptor {:phase :implement}) governed))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-lists-are-disjoint-and-the-scan-found-the-components-test
  (is (= #{} (set/intersection sut/capsule-safe-phases refused-phases)))
  (is (= #{} (set/intersection sut/capsule-safe-gates refused-gates)))
  (is (set/subset? '#{ai.miniforge.phase-software-factory.explore ai.miniforge.phase.done ai.miniforge.gate.syntax
                      ai.miniforge.phase-deployment.gates ai.miniforge.workflow-security-compliance.phases}
                   (set loaded))
      "the source scan finds the phase and gate namespaces"))

(deftest ^{:stratum 2} every-registered-phase-is-reviewed-test
  (let [phases (registered phase/get-phase-interceptor-method)]
    (is (= #{} (set/difference phases sut/capsule-safe-phases refused-phases))
        "a new phase: add it to capsule-safe-phases with its trace, or to refused-phases")
    (is (= #{} (set/difference (set/union sut/capsule-safe-phases refused-phases) phases))
        "a listed phase no longer registered")
    (doseq [p phases]
      (is (= (not (contains? sut/capsule-safe-phases p))
             (some? (sut/refusal {:config {:phase p}} governed)))
          (str p)))))

(deftest ^{:stratum 2} every-registered-gate-is-reviewed-test
  (let [gates (registered gate/get-gate)]
    (is (= #{} (set/difference gates sut/capsule-safe-gates refused-gates))
        "a new gate: add it to capsule-safe-gates with its trace, or to refused-gates")
    (is (= #{} (set/difference (set/union sut/capsule-safe-gates refused-gates) gates))
        "a listed gate no longer registered")
    (doseq [g gates]
      (is (= (if (contains? sut/capsule-safe-gates g) [] [g])
             (get (sut/refusal {:config {:phase :plan :gates [g]}} governed) :gates []))
          (str g)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.governed-guard-registry-test)
  :leave-this-here)
