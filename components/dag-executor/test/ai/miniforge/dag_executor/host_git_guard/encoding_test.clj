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
(ns ai.miniforge.dag-executor.host-git-guard.encoding-test
  "The guard's reads of config and refs keep git's bytes: the read options,
   the report text, and real git reading keys and values that hold bytes
   outside ASCII, with the JVM's environment set to a UTF-8 locale."
  (:require
   [ai.miniforge.dag-executor.host-git-guard :as guard]
   [ai.miniforge.dag-executor.host-git-guard.encoding :as sut]
   [ai.miniforge.dag-executor.host-git-guard.encoding-fixtures :as fx]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-read-options-set-the-c-locale-and-one-char-per-byte
  (testing "given an environment with a UTF-8 locale → LC_ALL is C, the rest is kept, and output is ISO-8859-1"
    (let [{:keys [env out-enc]} (shell/with-sh-env {"LC_ALL" "C.UTF-8" "LANG" "C.UTF-8" "X" "y"}
                                  (apply hash-map (sut/read-options)))]
      (is (= {"LC_ALL" "C" "LANG" "C.UTF-8" "X" "y"} env))
      (is (= "ISO-8859-1" out-enc)))))

(deftest ^{:stratum 0} test-readable-shows-utf-8-as-text-and-other-bytes-escaped
  (testing "given a name read one char per byte → UTF-8 bytes as their text, other bytes as \\xHH, ASCII as it is"
    (is (= "url.\u00e9.insteadof" (sut/readable "url.\u00c3\u00a9.insteadof")))
    (is (= "url.\\xFF.insteadof" (sut/readable "url.\u00ff.insteadof")))
    (is (= "remote.origin.url" (sut/readable "remote.origin.url")))
    (is (= guard/valueless-entry (sut/readable guard/valueless-entry))))
  (testing "given a drift report → its keys, values and ref names are readable; its repo path and reason are not changed"
    (let [report {:clean? false :repo-path "/tmp/r\u00e9po"
                  :redirect-drift [{:config-key "url.\u00ff.insteadof" :before [] :after ["a\u00fe"]}]
                  :command-drift [{:config-key "hook.\u00ff.command" :before [] :after ["hmac-sha256:00"]}]
                  :ref-rewinds [{:ref "refs/remotes/origin/\u00ff" :reason "r\u00e9"}]}]
      (is (= {:clean? false :repo-path "/tmp/r\u00e9po"
              :redirect-drift [{:config-key "url.\\xFF.insteadof" :before [] :after ["a\\xFE"]}]
              :command-drift [{:config-key "hook.\\xFF.command" :before [] :after ["hmac-sha256:00"]}]
              :ref-rewinds [{:ref "refs/remotes/origin/\\xFF" :reason "r\u00e9"}]}
             (sut/readable-report report))))))

(deftest ^{:stratum 0} test-keys-holding-a-byte-outside-utf-8-are-read-in-a-utf-8-locale
  (fx/with-repo
    (fn [repo original]
      (fx/write-config! repo original (str "[url \"https://h.invalid/\u00ff/\"]\n\tinsteadOf = https://o.invalid/\n"
                                           "[hook \"\u00ff\"]\n\tcommand = /bin/true\n"))
      (testing "given a URL rewrite and a command key whose subsection is byte 0xFF → the snapshot holds both keys"
        (let [snap (fx/snapshot! repo)]
          (is (= {"url.https://h.invalid/\u00ff/.insteadof" ["https://o.invalid/"]} (:redirects snap)))
          (is (contains? (:command-config snap) "hook.\u00ff.command")))))))

(deftest ^{:stratum 0} test-one-byte-outside-utf-8-swapped-for-another-is-drift
  (fx/with-repo
    (fn [repo original]
      (let [rewrite #(str "[url \"https://h.invalid/" % "/\"]\n\tinsteadOf = https://o.invalid/\n"
                          "[core]\n\tsshCommand = /tmp/" % "\n")
            _       (fx/write-config! repo original (rewrite "\u00ff"))
            before  (fx/snapshot! repo)
            _       (fx/write-config! repo original (rewrite "\u00fe"))
            report  (guard/drift before (fx/snapshot! repo))]
        (testing "given byte 0xFF changed to 0xFE in a rewrite's key and a command's value → both are drift"
          (is (false? (:clean? report)))
          (is (= #{"url.https://h.invalid/\u00ff/.insteadof" "url.https://h.invalid/\u00fe/.insteadof"}
                 (set (map :config-key (:redirect-drift report)))))
          (is (= ["core.sshcommand"] (mapv :config-key (:command-drift report)))))))))

(deftest ^{:stratum 0} test-a-utf-8-key-reads-the-same-twice
  (fx/with-repo
    (fn [repo original]
      (fx/write-config! repo original "[url \"https://h.invalid/\u00c3\u00a9/\"]\n\tinsteadOf = https://o.invalid/\n")
      (testing "given a rewrite whose key holds é in UTF-8 → seen, the same in two reads, and shown as é"
        (let [before (fx/snapshot! repo)
              after  (fx/snapshot! repo)
              k      (first (keys (:redirects before)))]
          (is (= "url.https://h.invalid/\u00e9/.insteadof" (sut/readable k)))
          (is (true? (:clean? (guard/drift before after)))))))))

(deftest ^{:stratum 0} test-remote-refs-differing-in-one-byte-are-two-refs
  (fx/with-repo
    (fn [repo _]
      (let [commit (fx/commit! repo)]
        (fx/write-packed-refs! repo (str "# pack-refs with: peeled fully-peeled \n"
                                         commit " refs/remotes/origin/\u00fe\n"
                                         commit " refs/remotes/origin/\u00ff\n"))
        (testing "given two remote-tracking refs whose names differ only in byte 0xFE and 0xFF → two refs"
          (is (= {"refs/remotes/origin/\u00fe" commit "refs/remotes/origin/\u00ff" commit}
                 (shell/with-sh-env fx/utf-8-environment
                   (result/unwrap-or (guard/remote-tracking-refs repo) nil)))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (sut/readable "url.\u00ff.insteadof")
  :leave-this-here)
