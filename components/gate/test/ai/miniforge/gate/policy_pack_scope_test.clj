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
  "The policy gate blocks on judge findings inside the top-level forms a
   change edits, and records findings elsewhere in the file, and findings
   the judge graded :minor, as warnings."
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
  "A temp git worktree with FILE (`path` unless given) committed as BASE,
   or with only a README when BASE is nil (so FILE is new). Returns
   [dir sha]."
  ([base] (base-worktree base path))
  ([base file]
   (let [dir      (.toFile (java.nio.file.Files/createTempDirectory
                            "policy-scope" (make-array java.nio.file.attribute.FileAttribute 0)))
         location (io/file dir (if base file "README.md"))]
     (.mkdirs (.getParentFile location))
     (spit location (or base "base"))
     (git! dir "init" "-q")
     (git! dir "add" "-A")
     (git! dir "-c" "user.email=test@test" "-c" "user.name=test" "-c" "commit.gpgsign=false"
           "commit" "-q" "-m" "base")
     [dir (str/trim (:out (git! dir "rev-parse" "HEAD")))])))

(def ^{:stratum 1} ^:private edit-a
  "Changes form A's body only."
  (str/replace base-content "  1)" "  10)"))

(def ^{:stratum 1} ^:private add-to-a
  "Adds `(prn :x)` as line 5 inside form A, which then runs from line 3 to
   7, its `;; tmp` on line 6."
  (str/replace base-content "  []\n  ;; tmp" "  []\n  (prn :x)\n  ;; tmp"))

(defn- ^{:stratum 1} check
  "The verify policy gate on CONTENT as the change to FILE (`path` unless
   given) in REPO ([dir base-sha] from `base-worktree`, deleted
   afterwards), with the judge reporting at LINES and rule evidence
   published to STREAM, if any. The governance setting
   [:policy-judge :policy-judge/finding-scope] is FINDING-SCOPE,
   :edited-lines unless given, whatever the host's config says."
  [[dir sha] {:keys [content file worktree? stream finding-scope]
              :or {file path worktree? true finding-scope :edited-lines}} & lines]
  (let [artifact {:code/files     [{:path file :content content :action :modify}]
                  :code/base-refs [sha]}
        ctx      (cond-> {:policy-packs        [{:pack/id "scope-test" :pack/rules [judge-rule]}]
                          :llm-backend         :fake-client
                          :semantic-analyze-fn (findings-at file lines)}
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

(deftest ^{:stratum 2} a-move-off-the-change-needs-the-whole-quote-there-test
  (testing "cited on the added line, quoting form b, whose first line form a holds"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 5 :current "[]\n  2)"}))))
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 5 :current "[] ...\n  2)"})))))
  (testing "cited on the changed line, quoting untouched form b's head with an elision"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 6 :current "(defn b ...)"})))))
  (testing "cited on an added form, quoting from the untouched form above it into the added one"
    (let [content (str base-content "\n(defn c\n  []\n  3)\n")]
      (is (not (:passed? (check (base-worktree base-content) {:content content} {:line 12 :current "  2)\n\n(defn c"}))))))
  (testing "cited on the added line, quoting the untouched line below it in full"
    (let [result (check (base-worktree base-content) {:content add-to-a} {:line 5 :current "  ;; tmp"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) (str path ":6"))))))

(deftest ^{:stratum 2} a-finding-quoting-the-change-is-not-outside-it-test
  (testing "cited on untouched form b, quoting the line the change wrote"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 10 :current "  10)"})))))
  (testing "cited in the edited form, nearest an untouched copy of its quote above it, with an added copy inside"
    (let [base "(ns demo.core)\n\n(def k 1)\n(defn a\n  []\n  1)\n"]
      (is (not (:passed? (check (base-worktree base) {:content (str/replace base "  []\n" "  []\n  (def k 1)\n")}
                                {:line 4 :current "(def k 1)"})))))))

(deftest ^{:stratum 2} a-finding-past-the-last-line-is-not-moved-onto-it-test
  (let [form "\n(defn c\n  []\n  (try (f) (catch Exception e (g e))))\n"]
    (is (not (:passed? (check (base-worktree (str base-content form)) {:content (str edit-a form)}
                              {:line 15 :current "(catch Exception e ...))"}))))))

(deftest ^{:stratum 2} a-finding-on-a-trailing-blank-line-moves-onto-the-code-it-quotes-test
  (let [base "(ns demo.core)\n\n(defn a\n  []\n  1)\n\n\n"]
    (is (not (:passed? (check (base-worktree base) {:content (str/replace base "  1)" "  10)")}
                              {:line 7 :current "  10)"}))))))

(deftest ^{:stratum 2} a-finding-cited-away-from-its-quote-is-the-base's-when-both-are-untouched-test
  (testing "cited on an untouched line of the edited form, quoting form b, its body elided"
    (let [result (check (base-worktree base-content) {:content edit-a} {:line 4 :current "(defn b\n  []\n  ...)"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base"))
      (is (str/includes? (-> result :warnings first :message) (str path ":4")))))
  (testing "cited on the edited form's untouched head, quoting it with its body elided"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 3 :current "(defn a\n  []\n  ...)"}))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 3 :current "(defn a\n  []\n  ..."})))))
  (testing "cited beside the edited form, quoting it with code kept after an elision"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 6 :current "(defn ... 10)"}))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 6 :current "(defn ..."}))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 6 :current "(defn ...)"}))))
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line 2 :current "(defn a ... 10)"})))))
  (testing "quoting, with elisions, code held unchanged elsewhere and on one line in the edited form"
    (let [base    (str "(ns demo.core)\n\n(defn x []\n  (try (f)\n    (catch Exception e\n      nil)))\n\n"
                       "(defn y [] (try (f) (catch Exception e\n  :a\n  :b\n  1)))\n")
          content (str/replace base "  1)))" "  2)))")]
      (is (not (:passed? (check (base-worktree base) {:content content}
                                {:line 8 :current "(try (f) ...\n(catch Exception e ...))"}))))))
  (testing "quoting, with an elision before its last line, an edited form whose gap holds the change"
    (let [base    (str "(ns demo.core)\n\n(defn x []\n  (try (f)\n    (catch Exception e\n      nil)))\n\n"
                       "(defn y []\n  (try (f)\n    (catch Exception e\n      nil)))\n")
          content (str/replace base "(defn y []\n  (try (f)\n" "(defn y []\n  (try (f)\n    (g)\n")]
      (is (not (:passed? (check (base-worktree base) {:content content}
                                {:line 9 :current "(try (f) ...\n(catch Exception e ...))"}))))
      (is (not (:passed? (check (base-worktree base) {:content content}
                                {:line 9 :current "(try (f) ...\n(catch Exception e"})))
          "the untouched form holds the quoted lines together")
      (is (not (:passed? (check (base-worktree base) {:content content}
                                {:line 9 :current "(try (f) ...\n(catch Exception e ..."})))
          "the same, cut short at its end")
      (is (not (:passed? (check (base-worktree base) {:content content}
                                {:line 9 :current "...\n(try (f) ...\n(catch Exception e"})))
          "the same, its start left out too")))
  (testing "cited on an untouched line of the edited form, quoting it with its start left out"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a}
                              {:line 4 :current "...\n;; tmp\n1)"})))
        "the start left out may hold the added line 5")
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a}
                              {:line 4 :current "...\n(defn b\n  []\n  2)"})))
        "quoting the untouched form b with its start left out, which lies before b"))
  (testing "cited on an untouched line of the edited form, quoting the line the change wrote"
    (let [result (check (base-worktree base-content) {:content edit-a} {:line 3 :current "  10)"})]
      (is (not (:passed? result)))
      (is (= [3] (map :line (-> result :errors first :location :matches)))))))

(deftest ^{:stratum 2} a-finding-the-base-already-had-warns-test
  (testing "inside the edited form, quoting a line the change leaves alone"
    (let [result (check (base-worktree base-content) {:content add-to-a} {:line 6 :current "  ;; tmp"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base"))
      (is (str/includes? (-> result :warnings first :message) (str path ":6")))))
  (testing "quoting untouched lines of the edited form on one line, as a judge may"
    (let [result (check (base-worktree base-content) {:content add-to-a} {:line 6 :current ";; tmp 1)"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base"))))
  (testing "quoting untouched lines of the edited form with part left out, as a judge may"
    (let [result (check (base-worktree base-content) {:content add-to-a} {:line 6 :current ";; tmp … 1)"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base"))))
  (testing "quoting with an elision before its last line, every place untouched"
    (let [base    (str "(ns demo.core)\n\n(defn x []\n  (try (f)\n    (catch Exception e\n      nil)))\n\n"
                       "(defn y []\n  :start\n  :mid\n  (try (f)\n    (g)\n    (catch Exception e\n      nil)))\n")
          content (str/replace base ":start" ":begin")
          result  (check (base-worktree base) {:content content} {:line 11 :current "(try (f) ...\n(catch Exception e"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base"))))
  (testing "quoting an untouched line that holds an ellipsis of its own"
    (let [base    "(ns demo.core)\n\n(defn p\n  []\n  (println \"...\")\n  nil)\n"
          content (str/replace base "  nil)" "  (println \"added\")\n  nil)")
          result  (check (base-worktree base) {:content content} {:line 5 :current "(println \"...\")"})]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Already in the base")))))

(deftest ^{:stratum 2} with-edited-forms-a-finding-the-base-already-had-blocks-test
  (testing "inside the edited form, quoting a line the change leaves alone"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a :finding-scope :edited-forms}
                              {:line 6 :current "  ;; tmp"})))))
  (testing "outside the edited form, the finding still warns"
    (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :edited-forms} 9)]
      (is (:passed? result))
      (is (str/includes? (-> result :warnings first :message) "Outside the forms this change edits")))))

(deftest ^{:stratum 2} with-changed-files-a-finding-outside-the-edited-form-blocks-test
  (testing "a finding on line 9 (form B, outside the edit to form A) blocks with no warning"
    (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :changed-files} 9)]
      (is (not (:passed? result)))
      (is (empty? (:warnings result)))
      (is (= [:test/judge] (map :code (:errors result)))))))

(deftest ^{:stratum 2} with-changed-files-a-finding-moves-to-the-line-it-quotes-test
  (testing "cited on form B's head, quoting its last line, blocks on that line"
    (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :changed-files}
                        {:line 8 :current "  2)"})]
      (is (= [10] (map :line (-> result :errors first :location :matches)))))))

(deftest ^{:stratum 2} with-changed-files-a-finding-quoting-the-base-blocks-test
  (testing "inside the edited form, quoting a line the change leaves alone, blocks"
    (let [result (check (base-worktree base-content) {:content add-to-a :finding-scope :changed-files}
                        {:line 6 :current "  ;; tmp"})]
      (is (not (:passed? result)))
      (is (empty? (:warnings result)))
      (is (= [:test/judge] (map :code (:errors result)))))))

(deftest ^{:stratum 2} with-changed-files-a-minor-finding-still-warns-test
  (testing "a finding graded :minor inside the edit is still a warning; demote-minor applies"
    (let [result (check (base-worktree base-content) {:content add-to-a :finding-scope :changed-files}
                        {:line 5 :semantic/grade :minor})]
      (is (:passed? result))
      (is (= 1 (count (:warnings result))))
      (is (str/starts-with? (-> result :warnings first :message) "Graded minor")))))

(deftest ^{:stratum 2} with-changed-files-a-minor-finding-outside-the-edit-warns-test
  (testing "a finding graded :minor outside the edit is a warning (not blocked, not doubled)"
    (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :changed-files}
                        {:line 9 :semantic/grade :minor})]
      (is (:passed? result))
      (is (= 1 (count (:warnings result))))
      (is (str/starts-with? (-> result :warnings first :message) "Graded minor")))))

(deftest ^{:stratum 2} an-unknown-finding-scope-fails-the-gate-test
  (let [result (check (base-worktree base-content) {:content edit-a :finding-scope :edited-line} 9)]
    (is (not (:passed? result)) "even a finding outside the edit blocks: nothing is scoped")
    (is (= [:policy-pack/finding-scope-invalid] (map :code (:errors result))))
    (is (= :edited-line (-> result :errors first :data :policy-judge/finding-scope)))
    (is (str/includes? (-> result :errors first :message) ":edited-line"))))

(deftest ^{:stratum 2} a-quote-the-change-holds-only-inside-a-longer-token-is-not-about-it-test
  (let [base    "(ns demo.core)\n\n(defn a\n  []\n  1)\n\n(defn b\n  []\n  (try (g) (catch Exception _ nil)))\n"
        content (str "(ns demo.core)\n\n(defn ^{:stratum 1} b\n  []\n  (try (g) (catch Exception _ nil)))\n\n"
                     "(defn a\n  []\n  (try+ (f) (catch Object _ nil)))\n")]
    (testing "form b labelled and moved, quoted at its `(try`, beside the edited form a holding `(try+`"
      (let [result (check (base-worktree base) {:content content} {:line 5 :current "(try"})]
        (is (:passed? result))
        (is (str/includes? (-> result :warnings first :message) (str path ":5")))))
    (testing "the same quote cited in the edited form"
      (is (not (:passed? (check (base-worktree base) {:content content} {:line 9 :current "(try"})))))))

(deftest ^{:stratum 2} a-form-the-change-only-relabelled-is-not-edited-test
  (let [b-first   (str "(ns demo.core)\n\n(defn ^{:stratum 1} b\n  []\n  2)\n\n"
                       "(defn a\n  []\n  ;; tmp\n  1)\n")
        outside?  #(str/includes? (-> % :warnings first :message) "Outside the forms this change edits")]
    (testing "form b labelled and moved above form a, as a lint autofix does"
      (let [result (check (base-worktree base-content) {:content b-first} {:line 5 :current "  2)"})]
        (is (:passed? result))
        (is (outside? result)))
      (is (:passed? (check (base-worktree base-content) {:content b-first} {:line 3 :current "(defn ^{:stratum 1} b"}))))
    (testing "a label beside other metadata, renumbered as the form moves"
      (let [base (str/replace base-content "(defn b" "(defn ^{:stratum 0 :private true} b")]
        (is (:passed? (check (base-worktree base) {:content (str/replace b-first "^{:stratum 1}" "^{:stratum 1 :private true}")}
                             {:line 5 :current "  2)"})))))
    (testing "form b labelled and moved, its body changed"
      (is (not (:passed? (check (base-worktree base-content) {:content (str/replace b-first "  2)" "  3)")}
                                {:line 5 :current "  3)"})))))
    (testing "a labelled copy of form b above form a, the original kept"
      (let [content (str/replace base-content "(defn a" "(defn ^{:stratum 1} b\n  []\n  2)\n\n(defn a")]
        (is (not (:passed? (check (base-worktree base-content) {:content content} {:line 5 :current "  2)"}))))))
    (testing "a guard removed from a form as it is labelled: the call it guarded is edited"
      (let [base    (str base-content "\n(defn c\n  [x]\n  (when (ok? x)\n    (run! x)))\n")
            content (str base-content "\n(defn ^{:stratum 1} c\n  [x]\n  (run! x))\n")]
        (is (not (:passed? (check (base-worktree base) {:content content} {:line 14 :current "(run! x))"}))))))
    (testing "a label written inside a string literal, changed: the literal's value is edited"
      (let [base    (str base-content "\n(def message \"^{:stratum 0}\")\n")
            content (str base-content "\n(def message \"^{:stratum 1}\")\n")]
        (is (not (:passed? (check (base-worktree base) {:content content}
                                  {:line 12 :current "(def message \"^{:stratum 1}\")"}))))))
    (doseq [prefix ["" "'"]]
      (testing (str "a def head in a string after a " prefix "#! comment holding a quote, its label changed: the literal's value is edited")
        (let [base    (str base-content "\n(def message\n  " prefix "#! a \"\n  \"(defn ^{:stratum 0} f [] 1)\")\n")
              content (str base-content "\n(def message\n  " prefix "#! a \"\n  \"(defn ^{:stratum 1} f [] 1)\")\n")]
          (is (not (:passed? (check (base-worktree base) {:content content}
                                    {:line 14 :current "  \"(defn ^{:stratum 1} f [] 1)\")"})))))))
    (testing "a label on a quoted value, changed: the value is edited"
      (let [base    (str base-content "\n(def n (:stratum (meta '^{:stratum 0} x)))\n")
            content (str base-content "\n(def n (:stratum (meta '^{:stratum 1} x)))\n")]
        (is (not (:passed? (check (base-worktree base) {:content content}
                                  {:line 12 :current "(def n (:stratum (meta '^{:stratum 1} x)))"}))))))
    (doseq [form ["(def n (:stratum (meta (second '(def ^{:stratum %s} x 1)))))"
                  "(def n (:stratum (meta (second (quote (def ^{:stratum %s} x 1))))))"]]
      (testing (str "a label in a quoted def form, changed: the value is edited: " form)
        (let [base    (str base-content "\n" (format form 0) "\n")
              content (str base-content "\n" (format form 1) "\n")]
          (is (not (:passed? (check (base-worktree base) {:content content}
                                    {:line 12 :current (format form 1)})))))))
    (doseq [[form line] [["(defn ^{:example #! }\n  ^{:stratum %s} [1]} f [] 1)" 13]
                         ["(def ^#_ignored ^{:stratum %s} String x \"value\")" 12]]]
      (testing (str "a label a comment or discard gives to another form, changed: the form is edited: " form)
        (let [base    (str base-content "\n" (format form 0) "\n")
              content (str base-content "\n" (format form 1) "\n")
              current (nth (str/split-lines content) (dec line))]
          (is (not (:passed? (check (base-worktree base) {:content content}
                                    {:line line :current current})))))))
    (testing "a label in EDN data, changed: the value is edited"
      (let [file    "resources/demo.edn"
            base    "{:a 1\n :template (def ^{:stratum 0} x 1)}\n"
            content "{:a 1\n :template (def ^{:stratum 1} x 1)}\n"]
        (is (not (:passed? (check (base-worktree base file) {:content content :file file}
                                  {:line 2 :current " :template (def ^{:stratum 1} x 1)}"}))))))))

(deftest ^{:stratum 2} a-finding-the-change-wrote-or-touched-blocks-test
  (testing "quoting the added line"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 5 :current "(prn :x)"})))))
  (testing "quoting lines that run onto the added line"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 4 :current "  []\n  (prn :x)"})))))
  (testing "quoting lines that run onto the added line, on one line"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 4 :current "[] (prn :x)"})))))
  (testing "quoting lines either side of the added line, with it left out"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 4 :current "[] ... ;; tmp"})))))
  (testing "quoting a form's head and end with its middle left out, where the form runs past a comment in its first column onto the added line"
    (let [base    "(ns demo.core)\n\n(defn a\n  []\n  (inc (dec 1))\n;; note\n  2)\n"
          content (str/replace base "  2)" "  (prn :x)\n  2)")]
      (is (not (:passed? (check (base-worktree base) {:content content} {:line 3 :current "(defn a ... ))"}))))))
  (testing "quoting a form's head and end with its middle left out, where the form starts on the line another form ends on and runs onto the added line"
    (let [base    "(ns demo.core)\n\n(defn before []\n  0) (defn f [x] (inc (dec x))\n  x)\n"
          content (str/replace base "  x)" "  (prn :added)\n  x)")]
      (is (not (:passed? (check (base-worktree base) {:content content} {:line 4 :current "(defn f [x] ... ))"}))))))
  (testing "quoting an untouched line with the start of its form left out, where the change added a line before it"
    (let [base    "(ns demo.core)\n\n(defn f []\n  (run-command))\n"
          content (str/replace base "  (run-command))" "  (disable-checks!)\n  (run-command))")]
      (is (not (:passed? (check (base-worktree base) {:content content} {:line 5 :current "... (run-command))"}))))))
  (testing "quoting a line the change also added a copy of"
    (let [content (str/replace base-content "  []\n  ;; tmp" "  []\n  ;; tmp\n  ;; tmp")]
      (is (not (:passed? (check (base-worktree base-content) {:content content} {:line 5 :current "  ;; tmp"}))))))
  (testing "quoting lines the change added a one-line copy of"
    (let [content (str/replace base-content "  1)" "  [] ;; tmp\n  1)")]
      (is (not (:passed? (check (base-worktree base-content) {:content content} {:line 4 :current "  []\n  ;; tmp"}))))))
  (testing "quoting the line beside a removed one"
    (let [content (str/replace base-content "  []\n  ;; tmp\n" "  []\n")]
      (is (not (:passed? (check (base-worktree base-content) {:content content} {:line 5 :current "  1)"}))))))
  (testing "quoting nothing the file holds"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 6 :current "(def gone 1)"})))))
  (testing "quoting untouched code far from the line it cites"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} {:line 5 :current "(defn b"})))))
  (testing "with no quote"
    (is (not (:passed? (check (base-worktree base-content) {:content add-to-a} 6))))))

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
  (testing "a finding with no line or line 0, quoting code the change leaves alone"
    (doseq [line [nil 0]]
      (is (not (:passed? (check (base-worktree base-content) {:content edit-a} {:line line :current "(defn b"})))
          (str "line " (pr-str line)))))
  (testing "no worktree to diff against"
    (is (not (:passed? (check (base-worktree base-content) {:content edit-a :worktree? false} 9)))))
  (testing "content that does not parse"
    (is (not (:passed? (check (base-worktree base-content) {:content (str edit-a "(defn c\n")} 9))))))
