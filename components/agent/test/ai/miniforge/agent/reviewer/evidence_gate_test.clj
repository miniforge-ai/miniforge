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
(ns ai.miniforge.agent.reviewer.evidence-gate-test
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.reviewer.evidence-gate :as evidence-gate]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source-path
  "The changed source file the reviews below cite."
  "components/x/src/ai/x/store.clj")

(def ^{:stratum 0} ^:private spec-input
  "The reviewer's task in the review of a spec's whole change."
  {:task/criteria-evidence? true
   :task/acceptance-criteria ["Entries are logged" "The docs say so"]})

(def ^{:stratum 0} ^:private docs-path
  "The document the docs-only change below edits."
  "docs/store.md")

(def ^{:stratum 0} ^:private outside-path
  "A cited path that leads out of the worktree."
  "../outside.clj")

(def ^{:stratum 0} ^:private here
  "The path prefix that names the current directory."
  "./")

(def ^{:stratum 0} ^:private worktree-dir
  "A worktree path the tests compare and never read."
  "/work/tree")

(deftest ^{:stratum 0} every-reason-has-catalog-text-test
  (doseq [k (vals @#'evidence-gate/reason-keys)]
    (is (not= (name k) (msg/t k)) (str k " is missing from the agent message catalog"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} left-alone-root-test
  (testing "given a governed run → no directory: its host worktree holds the base, not the change"
    (is (nil? (evidence-gate/left-alone-root {:execution/mode :governed :execution/worktree-path worktree-dir}))))
  (testing "given any other run → its worktree, under either key"
    (is (= worktree-dir (evidence-gate/left-alone-root {:execution/mode :local :execution/worktree-path worktree-dir})))
    (is (= worktree-dir (evidence-gate/left-alone-root {:worktree-path worktree-dir})))))

(def ^{:stratum 1} ^:private artifact
  "A change to one source file."
  {:code/files [{:path source-path :action :modify
                 :content "(ns ai.x.store)\n\n(defn save [log entry]\n  (log/append! log entry))\n"}]})

(def ^{:stratum 1} ^:private logged
  "Evidence that the first criterion is met."
  {:criterion 1 :met? true :kind :behavior :file source-path
   :quote "(log/append! log entry)" :name "append!"})

(def ^{:stratum 1} ^:private detour-path
  "The changed source file, cited through a directory the worktree lacks."
  (str "missing/../" source-path))

(def ^{:stratum 1} ^:private documented
  "Evidence that the second criterion is met."
  {:criterion 2 :met? true :kind :file :file docs-path})

(def ^{:stratum 1} ^:private docs-change
  "A change to the docs alone: the logging they describe was already there."
  {:code/files [{:path docs-path :action :modify :content "Entries are logged.\n"}]})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} cited-evidence-test
  (is (= [logged] (evidence-gate/cited-evidence {:review/criteria-evidence [logged]})))
  (is (= [logged] (evidence-gate/cited-evidence {:review/criteria-evidence [(assoc logged :file detour-path)]})))
  (let [as-cited ["not an entry" (assoc logged :file "a\u0000b")]]
    (is (= as-cited (evidence-gate/cited-evidence {:review/criteria-evidence as-cited})) "an entry with no path to normalize, as cited"))
  (is (nil? (evidence-gate/cited-evidence {:review/criteria-evidence logged})))
  (is (nil? (evidence-gate/cited-evidence {}))))

(deftest ^{:stratum 2} approval-must-show-each-criterion-met-test
  (testing "given evidence for every criterion, citing a changed file by its path or another path to it → no finding"
    (doseq [file [source-path (str here source-path)]]
      (is (nil? (evidence-gate/findings (assoc spec-input :task/acceptance-criteria ["Entries are logged"])
                                        artifact {:review/criteria-evidence [(assoc logged :file file)]} :approved nil)))))
  (testing "given a change that records a file by another path to it → a citation of the file holds"
    (doseq [[change entry] [[artifact logged] [docs-change documented]]]
      (is (nil? (evidence-gate/findings (update spec-input :task/acceptance-criteria subvec 0 1)
                                        (update-in change [:code/files 0 :path] (partial str here))
                                        {:review/criteria-evidence [(assoc entry :criterion 1)]} :approved nil)))))
  (testing "given a criterion no entry cites → one finding, naming it and why"
    (let [[finding & more] (evidence-gate/findings spec-input artifact {:review/criteria-evidence [logged]}
                                                   :conditionally-approved nil)]
      (is (nil? more))
      (is (str/includes? finding "Acceptance criterion 2"))
      (is (str/includes? finding "The docs say so"))
      (is (str/includes? finding "cites no evidence"))))
  (testing "given a citation of a file in neither the change nor a worktree → a finding naming the file"
    (let [review {:review/criteria-evidence [(assoc logged :file "README.md")]}]
      (is (str/includes? (first (evidence-gate/findings spec-input artifact review :approved nil))
                         "the cited file README.md is in neither the change nor the repository")))))

(deftest ^{:stratum 2} criterion-met-before-the-change-test
  (let [root       (fs/create-temp-dir {:prefix "evidence-gate-"})
        repo       (str (fs/path root "repo"))
        met-before {:review/criteria-evidence [logged documented]}
        escaping   {:review/criteria-evidence [(assoc logged :file outside-path) documented]}]
    (try
      (fs/create-dirs (fs/parent (fs/path repo source-path)))
      (doseq [path [(fs/path repo source-path) (fs/path root (fs/file-name outside-path))]]
        (spit (str path) (:content (first (:code/files artifact)))))
      (testing "given a criterion met by a file the change left alone, as the worktree has it → no finding"
        (is (nil? (evidence-gate/findings spec-input docs-change met-before :approved repo))))
      (testing "given a cited path that leads out of the worktree → it is not read"
        (let [[finding & more] (evidence-gate/findings spec-input docs-change escaping :approved repo)]
          (is (nil? more))
          (is (str/includes? finding outside-path))))
      (testing "given a cited file the change left alone that passes the read limit, by any path to it → it is not read, and its finding names the path's normal form"
        (spit (str (fs/path repo source-path)) (apply str (:content (first (:code/files artifact))) (repeat @#'evidence-gate/max-evidence-bytes \;)))
        (let [absolute (str (fs/path repo source-path))]
          (doseq [[cited named] [[source-path source-path] [detour-path source-path] [absolute absolute]]]
            (is (some #(str/includes? % named) (evidence-gate/findings spec-input docs-change (assoc-in met-before [:review/criteria-evidence 0 :file] cited) :approved repo))))))
      (finally (fs/delete-tree root)))))

(deftest ^{:stratum 2} asks-evidence-only-of-a-spec-change-test
  (testing "given the spec's criteria and a changed file → evidence is asked for"
    (is (true? (evidence-gate/asks-evidence? spec-input artifact))))
  (testing "given a DAG task's review, no criteria, or no changed file → it is not"
    (is (false? (evidence-gate/asks-evidence? (dissoc spec-input :task/criteria-evidence?) artifact)))
    (is (false? (evidence-gate/asks-evidence? (dissoc spec-input :task/acceptance-criteria) artifact)))
    (is (false? (evidence-gate/asks-evidence? spec-input {:code/files []})))))

(deftest ^{:stratum 2} gate-checks-only-an-approval-of-a-spec-change-test
  (let [review {:review/criteria-evidence []}]
    (testing "given a rejection → nothing to check"
      (is (nil? (evidence-gate/findings spec-input artifact review :changes-requested nil))))
    (testing "given a review not asked for evidence (`asks-evidence?`) → nothing to check"
      (is (nil? (evidence-gate/findings (dissoc spec-input :task/criteria-evidence?) artifact review :approved nil))))))
