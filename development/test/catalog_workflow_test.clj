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
(ns catalog-workflow-test
  (:require [oss-operations :as operations]
            [catalog-lint :as lint]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} recovery-is-explicit-and-enters-the-trusted-cycle-as-data
  (let [workflow (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml"))
        turn (first (filter #(= "turn" (:id %)) (get-in workflow [:jobs :cycle :steps])))]
    (is (= false (get-in workflow [true :workflow_dispatch :inputs :fresh_after_id :required])))
    (is (= "${{ inputs.fresh_after_id }}" (get-in turn [:env :OSS_FRESH_AFTER_ID])))
    (is (str/includes? (:run turn) "--fresh-after-id \"$OSS_FRESH_AFTER_ID\""))
    (is (= false (get-in workflow [true :workflow_dispatch :inputs :retry_id :required])))
    (is (= "string" (get-in workflow [true :workflow_dispatch :inputs :retry_id :type])))
    (is (= "${{ inputs.retry_id }}" (get-in turn [:env :OSS_RETRY_ID])))
    (is (str/includes? (:run turn) "--retry-id \"$OSS_RETRY_ID\""))))

(deftest ^{:stratum 0} implementation-has-no-catalog-or-write-token-and-publishers-never-execute-it
  (let [workflow (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml"))
        jobs (:jobs workflow)
        worker (:implementation jobs)
        worker-text (pr-str worker)
        checkouts (filter #(str/starts-with? (get % :uses "") "actions/checkout@") (:steps worker))]
    (is (= "read" (get-in workflow [:permissions :contents])))
    (is (not-any? #{"write"} (vals (:permissions workflow))))
    (is (not-any? #{"write"} (vals (:permissions worker))))
    (is (not= "write" (get-in worker [:permissions :contents])))
    (is (nil? (get-in worker [:permissions :id-token])))
    (is (seq checkouts))
    (is (every? #(false? (get-in % [:with :persist-credentials])) checkouts))
    (is (not (str/includes? worker-text "HOMEBREW_APP")))
    (let [[reader tool revoke & factory] (:steps worker)
          after (pr-str (assoc worker :steps factory))]
      (is (= {:uses "actions/create-github-app-token@f418cff399f7aef4c2f0ad47e25ca7a6abbdd6fc"
              :id "reader"
              :with {:client-id "Iv23liQUf79NZq0mGIr1" :private-key "${{ secrets.MINIFORGE_CI_BOT_KEY }}"
                     :owner "miniforge-ai" :repositories "stratum-lint"
                     :permission-contents "read" :skip-token-revoke true}} reader))
      (is (= {:uses "actions/checkout@11d5960a326750d5838078e36cf38b85af677262"
              :with {:repository "miniforge-ai/stratum-lint" :ref lint/pin
                     :token "${{ steps.reader.outputs.token }}" :path "lint"
                     :sparse-checkout "clojure/src" :persist-credentials false}} tool))
      (is (= {:if "always() && steps.reader.outcome == 'success'"
              :env {:GH_TOKEN "${{ steps.reader.outputs.token }}"}
              :run "gh api --method DELETE installation/token"} (dissoc revoke :name)))
      (is (not (str/includes? after "steps.reader")))
      (is (every? #{"OSS_DISCOVERY_OPENROUTER_API_KEY" "OPENROUTER_API_KEY"}
                  (map second (re-seq #"secrets\.([A-Z_]+)" after))))
      (is (= ["bb catalog:isolated prepare"
              "bb catalog:isolated execute catalog:worker --source /job/source --worker"
              "bb catalog:isolated verify catalog:verify-worker /job/result.json"]
             (keep :run factory)))
      (is (str/includes? (get-in jobs [:cycle :if]) "inputs.lint_probe != true"))
      (is (every? #(= "inputs.lint_probe != true" (:if %)) (drop 3 factory))))
    (is (not (str/includes? worker-text "oss-catalog-state")))
    (is (str/includes? worker-text "--worker"))
    (is (str/includes? worker-text "catalog:isolated verify catalog:verify-worker"))
    (is (= "cycle" (:needs worker)))
    (is (= #{"cycle" "implementation"} (set (get-in jobs [:open-pr :needs]))))
    (doseq [job [:cycle :open-pr :publish]
            step (get-in jobs [job :steps])]
      (is (not= "true" (get-in step [:with :factory])))
      (is (not (re-find #"catalog\s+execute|catalog:experiment" (get step :run "")))))))

(deftest ^{:stratum 0} disposable-worker-signs-after-key-deletion-and-cleans-up-on-load-failure
  (doseq [fail? [false true]]
    (fs/with-temp-dir [root {:prefix "mf-key-"}]
      (let [dir (str root)
            key (str (fs/path root "catalog-worker"))
            env (str (fs/path root "runner-env"))
            pid (atom nil)
            shell process/shell
            run (fn [& args]
                  (when (and fail? (some #{"ssh-add"} args))
                    (is (fs/regular-file? key))
                    (throw (ex-info "Simulated ssh-add failure" {})))
                  (let [result (apply shell args)]
                    (when (some #{"ssh-agent"} args)
                      (reset! pid (second (re-find #"SSH_AGENT_PID=(\d+);" (:out result)))))
                    result))]
        (try
          (operations/command! dir "git" "init" "-q" "-b" "fixture")
          (operations/configure-repository! dir "Fixture" "factory@miniforge.ai")
          (with-redefs [process/shell run]
            (if fail?
              (is (thrown-with-msg? Exception #"Simulated ssh-add" (operations/worker-signing! dir dir env)))
              (operations/worker-signing! dir dir env)))
          (is (not (fs/exists? key)))
          (if fail?
            (is (not (fs/exists? env)))
            (let [socket (str/trim (str/replace-first (slurp env) "SSH_AUTH_SOCK=" ""))
                  opts {:dir dir :out :string :err :string
                        :extra-env {"SSH_AUTH_SOCK" socket "GIT_CONFIG_GLOBAL" (str (fs/path root "isolated"))}}]
              (is (= (str key ".sock") socket))
              (is (zero? (:exit (shell opts "git" "commit" "--allow-empty" "-m" "Worker fixture"))))
              (is (zero? (:exit (shell opts "git" "verify-commit" "HEAD"))))))
          (finally
            (is (some? @pid))
            (when @pid
              (shell {:extra-env {"SSH_AGENT_PID" @pid} :out :string} "ssh-agent" "-k")
              ;; The agent unlinks asynchronously. Finish that unlink before with-temp-dir walks the tree.
              (fs/delete-if-exists (str key ".sock")))))))))

(deftest ^{:stratum 0} only-a-prepared-worker-result-can-supply-a-commit-for-verification
  (let [sha (apply str (repeat 40 "a"))
        calls (atom [])]
    (with-redefs [operations/command! (fn [& args] (swap! calls conj args))]
      (doseq [status ["failed" "tabled"]]
        (operations/verify-worker! [(java.io.StringReader. (str "{\"status\":\"" status "\"}"))]))
      (is (thrown? Exception (operations/verify-worker! [(java.io.StringReader. "{\"status\":\"prepared\"}")])))
      (operations/verify-worker! [(java.io.StringReader.
                                   (str "{\"status\":\"prepared\",\"prepared\":{\"commit-sha\":\"" sha "\"}}"))])
      (is (= [["." "git" "verify-commit" "--" sha]] @calls)))))

(deftest ^{:stratum 0} discovery-only-grants-write-access-for-verified-publication
  (let [job (get-in (yaml/parse-string (slurp ".github/workflows/oss-discovery.yml")) [:jobs :catalog])
        step #(first (filter (fn [s] (= % (:id s))) (:steps job)))
        persist (step "persist")]
    (is (= "read" (get-in job [:permissions :contents])))
    (is (false? (get-in (step "state") [:with :persist-credentials])))
    (is (= "${{ github.token }}" (get-in (step "refresh") [:env :GH_TOKEN])))
    (is (= "write" (get-in (step "app") [:with :permission-contents])))
    (is (= "${{ steps.app.outputs.token }}" (get-in persist [:env :GH_TOKEN])))
    (is (= "${{ steps.app.outputs.app-slug }}" (get-in persist [:env :OSS_CATALOG_APP_SLUG])))
    (is (str/starts-with? (:run persist) "bb catalog:checkpoint-discovery "))
    (is (not (str/includes? (:run persist) "git commit")))))

(deftest ^{:stratum 0} all-checkpoints-and-pr-publication-use-the-token-issuing-app
  (let [jobs (:jobs (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml")))
        steps (mapcat #(get-in jobs [% :steps]) [:cycle :open-pr :publish])
        writers (filter #(re-find #"catalog (turn|publish|complete)|catalog:publish" (get % :run "")) steps)]
    (is (= 4 (count writers)))
    (doseq [step writers]
      (is (= "${{ steps.app.outputs.app-slug }}" (get-in step [:env :OSS_CATALOG_APP_SLUG])))
      (is (= "${{ steps.app.outputs.token }}" (get-in step [:env :GH_TOKEN]))))))

(deftest ^{:stratum 0} independent-receipt-artifacts-are-extracted-into-separate-directories
  (let [workflow (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml"))
        downloads (into {} (keep (fn [step]
                                  (when (str/starts-with? (get step :uses "") "actions/download-artifact@")
                                    [(get-in step [:with :name]) (get-in step [:with :path])])))
                        (get-in workflow [:jobs :publish :steps]))]
    (is (= "receipts/baseline" (get downloads "catalog-experiment-baseline")))
    (is (= "receipts/candidate" (get downloads "catalog-experiment-candidate")))))

(deftest ^{:stratum 0} trusted-jobs-require-only-the-catalogs-scoped-app-permissions
  (let [workflow (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml"))
        expected {:client-id "${{ vars.OSS_IMPROVEMENT_APP_CLIENT_ID }}"
                  :private-key "${{ secrets.OSS_IMPROVEMENT_APP_PRIVATE_KEY || secrets.CI_BOT_WRITE_PEM }}"
                  :owner "miniforge-ai"
                  :repositories "miniforge"
                  :permission-actions "read"
                  :permission-checks "read"
                  :permission-statuses "read"
                  :permission-contents "write"
                  :permission-pull-requests "write"}]
    (doseq [job [:cycle :open-pr :publish]]
      (let [tokens (filter #(str/starts-with? (get % :uses "") "actions/create-github-app-token@")
                           (get-in workflow [:jobs job :steps]))]
        (is (= 1 (count tokens)))
        (is (= "actions/create-github-app-token@f418cff399f7aef4c2f0ad47e25ca7a6abbdd6fc" (:uses (first tokens))))
        (is (= expected (:with (first tokens))))))))

(deftest ^{:stratum 0} test-check-after-deployment
  (let [jobs (:jobs (yaml/parse-string (slurp ".github/workflows/oss-improvement.yml")))
        [deployment check] (take-last 2 (get-in jobs [:publish :steps]))]
    (is (= "deployment" (:id deployment)))
    (is (= "${{ needs.cycle.outputs.id }}" (get-in check [:env :ATTEMPT_ID])))
    (is (= "${{ needs.cycle.outputs.status }}" (get-in check [:env :CYCLE_STATUS])))
    (is (str/includes? (:run check) "bb catalog:check-outcome"))))

(defn- ^{:stratum 0} attempt [status & {:as fields}]
  (merge {:id "current" :status status} fields))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-check-current-attempt
  (let [failed (attempt "failed")
        passed (attempt "pr_open" :experiment_passed true)
        old (assoc failed :id "older")
        accepted? #(operations/successful-turn? % "current" "running")]
    (is (accepted? [old passed]))
    (is (accepted? [(attempt "tabled" :reason "baseline_already_satisfied")]))
    (is (accepted? [(attempt "adopted" :experiment_passed true :merge_commit "merged")]))
    (doseq [records [[old] [failed] [failed passed] [(attempt "running")] [(attempt "adopted")]
                     [(attempt "tabled" :reason "ci_failed")] [(attempt "pr_open")]]]
      (is (false? (accepted? records))))
    (is (operations/successful-turn? [old] "" "daily_budget"))
    (is (operations/successful-turn? [] "" "no_candidate"))
    (is (false? (operations/successful-turn? [] "" "")))))
