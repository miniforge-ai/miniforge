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
(ns ai.miniforge.gate.policy-pack-catalog-integration-test
  "The verify policy gate on a change to an EDN message catalog, with a
   real repository. The catalog's one top-level map holds the whole file,
   so a judge quote cut short inside a string must not reach the entries
   the change wrote."
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.gate.git-fixtures :refer [head-of temp-git-repo]]
            [ai.miniforge.gate.policy-pack :as policy-pack]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path
  "The catalog every test changes."
  "resources/messages/en-US.edn")

(def ^{:stratum 0} ^:private base-content
  "The catalog at the task base: entries on lines 2, 3 and 4."
  (str "{:messages\n"
       " {:warn/write-failed \"Warning: could not write the checkpoint; the run continues\"\n"
       "  :warn/other \"Something else\"\n"
       "  :warn/last \"The last entry\"}}\n"))

(def ^{:stratum 0} ^:private past-end
  "A line past the catalog's last, as a judge that miscounts may cite."
  40)

(def ^{:stratum 0} ^:private untouched-quote
  "The whole entry on line 2, which no change here touches: line 3 is
   beside a line each change rewrites."
  ":warn/write-failed \"Warning: could not write the checkpoint; the run continues\"")

(def ^{:stratum 0} ^:private judge-rule
  "An acting rule with no :custom-fn, so the LLM judge evaluates it."
  {:rule/id          :test/judge
   :rule/enabled?    true
   :rule/severity    :high
   :rule/applies-to  {:phases #{:verify}}
   :rule/detection   {:type :custom}
   :rule/enforcement {:action :hard-halt :message "judge finding"}})

(def ^{:stratum 0} ^:private content
  "The catalog as the change leaves it: `base-content` with an entry added
   on line 5, so the change touches lines 4 and 5."
  (str "{:messages\n"
       " {:warn/write-failed \"Warning: could not write the checkpoint; the run continues\"\n"
       "  :warn/other \"Something else\"\n"
       "  :warn/last \"The last entry\"\n"
       "  :warn/added \"Added by the change\"}}\n"))

(defn- ^{:stratum 0} finding-of
  "An analyze fn whose judge reports FINDING, its :line and :current quote,
   in FILE."
  [file finding]
  (fn [_llm-client _complete-fn _repo-path rule]
    {:rule/id    (:rule/id rule)
     :status     :completed
     :violations [(merge {:file file :rationale "finding"} finding)]}))

(defn- ^{:stratum 0} edited-lines-governance
  "LOAD, the governance config loader, with the :policy-judge config's
   finding scope set to :edited-lines, whatever the host's config says."
  [load config-key & opts]
  (if (= :policy-judge config-key)
    {:policy-judge/finding-scope :edited-lines}
    (apply load config-key opts)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check
  "The verify policy gate on the change to `path` from BASE to CHANGED,
   `base-content` to `content` unless given, in a repository whose HEAD
   holds BASE, with the judge reporting FINDING."
  ([finding] (check base-content content finding))
  ([base changed finding]
   (let [dir (temp-git-repo {path base})]
     (try
       (with-redefs [config/load-governance-config (partial edited-lines-governance config/load-governance-config)]
         (policy-pack/check-policy-verify
          {:code/files     [{:path path :content changed :action :modify}]
           :code/base-refs [(head-of dir)]}
          {:policy-packs            [{:pack/id "catalog-test" :pack/rules [judge-rule]}]
           :llm-backend             :fake-client
           :semantic-analyze-fn     (finding-of path finding)
           :execution/worktree-path dir}))
       (finally (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-entry-the-change-left-alone-warns-test
  (testing "quoted with its string cut short inside, as a judge may quote it"
    (let [result (check {:line 2 :current ":warn/write-failed \"Warning: could not write the checkpoint...\""})]
      (is (:passed? result))
      (is (str/includes? (str (-> result :warnings first :message)) (str path ":2")))))
  (testing "quoted with code left out between entries, it may reach the change and blocks"
    (is (not (:passed? (check {:line 2 :current ":warn/write-failed ... :warn/other"}))))))

(deftest ^{:stratum 2} the-entry-the-change-wrote-blocks-test
  (is (not (:passed? (check {:line 5 :current ":warn/added \"Added by ...\""})))))

(deftest ^{:stratum 2} cited-past-the-end-a-whole-quote-the-change-left-alone-warns-test
  (let [result (check {:line past-end :current untouched-quote})]
    (is (:passed? result))
    (is (str/includes? (str (-> result :warnings first :message)) "Already in the base"))))

(deftest ^{:stratum 2} cited-past-the-end-any-other-finding-blocks-test
  (testing "its quote cut short, though the entry it quotes is untouched"
    (is (not (:passed? (check {:line past-end :current ":warn/write-failed \"Warning: could not...\""})))))
  (testing "quoting the entry the change wrote"
    (is (not (:passed? (check {:line past-end :current ":warn/added \"Added by the change\""})))))
  (testing "quoting code the file does not hold"
    (is (not (:passed? (check {:line past-end :current ":warn/gone \"Gone\""})))))
  (testing "with no quote"
    (is (not (:passed? (check {:line past-end})))))
  (testing "on the line after the last, where the change removed an entry"
    (is (not (:passed? (check content base-content {:line 5 :current untouched-quote}))))
    (is (:passed? (check content base-content {:line past-end :current untouched-quote}))
        "further past the end, the same quote warns")))
