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
(ns ai.miniforge.etl.runner-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cursor-store.interface :as cursor-store]
   [ai.miniforge.etl.execution :as execution]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.pipeline-runner.interface.backend :as backend]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} repo-root
  "Locate the miniforge repo root by walking up from the test's cwd
   until a directory containing `workspace.edn` is found (the unique
   polylith-workspace marker). Lets the tests run no matter the cwd."
  []
  (loop [dir (io/file ".")]
    (cond
      (nil? dir)                              "."
      (.exists (io/file dir "workspace.edn")) (.getAbsolutePath dir)
      :else                                   (recur (.getParentFile (.getAbsoluteFile dir))))))

(defn- ^{:stratum 0} pack-stage
  "A pipeline-EDN stage in the shape `pc/load-pipeline` reads: symbolic
   connector refs, dataset keywords, dependency names."
  [stage-name family inputs outputs deps extra]
  (merge {:stage/name            stage-name
          :stage/family          family
          :stage/input-datasets  inputs
          :stage/output-datasets outputs
          :stage/dependencies    deps}
         extra))

(def ^{:stratum 0} ^:private two-connector-env
  {:env/name "test"
   :env/connectors {:conn/github {:connector/type :github}
                    :conn/output {:connector/type :pipeline-output}}})

(defn- ^{:stratum 0} write-edn! [dir file-name value]
  (let [f (io/file dir file-name)]
    (spit f (pr-str value))
    (.getPath f)))

(deftest ^{:stratum 0} validate-pack-surfaces-missing-files
  (testing "nonexistent pipeline path returns schema/failure, not an exception"
    (let [result (runner/validate-pack "/tmp/does-not-exist.edn" "/tmp/nope.edn")]
      (is (schema/failed? result))
      (is (string? (:error result))))))

(def ^{:stratum 0} ^:private absent
  "The path of a pipeline file that is not there."
  "no-such-directory/pipeline.edn")

(def ^{:stratum 0} ^:private ratio-input-records
  "Numerator and denominator for one date, plus a record with no value."
  [{:date "2024-01" :series_id "NUM" :value "10"}
   {:date "2024-01" :series_id "DEN" :value "100"}
   {:date "2024-02" :series_id "NUM" :value nil}])

(defn- ^{:stratum 0} file-env
  "An env reading `input` and writing `output`, both local EDN files."
  [input output]
  {:env/name       "test"
   :env/connectors {:conn/in  {:connector/type :file}
                    :conn/out {:connector/type :file}}
   :env/stages     {"Ingest"  {:file/path input :file/format :edn}
                    "Publish" {:file/path output :file/format :edn}}})

(defn- ^{:stratum 0} override-ratio
  "A caller-supplied :derived-ratio that marks its output."
  [records _config]
  (conj (vec records) {:date "2024-01" :series_id "OVERRIDE" :value "1"}))

(defn- ^{:stratum 0} series-ids [records]
  (set (map :series_id records)))

(deftest ^{:stratum 0} test-an-interrupted-wait-cancels-the-run-and-waits-for-its-result
  (doseq [[label interrupts calls]
          [["is interrupted once" 1 [:await :cancel :await]]
           ["is not interrupted" 0 [:await]]]]
    (testing (str "given a wait that " label " → the run's own result, a cancel per interrupt, and the interrupt flag set again only after one")
      (let [log    (atom [])
            done   (schema/success :pipeline-run {:pipeline-run/status :completed})
            stub   (reify backend/ExecutionBackend
                     (submit [_ _plan]
                       {:execution/id :run})
                     (status [_ _id]
                       {:execution/id :run :execution/status :executing})
                     (await-result [_ _id _timeout-ms]
                       (swap! log conj :await)
                       (if (< (count (filter #{:await} @log)) (inc interrupts))
                         (do (.interrupt (Thread/currentThread))
                             (anomaly/anomaly :unavailable "Waiting was interrupted" {:execution/id :run}))
                         done))
                     (cancel [_ _id]
                       (swap! log conj :cancel)
                       {:execution/id :run :execution/status :executing}))
            result       (#'execution/await-draining stub :run)
            interrupted? (Thread/interrupted)]
        (is (= done result))
        (is (= calls @log))
        (is (= (pos? interrupts) interrupted?))))))

(deftest ^{:stratum 0} test-cursors-persist-with-the-interrupt-flag-clear-and-it-is-set-again-after
  (testing "given an interrupt pending → the persist fn runs with the flag clear, and the flag is set again after"
    (let [seen         (atom nil)
          _            (.interrupt (Thread/currentThread))
          result       (#'execution/persist-uninterrupted
                        (fn [] (reset! seen (.isInterrupted (Thread/currentThread))) :persisted))
          interrupted? (Thread/interrupted)]
      (is (= :persisted result))
      (is (false? @seen))
      (is (true? interrupted?))))

  (testing "given an interrupt pending → a real cursor-store write lands, and the flag is set again after"
    (let [dir          (.toFile (java.nio.file.Files/createTempDirectory
                                 "etl-interrupt" (make-array java.nio.file.attribute.FileAttribute 0)))
          path         (.getPath (io/file dir "pipeline.edn"))
          cursors      {(random-uuid) {:stage/name        "Ingest"
                                       :stage/schema-name "rows"
                                       :cursor            {:cursor/type :offset :cursor/value 7}}}
          _            (.interrupt (Thread/currentThread))
          saved        (#'execution/persist-uninterrupted (partial cursor-store/save-cursors nil path cursors))
          interrupted? (Thread/interrupted)]
      (try
        (is (schema/succeeded? saved))
        (is (true? interrupted?))
        (is (= 7 (-> (cursor-store/load-cursors nil path) :cursors vals first :cursor :cursor/value)))
        (finally
          (run! io/delete-file (reverse (file-seq dir))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-pipeline-that-is-not-there-fails-as-its-loader-says
  (testing "given a pipeline path with no file → validation and the run both fail with the pipeline loader's error"
    (let [loaded    (pc/load-pipeline absent)
          validated (runner/validate-pack absent absent)
          run       (runner/run-pack absent absent {})]
      (is (every? schema/failed? [loaded validated run]))
      (is (= (:error loaded) (:error validated) (:error run))))))

(defn- ^{:stratum 1} invalid-rule-pipeline
  "A pipeline whose validate stage has one built-in rule descriptor `rule`."
  [rule]
  {:pipeline/name    "Invalid Pattern"
   :pipeline/version "0.1.0"
   :pipeline/mode    :full-refresh
   :pipeline/stages
   [(pack-stage "Ingest" :ingest [] [:ds/raw] []
                {:stage/connector-ref :conn/github
                 :stage/config        {:github/resource "pulls"}})
    (pack-stage "Check" :validate [:ds/raw] [:ds/checked] ["Ingest"]
                {:stage/config {:stage/quality-pack
                                {:pack/id    :pattern-pack
                                 :pack/rules [rule]}}})
    (pack-stage "Publish" :publish [:ds/checked] [] ["Check"]
                {:stage/connector-ref :conn/output})]
   :pipeline/input-datasets  []
   :pipeline/output-datasets []})

(deftest ^{:stratum 1} validate-pack-resolves-every-shipped-pack
  (testing "the three data-foundry packs in packs/data-foundry all resolve through the runner"
    (let [root (repo-root)]
      (doseq [[pipeline env stages]
              [["packs/data-foundry/github-data/pipelines/github-extract.edn"
                "packs/data-foundry/github-data/envs/local.edn"
                6]
               ["packs/data-foundry/gitlab-data/pipelines/gitlab-extract.edn"
                "packs/data-foundry/gitlab-data/envs/local.edn"
                9]
               ["packs/data-foundry/risk-data/pipelines/fred-risk-data.edn"
                "packs/data-foundry/risk-data/envs/fred-local.edn"
                8]]]
        (let [result (runner/validate-pack (str root "/" pipeline) (str root "/" env))]
          (is (schema/succeeded? result) (str "pack " pipeline " should validate"))
          (is (= stages (count (:pipeline/stages (:pipeline result))))
              (str "expected " stages " stages in " pipeline)))))))

(def ^{:stratum 1} ^:private unresolved-transform-pipeline
  {:pipeline/name    "Unresolved Transform"
   :pipeline/version "0.1.0"
   :pipeline/mode    :full-refresh
   :pipeline/stages
   [(pack-stage "Ingest" :ingest [] [:ds/raw] []
                {:stage/connector-ref :conn/github
                 :stage/config        {:github/resource "pulls"}})
    (pack-stage "Derive" :transform [:ds/raw] [:ds/derived] ["Ingest"]
                {:stage/config {:stage/transform {:transform/type :no-such-transform}}})
    (pack-stage "Publish" :publish [:ds/derived] [] ["Derive"]
                {:stage/connector-ref :conn/output})]
   :pipeline/input-datasets  []
   :pipeline/output-datasets []})

(def ^{:stratum 1} ^:private ratio-pipeline
  {:pipeline/name        "Ratio"
   :pipeline/version     "0.1.0"
   :pipeline/mode        :full-refresh
   :pipeline/record-id   [:series_id :date]
   :pipeline/publication :allow-partial
   :pipeline/stages
   [(pack-stage "Ingest" :ingest [] [:ds/raw] [] {:stage/connector-ref :conn/in})
    (pack-stage "Derive" :transform [:ds/raw] [:ds/derived] ["Ingest"]
                {:stage/config {:stage/transform {:transform/type               :derived-ratio
                                                  :transform/numerator-series   "NUM"
                                                  :transform/denominator-series "DEN"
                                                  :transform/output-scale       100.0
                                                  :transform/output-series      "RATIO"}}})
    (pack-stage "Validate" :validate [:ds/derived] [:ds/checked] ["Derive"]
                {:stage/config {:stage/quality-pack {:pack/id    :valued
                                                     :pack/rules [{:rule/type :required :rule/field :value}]}}})
    (pack-stage "Publish" :publish [:ds/checked] [] ["Validate"] {:stage/connector-ref :conn/out})]
   :pipeline/input-datasets  []
   :pipeline/output-datasets []})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-validate-pack-preflights-resolved-pipeline
  (testing "given an unregistered transform, a pattern that does not compile, or a rule missing its field → validation fails with a preflight problem, no exception"
    (doseq [[pipeline-def expected] [[unresolved-transform-pipeline [[:transform/unresolved :no-such-transform]]]
                                     [(invalid-rule-pipeline {:rule/type :pattern :rule/field :title :rule/pattern "["})
                                      [[:quality-rule/invalid :pattern]]]
                                     [(invalid-rule-pipeline {:rule/type :required})
                                      [[:quality-rule/invalid :required]]]]]
      (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                               "etl-preflight" (make-array java.nio.file.attribute.FileAttribute 0)))
            pipeline (write-edn! dir "pipeline.edn" pipeline-def)
            env      (write-edn! dir "env.edn" two-connector-env)]
        (try
          (let [result (runner/validate-pack pipeline env)]
            (is (schema/failed? result))
            (is (= expected
                   (mapv (juxt :preflight/problem :preflight/ref) (:preflight/problems result)))))
          (finally
            (run! io/delete-file (reverse (file-seq dir)))))))))

(deftest ^{:stratum 2} test-run-pack-runs-built-in-transforms-and-rules
  (testing "given a file-to-file pack → the built-in ratio reaches the sink, the rule leaves out the record with no value, and a caller transform overrides the built-in"
    (doseq [[context present absent] [[{} "RATIO" "OVERRIDE"]
                                      [{:transforms {:derived-ratio override-ratio}} "OVERRIDE" "RATIO"]]]
      (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                               "etl-run-pack" (make-array java.nio.file.attribute.FileAttribute 0)))
            input    (write-edn! dir "input.edn" ratio-input-records)
            output   (.getPath (io/file dir "output.edn"))
            pipeline (write-edn! dir "pipeline.edn" ratio-pipeline)
            env      (write-edn! dir "env.edn" (file-env input output))]
        (try
          (let [result    (runner/run-pack pipeline env context)
                published (edn/read-string (slurp output))]
            (is (schema/succeeded? result) (pr-str (:error result)))
            (is (contains? (series-ids published) present))
            (is (not (contains? (series-ids published) absent)))
            (is (every? :value published))
            (is (= :partial (get-in result [:pipeline-run :pipeline-run/status]))))
          (finally
            (run! io/delete-file (reverse (file-seq dir)))))))))

(deftest ^{:stratum 2} test-run-pack-admits-the-pipeline-under-its-request-key
  (testing "given one pack run twice under one key, the second naming :local, and once under another key → the same stage ids twice, and other ids under the other key"
    (let [dir       (.toFile (java.nio.file.Files/createTempDirectory
                              "etl-admit" (make-array java.nio.file.attribute.FileAttribute 0)))
          input     (write-edn! dir "input.edn" ratio-input-records)
          output    (.getPath (io/file dir "output.edn"))
          pipeline  (write-edn! dir "pipeline.edn" ratio-pipeline)
          env       (write-edn! dir "env.edn" (file-env input output))
          stage-ids (fn [context]
                      (mapv :stage/id (get-in (runner/run-pack pipeline env context)
                                              [:pipeline-run :pipeline-run/stage-runs])))]
      (try
        (let [first-run  (stage-ids {})
              second-run (stage-ids {:execution/backend :local})
              other-key  (stage-ids {:request/key "ratio/other"})]
          (is (= 4 (count first-run)))
          (is (= first-run second-run))
          (is (= 4 (count other-key)))
          (is (empty? (filter (set first-run) other-key))))
        (finally
          (run! io/delete-file (reverse (file-seq dir))))))))

(deftest ^{:stratum 2} test-run-pack-refuses-a-backend-it-does-not-have
  (testing "given a context naming a backend this runner does not have → the run fails :unsupported, with no run and nothing published"
    (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                             "etl-backend" (make-array java.nio.file.attribute.FileAttribute 0)))
          input    (write-edn! dir "input.edn" ratio-input-records)
          output   (.getPath (io/file dir "output.edn"))
          pipeline (write-edn! dir "pipeline.edn" ratio-pipeline)
          env      (write-edn! dir "env.edn" (file-env input output))]
      (try
        (let [result (runner/run-pack pipeline env {:execution/backend :remote})]
          (is (schema/failed? result))
          (is (= :unsupported (get-in result [:anomaly :anomaly/type])))
          (is (nil? (:pipeline-run result)))
          (is (not (.exists (io/file output)))))
        (finally
          (run! io/delete-file (reverse (file-seq dir))))))))

(deftest ^{:stratum 2} test-validate-and-run-refuse-a-pipeline-admission-refuses
  (testing "given a pipeline with two stages named Ingest → validation and the run both fail :invalid-input, and nothing is published"
    (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                             "etl-refused" (make-array java.nio.file.attribute.FileAttribute 0)))
          input    (write-edn! dir "input.edn" ratio-input-records)
          output   (.getPath (io/file dir "output.edn"))
          doubled  (update ratio-pipeline :pipeline/stages conj (first (:pipeline/stages ratio-pipeline)))
          pipeline (write-edn! dir "pipeline.edn" doubled)
          env      (write-edn! dir "env.edn" (file-env input output))]
      (try
        (doseq [result [(runner/validate-pack pipeline env)
                        (runner/run-pack pipeline env {})]]
          (is (schema/failed? result))
          (is (= :invalid-input (get-in result [:anomaly :anomaly/type]))))
        (is (= (:error (runner/validate-pack pipeline env)) (:error (runner/run-pack pipeline env {}))))
        (is (not (.exists (io/file output))))
        (finally
          (run! io/delete-file (reverse (file-seq dir))))))))

(deftest ^{:stratum 2} test-a-run-and-a-validation-each-read-the-environment-once
  (testing "given one run, then one validation → each reads the env file once, so admission and the connectors see one snapshot"
    (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                             "etl-env-once" (make-array java.nio.file.attribute.FileAttribute 0)))
          input    (write-edn! dir "input.edn" ratio-input-records)
          output   (.getPath (io/file dir "output.edn"))
          pipeline (write-edn! dir "pipeline.edn" ratio-pipeline)
          env      (write-edn! dir "env.edn" (file-env input output))
          reads    (atom 0)
          read-env pc/read-env-config
          load-env pc/load-env-config]
      (try
        (with-redefs [pc/read-env-config (fn [path] (swap! reads inc) (read-env path))
                      pc/load-env-config (fn [path] (swap! reads inc) (load-env path))]
          (let [run       (runner/run-pack pipeline env)
                run-reads @reads
                validated (runner/validate-pack pipeline env)]
            (is (schema/succeeded? run))
            (is (= 1 run-reads))
            (is (schema/succeeded? validated))
            (is (= 2 @reads))))
        (finally
          (run! io/delete-file (reverse (file-seq dir))))))))

(comment
  (series-ids ratio-input-records))
