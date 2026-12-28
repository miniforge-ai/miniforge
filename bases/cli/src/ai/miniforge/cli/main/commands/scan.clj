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
(ns ai.miniforge.cli.main.commands.scan
  "Scan command — run compliance scanner against a repository.

   Usage:
     bb miniforge scan [repo-path] [--pack <pack>] [--rules <selector>]
                       [--since <ref>] [--execute] [--report]

   Pack and repo-config resolution live in `scan.options`, the semantic
   pass in `scan.semantic` (rule 210: this namespace measured 6 layers)."
  (:require
   [babashka.fs :as fs]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector-linter.interface :as linter]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.main.commands.scan.refusals :as refusals]
   [ai.miniforge.cli.main.commands.scan.semantic :as semantic-pass]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.repo-analyzer.interface :as analyzer]))

;------------------------------------------------------------------------------ Layer 0

;; Pack resolution
(def ^{:stratum 0} ^:private default-standards-path "standards/miniforge")

(defn- ^{:stratum 0} print-scan-summary
  "Print scan result summary and each file not scanned. Returns the scan result."
  [scan-result]
  (display/print-info
   (messages/t :scan/policy-summary
               {:count       (count (:violations scan-result))
                :files       (:files-scanned scan-result)
                :duration-ms (:scan-duration-ms scan-result)}))
  (refusals/print-skipped! (:files-skipped scan-result))
  scan-result)

(defn- ^{:stratum 0} classify-and-report
  "Classify violations and print counts. Returns classified violations."
  [violations]
  (let [classified (scanner/classify violations)
        auto-count (count (filter :auto-fixable? classified))
        review-count (count (remove :auto-fixable? classified))]
    (display/print-info
     (messages/t :scan/classification
                 {:auto-count auto-count :review-count review-count}))
    classified))

(defn- ^{:stratum 0} plan-and-print
  "Generate plan, optionally print work spec. Returns plan result."
  [classified repo-path report?]
  (let [plan-result (scanner/plan classified repo-path)]
    (when report?
      (println)
      (println (:work-spec plan-result)))
    plan-result))

(defn- ^{:stratum 0} execute-if-requested
  "Apply auto-fixes if --execute flag is set, then print each file the run
   refused to patch. Returns the `execute!` result, or nil when it did not
   run."
  [plan-result repo-path execute?]
  (when (and execute? (seq (filter :auto-fixable? (mapcat :task/violations (:dag-tasks plan-result)))))
    (display/print-info (messages/t :scan/exec-banner))
    (let [exec-result (scanner/execute! plan-result repo-path)]
      (display/print-info
       (messages/t :scan/exec-summary
                   {:fixed (get exec-result :violations-fixed 0)
                    :files (get exec-result :files-changed 0)}))
      (doseq [refused (:files-refused exec-result)]
        (display/print-error (:anomaly/message refused)))
      exec-result)))

(defn- ^{:stratum 0} run-linters
  "Run language-specific linters for detected technologies.
   Returns vector of linter violations."
  [repo-path repo-config]
  (let [detected (get repo-config :repo/technologies #{})
        fps      @analyzer/fingerprints]
    (when (seq detected)
      (let [result (linter/run-all repo-path fps detected)]
        (doseq [{:keys [tech available? violations duration-ms]} (:linter-results result)]
          (cond
            (not available?)
            (display/print-info (messages/t :scan/linter-skipped {:tech (name tech)}))

            (seq violations)
            (display/print-info (messages/t :scan/linter-findings
                                            {:tech        (name tech)
                                             :count       (count violations)
                                             :duration-ms duration-ms}))

            :else
            (display/print-info (messages/t :scan/linter-clean
                                            {:tech (name tech) :duration-ms duration-ms}))))
        (:violations result)))))

(defn- ^{:stratum 0} run-linter-fixes!
  "Run linter --fix for detected technologies."
  [repo-path repo-config]
  (let [detected (get repo-config :repo/technologies #{})
        fps      @analyzer/fingerprints
        result   (linter/run-fixes repo-path fps detected)]
    (doseq [{:keys [tech exit]} (:fixed result)]
      (display/print-info
       (messages/t :scan/linter-fix-result
                   {:tech   (name tech)
                    :result (messages/t (if (zero? exit)
                                          :scan/linter-fix-applied
                                          :scan/linter-fix-failed))})))))

;; Pipeline steps
(defn- ^{:stratum 0} standards-refusal
  "The anomaly when the policy scan's rule source would run no rule: a
   named `--standards` path that is not a directory, or, when `scan-opts`
   holds no pack, a `standards` directory, the default included, that is
   not a directory or defines no rule (`options/standards-dir-refusal`).
   Nil otherwise, and nil when `scan-opts` is itself an anomaly, which the
   caller reports."
  [opts scan-opts standards]
  (cond
    (anomaly/anomaly? scan-opts) nil
    (get scan-opts :pack)        (options/standards-refusal opts)
    :else                        (options/standards-dir-refusal standards)))

(defn- ^{:stratum 0} build-scan-opts
  "Build scan options from CLI opts and repo config.
   Priority: --pack flag > repo config :repo/packs > no pack.
   Returns a scan-opts map on success, or the anomaly of the pack or repo
   config that cannot be used: one that cannot be found, cannot be read,
   does not parse, or is not a pack (`options/resolve-pack`,
   `options/load-repo-config`). The caller renders the diagnostic; this
   function does not print."
  [opts repo-config]
  (let [pack-flag     (get opts :pack)
        explicit-pack (when pack-flag (options/resolve-pack pack-flag))
        config-pack   (when (and (nil? pack-flag)
                                 repo-config
                                 (not (anomaly/anomaly? repo-config)))
                        (options/resolve-packs-from-config repo-config))
        err           (or (when (anomaly/anomaly? explicit-pack) explicit-pack)
                          (when (anomaly/anomaly? repo-config)   repo-config)
                          (when (anomaly/anomaly? config-pack)   config-pack))]
    (if err
      err
      (let [pack  (or explicit-pack config-pack)
            rules (options/resolve-rules-selector (get opts :rules))
            since (get opts :since)]
        (cond-> {:rules rules}
          pack  (assoc :pack pack)
          since (assoc :since since))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-scan
  "Execute the scan→linters→semantic→classify→plan→execute pipeline.
   Returns a canonical `:invalid-input` anomaly when build-scan-opts fails
   or, after printing it, when `--standards` names a path that is not a
   directory or, with no pack, the standards directory, the default
   included, is not one or defines no rule (`standards-refusal`); and the
   `:anomalies.scan/rules-refused` anomaly when the policy scan or
   the semantic pass refused a rule, after printing each one; else
   `execute!`'s printed `:return-failed` refusal when it could not switch
   the repo back to where it started; nil otherwise."
  [repo-path opts]
  (let [standards   (get opts :standards default-standards-path)
        repo-config (options/load-repo-config repo-path)
        scan-opts   (build-scan-opts opts repo-config)
        no-rules    (standards-refusal opts scan-opts standards)
        report?     (get opts :report false)
        execute?    (get opts :execute false)
        no-lint?    (get opts :no-lint false)
        semantic?   (get opts :semantic false)]

    (cond
      (anomaly/anomaly? scan-opts) scan-opts
      no-rules (do (display/print-error (:anomaly/message no-rules)) no-rules)
      :else (do
    ;; Phase 1: Policy pack scan
              (display/print-info (messages/t :scan/banner {:path repo-path}))
              (when-let [pack-name (options/empty-pack-name opts repo-config (get scan-opts :pack))]
                (display/print-info (messages/t :scan/pack-empty {:pack pack-name})))
              (let [scan-result     (-> (scanner/scan repo-path standards scan-opts)
                                        print-scan-summary)
                    policy-viols    (:violations scan-result)

          ;; Phase 1b: Linter scan
                    linter-viols    (when-not no-lint?
                                      (when repo-config
                                        (display/print-info (messages/t :scan/running-linters))
                                        (run-linters repo-path repo-config)))

          ;; Phase 1c: Semantic analysis (LLM-as-judge)
                    semantic-result (when semantic?
                                      (display/print-info (messages/t :scan/semantic-banner))
                                      (semantic-pass/run-semantic-analysis repo-path standards))
                    semantic-viols  (:violations semantic-result)

          ;; Merge violations
                    all-violations  (vec (concat policy-viols
                                                 (or linter-viols [])
                                                 (or semantic-viols [])))
                    breakdown       (if (or (seq linter-viols) (seq semantic-viols))
                                      (messages/t :scan/total-breakdown
                                                  {:policy   (count policy-viols)
                                                   :linter   (if (seq linter-viols)
                                                               (messages/t :scan/total-linter
                                                                           {:count (count linter-viols)})
                                                               "")
                                                   :semantic (if (seq semantic-viols)
                                                               (messages/t :scan/total-semantic
                                                                           {:count (count semantic-viols)})
                                                               "")})
                                      "")]

                (display/print-info
                 (messages/t :scan/total-line
                             {:count (count all-violations) :breakdown breakdown}))

                (let [stranded
                      (when (seq all-violations)
                        (let [classified  (classify-and-report all-violations)
                              plan-result (plan-and-print classified repo-path report?)]

                ;; Execute: policy auto-fixes first, each committed on its own
                ;; branch, which returns the repo to where it started; then the
                ;; linter fixes, left there uncommitted as `--fix` leaves them
                          (when execute?
                            (let [exec-result (execute-if-requested plan-result repo-path true)
                                  stranded    (some #(when (scanner/return-failed? %) %) (:files-refused exec-result))]
                              (when (and repo-config (not no-lint?))
                                (if stranded
                                  (display/print-error (messages/t :scan/linter-fix-skipped))
                                  (do (display/print-info (messages/t :scan/linter-fix-banner))
                                      (run-linter-fixes! repo-path repo-config))))
                              stranded))))]

        ;; A refused rule was not run: the scan is incomplete, however clean.
        ;; A repo left off where it started fails the run too.
                  (or (refusals/report-incomplete-scan!
                       (concat (:rules-refused scan-result) (:rules-refused semantic-result)))
                      stranded)))))))

;------------------------------------------------------------------------------ Layer 2

;; Command entry point
(defn ^{:stratum 2} scan-cmd
  "CLI entry point for the scan command. Exits 1 when the repository does
   not exist, when a config file does not parse, when `--pack` or the repo
   config names a pack that cannot be found or is not a pack, when `--standards` names a
   path that is not a directory, when, with no pack, the standards
   directory, the default included, is not one or defines no rule, when
   the scan throws, when the scan refused a rule, and when `--execute`
   left the repo off the branch it started on. `run-scan` prints the
   standards failures, the refused rules and that last failure itself."
  [opts]
  (let [repo-path (get opts :repo (str (fs/cwd)))]
    (cond
      (not (fs/exists? repo-path))
      (do (display/print-error (messages/t :scan/repo-not-found {:path repo-path}))
          (shared/exit! 1))

      :else
      (try
        (let [result (run-scan repo-path opts)]
          (when (anomaly/anomaly? result)
            (case (:anomaly/subtype result)
              (:anomalies.scan/rules-refused :anomalies.scan/standards-not-found
                                             :anomalies.scan/standards-empty) nil
              (when-not (scanner/return-failed? result)
                (display/print-error (options/refusal-message result))))
            (shared/exit! 1)))
        (catch Exception e
          (display/print-error (messages/t :scan/scan-failed
                                           {:message (ex-message e)}))
          (shared/exit! 1))))))
