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
(ns ai.miniforge.pr-lifecycle.fix-signer-test
  "The signer options for a :local command, found in directories the rows
   build: no program runs."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-signer :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} entry
  "A local-config listing entry `k` = `v`."
  [k v]
  {:scope "local" :origin "file:.git/config" :key k :value v})

(defn- ^{:stratum 0} with-dirs
  "Call `f` with `at`, which joins a name to a new temp dir holding wt
   (the worktree), gd (its git dir), exec (git's exec path) and bin, and
   `ctx-for`, the `fix-helper-paths/context` for wt and gd with PATH the
   entries given. The temp dir is deleted after."
  [f]
  (let [base (fs/create-temp-dir {:prefix "fix-signer-"})
        at #(str (fs/path base %))]
    (try
      (doseq [d ["wt" "gd" "exec" "bin"]] (fs/create-dirs (at d)))
      (f at (fn [& path] (helper-paths/context (at "wt") [(at "gd")] {"PATH" (apply str (interpose ":" path))}
                           (at "exec") 40)))
      (finally (fs/delete-tree base)))))

(defn- ^{:stratum 0} program!
  "An executable file at `p`."
  [p]
  (spit p "#!/bin/sh\n")
  (fs/set-posix-file-permissions p "rwxr-xr-x"))

(defn ^{:stratum 0} base [fmt] ["-c" (str "gpg.format=" fmt) "-c" "gpg.ssh.defaultKeyCommand="])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-signing-format-is-the-last-one-set
  (testing "given no gpg.format, and two → openpgp, and the last"
    (is (= ["openpgp" "ssh"] (map sut/signing-format [[] [(entry "gpg.format" "x509") (entry "gpg.format" "ssh")]])))))

(deftest ^{:stratum 1} test-the-signer-git-runs-is-pinned-to-the-file-judged
  (with-dirs
    (fn [at ctx-for]
      (doseq [n ["gpg" "gpg2" "gpgsm" "ssh-keygen"]] (program! (at (str "bin/" n))))
      (let [ctx (ctx-for (at "bin"))
            pins #(:data (sut/pins % ctx))
            pinned (fn [fmt k v] (conj (base fmt) "-c" (str "gpg." fmt "." k "=" v)))]
        (testing "given no program key for openpgp, x509 or ssh → the format, an empty default-key command, and the format's program as the file found on PATH"
          (is (= (pinned "openpgp" "program" (at "bin/gpg")) (pins [])))
          (is (= (pinned "x509" "program" (at "bin/gpgsm")) (pins [(entry "gpg.format" "x509")])))
          (is (= (pinned "ssh" "program" (at "bin/ssh-keygen")) (pins [(entry "gpg.format" "ssh")]))))
        (testing "given the format's program key set → that value pinned, a bare name as the file found and a path as written; of gpg.program and gpg.openpgp.program the last; another format's key → the default"
          (is (= (pinned "openpgp" "program" (at "bin/gpg2")) (pins [(entry "gpg.program" "gpg2")])))
          (is (= (pinned "openpgp" "program" "/opt/gpg") (pins [(entry "gpg.openpgp.program" "gpg2")
                                                                (entry "gpg.program" "/opt/gpg")])))
          (is (= (pinned "ssh" "program" (at "bin/ssh-keygen"))
                 (pins [(entry "gpg.format" "ssh") (entry "gpg.ssh.program" "ssh-keygen")])))
          (is (= (pinned "x509" "program" (at "bin/gpgsm")) (pins [(entry "gpg.format" "x509") (entry "gpg.program" "gpg2")]))))
        (testing "given a format git does not take → that format and the empty default-key command, and no signer runs"
          (is (= (base "bogus") (pins [(entry "gpg.format" "bogus")]))))
        (testing "given no file of the program's name on a safe PATH and exec path → the program pinned empty, which git cannot run"
          (is (= (pinned "openpgp" "program" "") (:data (sut/pins [] (ctx-for (at "exec")))))))))))

(deftest ^{:stratum 1} test-a-signer-the-worktree-can-change-is-refused
  (with-dirs
    (fn [at ctx-for]
      (program! (at "wt/gpg"))
      (fs/create-sym-link (at "bin/gpg") (at "wt/gpg"))
      (let [code #(get-in (sut/pins %1 %2) [:error :data :problem])]
        (testing "given the program's name on PATH linked into the worktree, by default or as the key's bare value → refused"
          (is (= [:fix/signer-unsafe :fix/signer-unsafe]
                 (map #(code % (ctx-for (at "bin"))) [[] [(entry "gpg.program" "gpg")]]))))
        (testing "given no file of that name and a PATH entry in the worktree, or an empty one → refused, since a file added there later would run"
          (is (= [:fix/signer-unsafe :fix/signer-unsafe]
                 (map #(code [] (ctx-for (at "exec") %)) [(at "wt") ""]))))
        (testing "given the key set to a path → that path pinned whatever PATH holds: the helper check judged it"
          (is (dag/ok? (sut/pins [(entry "gpg.program" "/opt/gpg")] (ctx-for (at "bin") (at "wt"))))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
