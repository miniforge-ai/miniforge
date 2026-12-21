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
(ns ai.miniforge.gate.policy-pack-scope-test
  "The policy gate blocks on judge findings inside what a change edits, as
   [:governance :policy-judge :policy-judge/finding-scope] sets it: the lines it wrote,
   or the top-level forms it edits. It records findings elsewhere in the
   file, and findings the judge graded :minor, as warnings."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as event-stream]
   [ai.miniforge.gate.policy-pack :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path
  "The changed file every test judges."
  "src/demo/core.clj")

(def ^{:stratum 0} ^:private base-content
  "The file at the task base: form A on lines 3-6, form B on lines 8-10."
  (str "(ns demo.core)\n"
       "\n"
       "(defn a\n"
       "  []\n"
       "  ;; tmp\n"
       "  1)\n"
       "\n"
       "(defn b\n"
       "  []\n"
       "  2)\n"))

(def ^{:stratum 0} ^:private judge-rule
  "An acting rule with no :custom-fn, so the LLM judge evaluates it."
  {:rule/id          :test/judge
   :rule/enabled?    true
   :rule/severity    :high
   :rule/applies-to  {:phases #{:verify}}
   :rule/detection   {:type :custom}
   :rule/enforcement {:action :hard-halt :message "judge finding"}})

(defn- ^{:stratum 0} git!
  "Run git in DIR with no inherited GIT_* variables, so a test run from a
   hook cannot write to the enclosing repository."
  [dir & args]
  (apply shell/sh "git" "-C" (str dir)
         (concat args [:env (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))])))

(defn- ^{:stratum 0} findings-at
  "An analyze fn whose judge reports one finding in FILE per entry of
   LINES: a line, a map of the finding's other keys (its :line and
   :current quote), or nil for a finding with no line."
  [file lines]
  (fn [_llm-client _complete-fn _repo-path rule]
    {:rule/id    (:rule/id rule)
     :status     :completed
     :violations (mapv #(cond-> {:file file :rationale "finding"} (int? %) (assoc :line %) (map? %) (merge %))
                       lines)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} base-worktree
  "A temp git worktree with `path` committed as BASE, or with only a README
   when BASE is nil (so `path` is new). Returns [dir sha]."
  [base]
  (let [dir  (.toFile (java.nio.file.Files/createTempDirectory
                       "policy-scope" (make-array java.nio.file.attribute.FileAttribute 0)))
        file (io/file dir (if base path "README.md"))]
    (.mkdirs (.getParentFile file))
    (spit file (or base "base"))
    (git! dir "init" "-q")
    (git! dir "add" "-A")
    (git! dir "-c" "user.email=test@test" "-c" "user.name=test" "-c" "commit.gpgsign=false"
          "commit" "-q" "-m" "base")
    [dir (str/trim (:out (git! dir "rev-parse" "HEAD")))]))

(def ^{:stratum 1} ^:private edit-a
  "Changes form A's body only."
  (str/replace base-content "  1)" "  10)"))

(defn- ^{:stratum 1} check
  "The verify policy gate on CONTENT as the change to `path` in REPO
   ([dir base-sha] from `base-worktree`, deleted afterwards), with the
   judge reporting at LINES and rule evidence published to STREAM, if any.
   The governance setting [:policy-judge :policy-judge/finding-scope] is FINDING-SCOPE,
   :edited-forms unless given, whatever the host's config says."
  [[dir sha] {:keys [content worktree? stream finding-scope]
              :or {worktree? true finding-scope :edited-forms}} & lines]
  (let [artifact {:code/files     [{:path path :content content :action :modify}]
                  :code/base-refs [sha]}
        ctx      (cond-> {:policy-packs        [{:pack/id "scope-test" :pack/rules [judge-rule]}]
                          :llm-backend         :fake-client
                          :semantic-analyze-fn (findings-at path lines)}
                   worktree? (assoc :execution/worktree-path (str dir))
                   stream    (assoc :event-stream stream :workflow/id "wf-scope"))]
    (try
      (let [load-governance config/load-governance-config]
        (with-redefs [config/load-governance-config
                      (fn [config-key & opts]
                        (if (= :policy-judge config-key)
                          {:policy-judge/finding-scope finding-scope}
                          (apply load-governance config-key opts)))]
          (sut/check-policy-verify artifact ctx)))
      (finally (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} finding-outside-the-edited-form-warns-test
  (let [result (check (base-worktree base-content) {:content edit-a} 9)]
    (is (:passed? result))
    (is (empty? (:errors result)))
    (is (= [:test/judge] (map :code (:warnings result))))
    (is (str/includes? (-> result :warnings first :message) (str path ":9 — finding")))))

(deftest ^{:stratum 2} finding-inside-the-edited-form-blocks-test
  (let [result (check (base-worktree base-content) {:content edit-a} 4 9)]
    (is (not (:passed? result)))
    (is (= [:test/judge] (map :code (:errors result))))
    (testing "the blocking error names only the finding inside the edit"
      (is (= [4] (map :line (-> result :errors first :location :matches)))))))

(deftest ^{:stratum 2} a-finding-graded-minor-warns-test
  (testing "inside the edit, a finding the judge graded minor does not block"
    (let [result (check (base-worktree base-content) {:content edit-a} {:line 4 :semantic/grade :minor})]
      (is (:passed? result))
      (is (str/starts-with? (-> result :warnings first :message) "Graded minor by the judge"))))
  (testing "beside one graded major, only the major one blocks"
    (let [result (check (base-worktree base-content) {:content edit-a}
                        {:line 4 :semantic/grade :minor :rationale "shadows a core fn"}
                        {:line 5 :semantic/grade :major})]
      (is (not (:passed? result)))
      (is (= [5] (map :line (-> result :errors first :location :matches))))
      (is (= #{(str path ":4")} (set (re-seq #"src\S+:\d+" (-> result :warnings first :message)))))
      (is (str/includes? (-> result :warnings first :message) "shadows a core fn"))))
  (testing "with no line, the judge's 0, it is warned of by its file"
    (let [result (check (base-worktree base-content) {:content edit-a} {:line 0 :semantic/grade :minor})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) (str "(" path ")")))))
  (testing "outside the edit, it is warned of once, as outside the change"
    (let [result (check (base-worktree base-content) {:content edit-a} {:line 9 :semantic/grade :minor})]
      (is (:passed? result))
      (is (= 1 (count (:warnings result))))
      (is (str/starts-with? (-> result :warnings first :message) "Outside the forms")))))

(deftest ^{:stratum 2} demoted-finding-evidence-holds-no-judge-prose-test
  (testing "rule evidence names a demoted finding's site, while only the warning gives its rationale and quote"
    (let [stream   (event-stream/create-event-stream {:sinks []})
          captured (atom [])
          _        (event-stream/subscribe! stream :collector #(swap! captured conj %))
          result   (check (base-worktree base-content) {:content edit-a :stream stream}
                          {:line 9 :semantic/grade :minor :rationale "names s3cr3t" :current "  2)"})
          evidence (pr-str (filterv #(= :gate/rule-applied (:event/type %)) @captured))]
      (is (str/includes? (-> result :warnings first :message) "names s3cr3t  [  2)]"))
      (is (str/includes? evidence (str path ":10")))
      (is (not (str/includes? evidence "s3cr3t"))))))

(deftest ^{:stratum 2} with-edited-lines-a-finding-blocks-on-a-line-the-change-wrote-test
  (testing "given a finding on the written line and one elsewhere in its form → the first blocks,
            the second warns"
    (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :edited-lines} 4 6)]
      (is (not (:passed? result)))
      (is (= [6] (map :line (-> result :errors first :location :matches))))
      (is (str/starts-with? (-> result :warnings first :message) "Outside the lines this change wrote"))))
  (testing "given a form the change only deleted a line from → a finding anywhere in it blocks"
    (let [content (str/replace base-content "  ;; tmp\n" "")]
      (is (not (:passed? (check (base-worktree base-content) {:content content :finding-scope :edited-lines} 3))))
      (is (:passed? (check (base-worktree base-content) {:content content :finding-scope :edited-lines} 8)))))
  (testing "given a form the change cut a line from and wrote another in → a finding anywhere in it blocks"
    (let [content (-> base-content (str/replace "  ;; tmp\n" "") (str/replace "(defn a" "(defn aa"))]
      (is (not (:passed? (check (base-worktree base-content) {:content content :finding-scope :edited-lines} 5))))))
  (testing "given a form whose metadata line the change removed and that it wrote in → a finding anywhere in it blocks"
    (let [base (str/replace base-content "(defn b" "^:private\n(defn b")]
      (is (not (:passed? (check (base-worktree base) {:content (str/replace base-content "  2)" "  20)")
                                                      :finding-scope :edited-lines} 8))))))
  (testing "given one hunk that rewrites a and removes b's metadata line, and b written in → a finding in b blocks"
    (let [base "(ns demo.core)\n(def a 1)\n^:private\n(defn b\n  []\n  2)\n"]
      (is (not (:passed? (check (base-worktree base) {:content "(ns demo.core)\n(def a 2)\n(defn b\n  []\n  3)\n"
                                                      :finding-scope :edited-lines} 3))))))
  (testing "given b's metadata line removed above a blank line, and b written in → a finding in b blocks"
    (let [base "(ns demo.core)\n(def a 1)\n^:private\n\n(defn b\n  []\n  2)\n"]
      (is (not (:passed? (check (base-worktree base) {:content "(ns demo.core)\n(def a 1)\n\n(defn b\n  []\n  3)\n"
                                                      :finding-scope :edited-lines} 4))))))
  (testing "given one hunk that removes a form and rewrites the next one's first line → a finding in its body warns"
    (let [base "(ns demo.core)\n(def a 1)\n(def gone 0)\n(defn b\n  []\n  2)\n"]
      (is (:passed? (check (base-worktree base) {:content "(ns demo.core)\n(def a 1)\n(defn bb\n  []\n  2)\n"
                                                 :finding-scope :edited-lines} 5)))))
  (testing "given a new file → every line was written"
    (is (not (:passed? (check (base-worktree nil) {:content base-content :finding-scope :edited-lines} 9))))))

(deftest ^{:stratum 2} an-unknown-finding-scope-fails-the-gate-test
  (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :edited-line} 9)]
    (is (not (:passed? result)) "even a finding outside the edit blocks: nothing is scoped")
    (is (= [:policy-pack/finding-scope-invalid] (map :code (:errors result))))
    (is (= :edited-line (-> result :errors first :data :policy-judge/finding-scope)))
    (is (str/includes? (-> result :errors first :message) ":edited-line"))))

(deftest ^{:stratum 2} finding-on-an-added-line-between-forms-blocks-test
  (let [content (str/replace base-content "\n\n(defn b" "\n;; added\n\n(defn b")]
    (is (not (:passed? (check (base-worktree base-content) {:content content} 7))))))

(deftest ^{:stratum 2} removing-lines-inside-a-form-edits-that-form-test
  (let [content (str/replace base-content "  ;; tmp\n" "")]
    (is (not (:passed? (check (base-worktree base-content) {:content content} 4))))
    (is (:passed? (check (base-worktree base-content) {:content content} 8)))))

(deftest ^{:stratum 2} removing-metadata-above-a-form-edits-that-form-test
  (let [base    (str/replace base-content "(defn b" "^:private\n(defn b")
        content base-content]
    (is (not (:passed? (check (base-worktree base) {:content content} 9))))))

(deftest ^{:stratum 2} replacing-a-line-and-removing-the-next-prefix-edits-both-forms-test
  (let [base    "(ns demo.core)\n(def a 1)\n^:private\n(defn b\n  []\n  2)\n"
        content "(ns demo.core)\n(def a 2)\n(defn b\n  []\n  2)\n"]
    (is (not (:passed? (check (base-worktree base) {:content content} 4))))))

(deftest ^{:stratum 2} replacing-the-line-above-a-form-leaves-it-unedited-test
  (let [base    "(ns demo.core)\n(def a 1)\n(defn b\n  []\n  2)\n"
        content "(ns demo.core)\n(def a 2)\n(defn b\n  []\n  2)\n"]
    (is (:passed? (check (base-worktree base) {:content content} 4)))))

(deftest ^{:stratum 2} unwrapping-a-comment-form-edits-the-function-inside-test
  (let [base    "(ns demo.core)\n(comment\n  (defn f\n    []\n    1)\n  )\n"
        content "(ns demo.core)\n  (defn f\n    []\n    1)\n"]
    (is (not (:passed? (check (base-worktree base) {:content content} 3))))))

(deftest ^{:stratum 2} a-copy-inserted-above-its-original-is-the-one-in-scope-test
  (let [base    "(ns demo.core)\n(def a 1)\n(def b 2)\n"
        content "(ns demo.core)\n(def b 2)\n(def a 1)\n(def b 2)\n"]
    (is (not (:passed? (check (base-worktree base) {:content content} 2))) "the copy")
    (is (:passed? (check (base-worktree base) {:content content} 4)) "the original")))

(deftest ^{:stratum 2} a-finding-on-an-unchanged-trailing-blank-line-warns-test
  (is (:passed? (check (base-worktree (str base-content "\n\n")) {:content (str edit-a "\n\n")} 12))))

(deftest ^{:stratum 2} a-finding-is-scoped-on-the-line-it-quotes-test
  (let [content (str base-content "\n(defn c\n  []\n  3)\n")]
    (testing "cited on the added blank line after form b, quoting form b"
      (let [result (check (base-worktree base-content) {:content content} {:line 11 :current "  2)"})]
        (is (:passed? result))
        (is (str/includes? (-> result :warnings first :message) (str path ":10")))))
    (testing "cited on the same line, quoting the new form below it"
      (let [result (check (base-worktree base-content) {:content content} {:line 11 :current "(defn c"})]
        (is (not (:passed? result)))
        (is (= [12] (map :line (-> result :errors first :location :matches))))))))

(deftest ^{:stratum 2} duplicate-literal-content-blocks-test
  (let [content (str/replace edit-a "  10)" "  {:k 1 :k 2})")]
    (is (not (:passed? (check (base-worktree base-content) {:content content} 9))))))

(deftest ^{:stratum 2} new-file-blocks-on-any-line-test
  (is (not (:passed? (check (base-worktree nil) {:content base-content} 9)))))

(deftest ^{:stratum 2} unplaceable-findings-block-test
  (testing "a finding with no line, line 0, or a line past the file's last"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} nil))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} 0))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} 11)))))
  (testing "no worktree to diff against"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a :worktree? false} 9)))))
  (testing "content that does not parse"
    (is (not (:passed? (check (base-worktree base-content) {:content (str edit-a "(defn c\n")} 9))))))
