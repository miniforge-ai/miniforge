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
(ns ai.miniforge.cli.catalog.job-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [ai.miniforge.cli.catalog.command :as command]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.fixtures :as f]
            [ai.miniforge.cli.catalog.github :as github]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.publication-test :as fixtures]
            [ai.miniforge.cli.catalog.publisher :as publisher]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.cli.catalog.worker :as worker]
            [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} write! [root path text]
  (let [file (fs/path root path)] (fs/create-dirs (fs/parent file)) (spit (str file) text)))

(defn ^{:stratum 0} restore! [source prepared directory]
  (state/execute! source "git" "worktree" "add" "-B" (:branch prepared) directory (:commit-sha prepared)))

(defn ^{:stratum 0} refuse-execution! [& _] (throw (AssertionError. "Privileged publication must not execute generated code")))

(defn ^{:stratum 0} publish! [seen prepared _context]
  (reset! seen prepared)
  {:success? true :artifacts [{:artifact/content {:pr-number 42 :pr-url "https://github.com/miniforge-ai/miniforge/pull/42"
                                                  :branch (:branch prepared) :commit-sha (:commit-sha prepared)}}]})

(deftest ^{:stratum 0} queued-request-and-workflow-output-have-the-real-transport-shapes
  (let [root (str (fs/create-temp-dir {:prefix "catalog-handoff-"}))
        request (str (fs/path root "request.json"))
        output (str (fs/path root "output"))
        record (f/record :status "running")
        candidate {:card (f/card) :assessment (f/assessment)}]
    (try
      (is (= record (worker/enqueue! request output candidate record)))
      (is (= {:schema_version 1 :record record :candidate candidate} (state/json-file request nil)))
      (is (= "worker_required=true\n" (slurp output)))
      (finally (fs/delete-tree root)))))

(deftest ^{:stratum 0} relative-request-filename-can-be-queued-without-a-parent-directory
  (let [path (str "catalog-relative-" (random-uuid) ".json")
        record (f/record :status "running")]
    (try
      (is (= record (worker/enqueue! path nil {} record)))
      (is (= record (:record (state/json-file path nil))))
      (finally (fs/delete-if-exists path) (fs/delete-if-exists (str path ".pending"))))))

(deftest ^{:stratum 0} structured-publication-errors-are-reconciled-before-releasing-the-lane
  (let [record (f/record :status "running")
        result {:schema_version 1 :id (:id record) :status "prepared" :prepared {} :factory_review_passed true}]
    (doseq [error [:pr-lookup-failed :pr-create-failed :pr-unresolved :push-unresolved :pr-update-failed :exception]
            lookup [:exists :absent :unavailable]]
      (with-redefs [state/verify-source! (fn [& _] nil)
                    publisher/import! (fn [& _] nil)
                    publisher/signed-preparation! (fn [_ _ prepared] prepared)
                    publication/with-checkout! (fn [_config _record prepared _source operation] (operation "/tmp/worktree" prepared))
                    publisher/remote-publication! (fn [& _] (if (= :exception error)
                                                              (throw (ex-info "Publication response lost" {}))
                                                              {:success? false :errors [{:type error}]}))
                    github/find-pr (fn [& _] (case lookup
                                               :exists (f/pull-request :state "OPEN")
                                               :absent nil
                                               :unavailable (throw (ex-info "Lookup unavailable" {}))))]
        (let [outcome (publisher/publish! (state/configuration) "/tmp/source" record result "/tmp/bundle" identity)]
          (is (= "running" (:status outcome)))
          (is (= "publication_pending_reconciliation" (:reason outcome)))
          (when (= :exists lookup) (is (= 9 (:pr_number outcome)))))))))

(defn ^{:stratum 0} checkpoint-command! [path events fault _directory cmd & args]
  (case [cmd (first args)]
    ["git" "branch"] "oss-catalog-state"
    ["git" "add"] ""
    ["git" "diff"] "products/miniforge/implementations.json"
    ["bb" "catalog:sign"] (do (is (= "." _directory)) f/merged-sha)
    ["git" "push"] (let [saved (first (:attempts (state/json-file path nil)))]
                     (when (and (= fault :checkpoint) (= "running" (:status saved)))
                       (throw (ex-info "Checkpoint unavailable" {})))
                     (swap! events conj [(:status saved) (:signed_head saved)])
                     (when (and (= fault :checkpoint-response) (= "running" (:status saved)))
                       (throw (ex-info "Checkpoint response lost" {}))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} command-durably-binds-publication-to-the-attempt-before-push
  (doseq [fault [nil :checkpoint :checkpoint-response :publication]]
    (let [root (fs/create-temp-dir {:prefix "catalog-checkpoint-"})
          config (state/configuration)
          path #(state/state-path root config %)
          result (fs/path root "result.json")
          record (dissoc (f/record :status "running" :started_at "2026-12-19T00:00:00Z" :baseline_commit f/target-sha)
                         :pr_number :head_commit :adoption_head :experiment_passed :factory_review_passed)
          events (atom [])]
      (try
        (state/atomic-json! (path :catalog) {:schema_version 1 :cards []})
        (state/atomic-json! (path :assessment) {:target (:target-repo config) :assessments []})
        (state/atomic-json! (path :ledger) {:schema_version 1 :attempts [record]})
        (state/atomic-json! result {:schema_version 1 :id (:id record) :status "prepared"
                                    :factory_review_passed true :prepared {:branch (:branch record) :commit-sha f/source-sha}})
        (with-redefs [state/verify-source! (constantly nil)
                      state/execute! (partial checkpoint-command! (path :ledger) events fault)
                      publisher/import! (constantly nil)
                      publication/with-checkout! (fn [_ _ prepared _ op] (op "checkout" prepared))
                      publisher/remote-publication! (fn [_ _ _ prepared]
                                                      (swap! events conj [:publish (:commit-sha prepared)])
                                                      (when (= fault :publication) (throw (ex-info "Response lost" {})))
                                                      (publish! (atom nil) prepared nil))
                      github/find-pr (constantly nil)
                      command/published! (constantly nil)
                      command/write-outputs! (constantly nil)]
          (with-out-str (command/publish! {:opts {:id (:id record) :state root :source "source" :result result}})))
        (let [saved (first (get-in (state/snapshot root config) [:ledger :attempts]))]
          (is (= f/merged-sha (:signed_head saved)))
          (is (= (case fault
                   :checkpoint [["failed" f/merged-sha]]
                   :checkpoint-response [["running" f/merged-sha] ["failed" f/merged-sha]]
                   [["running" f/merged-sha] [:publish f/merged-sha]
                    [(if fault "running" "pr_open") f/merged-sha]])
                 @events)))
        (finally (fs/delete-tree root))))))

(defn ^{:stratum 1} bundle-fixture! []
  (let [{:keys [root baseline prepared]} (fixtures/fixture! false)
        output (str (fs/create-temp-dir {:prefix "catalog-worker-output-"}))
        receiving (str (fs/create-temp-dir {:prefix "catalog-publisher-"}))
        record (assoc (f/record) :status "running" :baseline_commit baseline :branch "feat/fixture")]
    (state/execute! root "git" "checkout" "-B" (:branch record))
    (write! root "feature.txt" "baseline")
    (write! root "components/example/src/example/core.clj" "(ns example.core)\n(def improved true)\n")
    (write! root "docs/pull-requests/fixture.md" "# Fixture\n")
    (state/execute! root "git" "add" "--" "feature.txt" "components" "docs")
    (state/execute! root "git" "commit" "-m" "Checkpoint")
    (state/execute! root "git" "clone" "--no-hardlinks" "--no-checkout" root receiving)
    (state/execute! receiving "git" "checkout" "--detach" baseline)
    (let [prepared (assoc prepared :branch (:branch record) :base-branch "main"
                          :commit-sha (state/execute! root "git" "rev-parse" "HEAD")
                          :code-artifacts [{:code/files [{:path "components/example/src/example/core.clj"}]}])
          result (assoc (worker/export! record output root prepared) :schema_version 1 :id (:id record))
          path (fs/path output "result.json")
          _ (state/atomic-json! path result)
          wire (state/json-file path nil)]
      {:root root :receiving receiving :output output :record record :result wire :wire-equal? (= result wire)})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} privileged-publisher-imports-only-a-bound-commit-and-never-runs-candidate-code
  (let [{:keys [root receiving output record result wire-equal?]} (bundle-fixture!)
        seen (atom nil)
        signed (apply str (repeat 40 "a"))
        checkpoint (atom nil)
        poisoned (update result :prepared assoc :executor {:host true} :worktree-path "/wrong"
                         :github-token "fixture-not-a-token" :context {:untrusted true})]
    (try
      (is wire-equal?)
      (with-redefs [state/verify-source! (fn [& _] nil)
                    publication/restore-publication-worktree! restore!
                    publication/commit-reviewed-tree! refuse-execution!
                    factory/execute! refuse-execution!
                    publisher/signed-preparation! (fn [directory attempt prepared]
                                                    (is (= record attempt))
                                                    (is (= (get-in result [:prepared :commit-sha])
                                                           (state/execute! directory "git" "rev-parse" "HEAD")))
                                                    (assoc prepared :commit-sha signed))
                    github/find-pr (constantly nil)
                    release/publish-committed-release (fn [prepared context]
                                                        (is (= signed @checkpoint))
                                                        (is (= (str "github.com/" (:target-repo (state/configuration)))
                                                               (:target-repository context)))
                                                        (publish! seen prepared context))]
        (let [outcome (publisher/publish! (state/configuration) receiving record poisoned
                                          (str (fs/path output "change.bundle")) #(reset! checkpoint %))]
          (is (= "pr_open" (:status outcome)))
          (is (= signed (:head_commit outcome) (:commit-sha @seen)))
          (is (not-any? #(contains? @seen %) [:executor :worktree-path :github-token :context]))
          (is (= (:baseline_commit record) (state/execute! receiving "git" "rev-parse" "HEAD"))))
        (reset! seen nil)
        (let [wrong (assoc-in result [:prepared :branch] "main")
              outcome (publisher/publish! (state/configuration) receiving record wrong
                                          (str (fs/path output "change.bundle")) refuse-execution!)]
          (is (= "failed" (:status outcome)))
          (is (nil? @seen))))
      (finally (doseq [path [root receiving output]] (fs/delete-tree path))))))
