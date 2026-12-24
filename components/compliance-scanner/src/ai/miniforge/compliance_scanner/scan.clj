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
(ns ai.miniforge.compliance-scanner.scan
  "Scan phase: load files, run detection, return violations.

   Per-file content-scan primitives, pack-driven detection-config
   conversion, per-rule repo-scan orchestration, and diff/plan/
   exceptions-as-data detection live in `scan-content`, `scan-pack-config`,
   `scan-content-rules`, and `scan-diff-plan` respectively (rule 210: an
   eighth real layer here is the signal to split it).

   Layer 0: the content-scan files that are, or sit under, a symbolic link
   Layer 1: Top-level scan-repo entry point — resolves rule configs
            across all detection types and assembles the ScanResult"
  (:require [ai.miniforge.anomaly.interface                      :as anomaly]
            [ai.miniforge.compliance-scanner.exceptions-as-data  :as exc-data]
            [ai.miniforge.compliance-scanner.factory             :as factory]
            [ai.miniforge.compliance-scanner.scan-content-rules  :as scan-rules]
            [ai.miniforge.compliance-scanner.scan-diff-plan      :as diff-plan]
            [ai.miniforge.compliance-scanner.scan-pack-config    :as pack-config]
            [ai.miniforge.compliance-scanner.symlink             :as symlink]
            [ai.miniforge.policy-pack.interface                  :as policy-pack]
            [ai.miniforge.repo-index.interface                   :as repo-index]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} symlinked-files
  "The files in `index` that a rule in `content-cfgs` would read and that
   are, or sit under, a symbolic link, each as `{:path p :reason :symlink}`.
   The index leaves such files out of `:files` and lists them in
   `:files-skipped`, so both are read. With `changed-files`, only those
   files count."
  [repo-path index content-cfgs changed-files]
  (into []
        (comp (filter #(or (nil? changed-files) (contains? changed-files (:path %))))
              (filter (fn [{:keys [path]}]
                        (some #((get % :file-pred (constantly false)) path) content-cfgs)))
              (filter #(symlink/symlinked? repo-path (:path %)))
              (map (fn [{:keys [path]}] {:path path :reason :symlink})))
        (concat (:files index) (:files-skipped index))))

(defn- ^{:stratum 0} without-files
  "`index` without the files whose paths are in `skipped`."
  [index skipped]
  (let [paths (into #{} (map :path) skipped)]
    (cond-> index
      (seq paths) (update :files #(filterv (fn [f] (not (contains? paths (:path f)))) %)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scan-repo
  "Scan a repo for violations across all configured rules.

   Supports multiple detection types:
   - :content-scan — regex matching against file content
   - :diff-analysis — regex matching against git diff (requires :since)
   - :plan-output — terraform plan resource analysis (requires :terraform-plan)

   Arguments:
   - repo-path      - string path to repo root
   - standards-path - string path to .standards dir
   - opts           - map with:
       :rules           - selector: :all, :always-apply, keyword, or set of keywords
       :since           - git ref for incremental mode + diff-analysis
       :pack            - pre-compiled PackManifest (optional). When given it is
                          the only rule source: standards-path is not compiled
       :terraform-plan  - plan output string for :plan-output rules

   Returns ScanResult map. A content-scan rule whose glob does not compile
   is not run, a standards file that does not compile defines no rule, and
   a standards directory that does not compile as a whole defines none;
   `:rules-refused` lists the anomaly of each. A result carrying it is an
   incomplete scan, so a caller reports the refusals and does not treat the
   violations alone as the outcome. A file that is, or sits under, a
   symbolic link is not read, since the link can point outside the repo;
   `:files-skipped` lists each with the reason `:symlink`."
  [repo-path standards-path opts]
  (let [start-ms   (System/currentTimeMillis)
        index      (repo-index/build-index repo-path)
        since-ref  (get opts :since)
        plan-text  (get opts :terraform-plan)

        ;; Compile the standards pack once and reuse it for both the
        ;; content-scan detection-config path below and the diff/plan
        ;; pack-rule path -- opts may already carry a pre-compiled
        ;; pack (e.g. a caller batching multiple scans), in which case
        ;; that one is reused instead of compiling again.
        compile-result (when-not (get opts :pack)
                         (policy-pack/compile-standards-pack standards-path))
        compiled-pack (or (get opts :pack)
                          (when (:success? compile-result) (:pack compile-result)))
        opts+pack     (cond-> opts compiled-pack (assoc :pack compiled-pack))

        ;; Resolve all rule configs (content-scan detection configs;
        ;; diff/plan rules are resolved separately below from the same
        ;; compiled pack via pack-rules)
        all-cfgs   (scan-rules/get-rule-configs opts+pack)

        ;; Content-scan rules use the detection config format (from pack-rule->detection-config)
        content-cfgs (filterv #(contains? % :detect-mode) all-cfgs)
        refused      (into (policy-pack/standards-refusals compile-result)
                           (filter anomaly/anomaly?)
                           all-cfgs)

        ;; Diff/plan rules use pack rule format directly
        pack-rules   (when compiled-pack
                       (pack-config/filter-pack-rules (:pack/rules compiled-pack) opts))
        diff-rules   (filterv #(= :diff-analysis (get-in % [:rule/detection :type])) (or pack-rules []))
        plan-rules   (filterv #(= :plan-output (get-in % [:rule/detection :type])) (or pack-rules []))

        ;; Incremental: get changed files if :since is provided
        changed-files (when since-ref (diff-plan/git-diff-name-only repo-path since-ref))

        ;; A file reached through a link is never read: the link can point outside the repo
        skipped      (symlinked-files repo-path index content-cfgs changed-files)
        scan-index   (without-files index skipped)
        diff-content  (when (and since-ref (seq diff-rules))
                        (diff-plan/git-diff repo-path since-ref))

        ;; Run all detection types
        content-violations (vec (mapcat #(scan-rules/scan-and-enrich % scan-index changed-files) content-cfgs))
        diff-violations    (diff-plan/scan-diff-rules diff-rules diff-content)
        plan-violations    (diff-plan/scan-plan-rules plan-rules plan-text)
        exc-violations     (diff-plan/run-exceptions-as-data repo-path changed-files opts)

        all-violations (vec (concat content-violations
                                    (or diff-violations [])
                                    (or plan-violations [])
                                    (or exc-violations [])))
        end-ms     (System/currentTimeMillis)
        file-count (count (:files scan-index))
        rule-ids   (cond-> (into (mapv :rule/id content-cfgs)
                                 (map :rule/id (concat diff-rules plan-rules)))
                     (diff-plan/exceptions-as-data-selected? opts)
                     (conj exc-data/rule-id))]
    (cond-> (factory/->scan-result all-violations rule-ids file-count (- end-ms start-ms))
      (seq refused) (assoc :rules-refused refused)
      (seq skipped) (assoc :files-skipped skipped))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def result (scan-repo "." ".standards" {:rules :all}))
  (count (:violations result))
  (:files-scanned result)
  (:rules-scanned result)

  :leave-this-here)
