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
   `HelperRules` throws, each pinned key is pinned on the fix loop's git
   commands, and a key exempt for some directions is judged for the rest."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-git-pins :as pins]
   [ai.miniforge.pr-lifecycle.fix-helper-match :as match]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-allowlist-file-is-checked-against-its-schema
  (testing "given the shipped file → it loads; given no link limit → the default; given no entry, another key, a program with a / or a space, another prefix, an arg with a space, a relative path, a pinned key without its pin, a pin of two kinds or of another kind, a pin on another reason, directions on a pinned key, no direction or another one, another reason or a regex that does not compile → each throws"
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
                   (with-exempt {:key "core\\.pager" :reason :pinned :by {:arg "--no-pager" :env "GIT_PAGER"}})
                   (with-exempt {:key "core\\.hookspath" :reason :pinned :by {:config "core.hooksPath" :env "GIT_X"}})
                   (with-exempt {:key "core\\.pager" :reason :pinned :by {:other "x"}})
                   (with-exempt {:key "alias\\..*" :reason :never-read :by {:config "alias.x"}})
                   (with-exempt {:key "core\\.pager" :reason :pinned :by {:arg "--no-pager"} :directions [:push]})
                   (with-exempt {:key "gpg\\.program" :reason :never-read :directions []})
                   (with-exempt {:key "gpg\\.program" :reason :never-read :directions [:clone]})
                   (with-exempt {:key "core\\.pager" :reason :other})
                   (with-entry {:keys ["credential\\.(helper"]})]]
        (is (thrown? Exception (sut/checked-rules bad)) (pr-str bad))))))

(deftest ^{:stratum 0} test-each-pinned-key-is-set-by-the-fix-loop-git-options
  (testing "given each pinned key of the shipped file → a -c pin names a key its regex matches and the pinned options set it with -c, an option pin is among the pinned options, and a variable pin is set for each transport and for none"
    (let [pinned (filter #(= :pinned (:reason %)) (:fix-helpers/exempt sut/rules))
          set-keys (set (for [[c kv] (partition 2 1 pins/pinned-args)
                              :when (= "-c" c)]
                          (str/lower-case (first (str/split kv #"=" 2)))))
          envs (map #(pins/pinned-env % "/usr/bin/ssh") ["https" "ssh" "file" nil])]
      (is (= #{:config :env :arg} (set (mapcat (comp keys :by) pinned))))
      (doseq [{:keys [key] {:keys [config env arg]} :by} pinned]
        (cond
          config (do (is (re-matches (re-pattern key) (str/lower-case config)) config)
                     (is (contains? set-keys (str/lower-case config)) config))
          env    (is (every? #(contains? % env) envs) env)
          :else  (is (some #{arg} pins/pinned-args) arg))))))

(deftest ^{:stratum 0} test-a-signer-key-is-judged-only-for-a-command-that-can-sign
  (testing "given the shipped file → gpg.program, gpg.openpgp.program, gpg.x509.program, gpg.ssh.program and gpg.ssh.defaultkeycommand judged for :local and not for :fetch or :push; gpg.mfprobe.program and credential.helper judged for all three"
    (let [judged? (fn [direction k] (match/judged? (sut/for-direction sut/rules direction) dag/command-config-keys k))]
      (doseq [k ["gpg.program" "gpg.openpgp.program" "gpg.x509.program" "gpg.ssh.program" "gpg.ssh.defaultkeycommand"]]
        (is (= [false false true] (mapv #(judged? % k) [:fetch :push :local])) k))
      (doseq [k ["gpg.mfprobe.program" "credential.helper"]]
        (is (= [true true true] (mapv #(judged? % k) [:fetch :push :local])) k)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
