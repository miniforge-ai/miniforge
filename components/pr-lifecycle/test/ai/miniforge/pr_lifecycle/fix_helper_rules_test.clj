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
(ns ai.miniforge.pr-lifecycle.fix-helper-rules-test
  "The helper allowlist: the shipped file loads, a file that does not fit
   `HelperRules` throws, and each pinned key is pinned on the fix loop's
   git commands."
  (:require
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as sut]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-allowlist-file-is-checked-against-its-schema
  (testing "given the shipped file → it loads; given no link limit → the default; given no entry, another key, a program with a / or a space, another prefix, an arg with a space, a relative path, a pinned key without its pin, a pin on another reason, another reason or a regex that does not compile → each throws"
    (let [ok (dissoc sut/rules :fix-helpers/max-links)
          entry (first (:fix-helpers/entries ok))
          with-entry #(assoc ok :fix-helpers/entries [(merge entry %)])
          with-exempt #(assoc ok :fix-helpers/exempt [%])]
      (is (some #(= "git-lfs" (:program %)) (:fix-helpers/entries sut/rules)))
      (is (= sut/default-max-links (:fix-helpers/max-links (sut/checked-rules ok))))
      (doseq [bad [(assoc ok :fix-helpers/entries []) (assoc ok :fix-helpers/other 1)
                   (with-entry {:program "bin/gh"}) (with-entry {:program "g h"}) (with-entry {:prefix "?"})
                   (with-entry {:args ["a b"]}) (with-entry {:paths ["bin/gh"]})
                   (with-exempt {:key "core\\.pager" :reason :pinned})
                   (with-exempt {:key "alias\\..*" :reason :never-read :pin "alias.x"})
                   (with-exempt {:key "core\\.pager" :reason :other})
                   (with-entry {:keys ["credential\\.(helper"]})]]
        (is (thrown? Exception (sut/checked-rules bad)) (pr-str bad))))))

(deftest ^{:stratum 0} test-each-pinned-key-is-set-by-the-fix-loop-git-options
  (testing "given each pinned key of the shipped file → its regex matches its pin, and the fix loop's git options set that pin with -c"
    (let [pins (set (for [[c kv] (partition 2 1 git-dir/hooks-disabled-args)
                          :when (= "-c" c)]
                      (str/lower-case (first (str/split kv #"=" 2)))))]
      (doseq [{:keys [key pin]} (filter #(= :pinned (:reason %)) (:fix-helpers/exempt sut/rules))]
        (is (re-matches (re-pattern key) (str/lower-case pin)) pin)
        (is (contains? pins (str/lower-case pin)) pin)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
