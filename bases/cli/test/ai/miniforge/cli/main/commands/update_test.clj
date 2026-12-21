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
(ns ai.miniforge.cli.main.commands.update-test
  "`mf update` picks the way to update from how this copy was installed,
   and reports each outcome."
  (:require
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.commands.update :as sut]
   [ai.miniforge.cli.update.install :as install]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} direct
  {:version "2026.12.16.1"
   :jar     "/home/a/.local/lib/miniforge/miniforge.jar"
   :method  :direct
   :os      "Linux"})

(def ^{:stratum 0} release
  {:tag_name "v2026.12.17.1"
   :assets [{:name "miniforge-linux-x86_64" :browser_download_url "https://example.test/jar"}
            {:name "miniforge-linux-x86_64.sha256"
             :browser_download_url "https://example.test/jar.sha256"}]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-update
  "Run `update-cmd` with `opts` for an `install`, with `stubs` (var to fn)
   in place. Returns the exit code (:no-exit when none), the commands run
   and the output on stdout and stderr."
  [install opts stubs]
  (let [code     (atom :no-exit)
        commands (atom [])
        out      (java.io.StringWriter.)
        err      (java.io.StringWriter.)]
    (with-redefs-fn (merge {#'sut/current-install (constantly install)
                            #'shared/exit! (fn [c] (reset! code c) nil)
                            #'install/run-command! (fn [c] (swap! commands conj c) 0)
                            #'install/fetch-latest-release (constantly release)
                            #'install/replace-jar! (constantly :updated)
                            #'install/rollback! (constantly :rolled-back)}
                           stubs)
      (fn []
        (binding [*out* out *err* err]
          (sut/update-cmd opts))))
    {:exit @code :commands @commands :out (str out) :err (str err)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} package-manager-installs-test
  (testing "Homebrew and Scoop run their own upgrade"
    (is (= [["brew" "upgrade" "miniforge"]]
           (:commands (run-update (assoc direct :method :homebrew) {} {}))))
    (is (= [["scoop" "update" "miniforge"]]
           (:commands (run-update (assoc direct :method :scoop) {} {})))))
  (testing "a failed upgrade exits with its code"
    (is (= 3 (:exit (run-update (assoc direct :method :homebrew) {}
                                {#'install/run-command! (constantly 3)})))))
  (testing "rollback is left to the package manager"
    (is (= 1 (:exit (run-update (assoc direct :method :scoop) {:rollback true} {}))))))

(deftest ^{:stratum 2} source-checkout-test
  (let [{:keys [exit commands out]} (run-update (assoc direct :method :source :jar nil) {} {})]
    (is (= :no-exit exit))
    (is (empty? commands))
    (is (str/includes? out "git pull"))))

(deftest ^{:stratum 2} local-build-test
  (testing "a jar without a release version is not replaced"
    (let [replaced (atom false)
          {:keys [exit out]} (run-update (assoc direct :version "dev") {}
                                         {#'install/replace-jar! (fn [& _] (reset! replaced true))})]
      (is (= :no-exit exit))
      (is (not @replaced))
      (is (str/includes? out "local build")))))

(deftest ^{:stratum 2} direct-install-test
  (testing "a newer release replaces the jar"
    (let [{:keys [exit out]} (run-update direct {} {})]
      (is (= :no-exit exit))
      (is (str/includes? out "2026.12.17.1"))))
  (testing "the latest release already installed changes nothing"
    (let [replaced (atom false)
          {:keys [exit out]} (run-update (assoc direct :version "2026.12.17.1") {}
                                         {#'install/replace-jar! (fn [& _] (reset! replaced true))})]
      (is (= :no-exit exit))
      (is (not @replaced))
      (is (str/includes? out "2026.12.17.1"))))
  (testing "no download for this platform exits 1"
    (is (= 1 (:exit (run-update (assoc direct :os "Windows 11") {} {})))))
  (testing "no answer from GitHub, or a bad checksum, exits 1"
    (is (= 1 (:exit (run-update direct {} {#'install/fetch-latest-release (constantly nil)}))))
    (is (= 1 (:exit (run-update direct {} {#'install/replace-jar! (constantly :checksum-mismatch)}))))))

(deftest ^{:stratum 2} direct-rollback-test
  (is (= :no-exit (:exit (run-update direct {:rollback true} {}))))
  (is (= 1 (:exit (run-update direct {:rollback true}
                              {#'install/rollback! (constantly :no-previous)})))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.main.commands.update-test))
