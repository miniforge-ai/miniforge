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
(ns ai.miniforge.cli.workflow-runner.sandbox-clone-target-test
  "Which repository a container clones for a spec, and the refusal of a
   governed run that has none."
  (:require
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private cwd-url "https://github.com/o/cwd.git")

(def ^{:stratum 0} ^:private spec-url "https://github.com/o/spec.git")

(defn- ^{:stratum 0} url-for
  "The URL inferred for `spec` when `origins` maps a directory to the
   `origin` of the repository holding it."
  [origins spec]
  (with-redefs-fn {#'sut/git-remote-url origins}
    #(sut/infer-repo-url spec {})))

(deftest ^{:stratum 0} only-a-governed-run-needs-a-repository-to-clone-test
  (let [spec {:spec/source-dir "/spec-repo/work"}]
    (testing "given a governed run with no URL → it is refused, naming the directory and the setting"
      (let [message (try+ (sut/refuse-missing-repo-url-when-governed! :governed spec nil)
                          (catch [:anomaly/category :anomalies/incorrect] {:anomaly/keys [message]}
                            message))]
        (is (str/includes? message "/spec-repo/work"))
        (is (str/includes? message ":spec/repo-url"))))
    (testing "given a governed run with a URL, or a local run without one → it goes on"
      (is (nil? (sut/refuse-missing-repo-url-when-governed! :governed spec "https://github.com/o/r.git")))
      (is (nil? (sut/refuse-missing-repo-url-when-governed! :local spec nil))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-spec-repositorys-origin-is-cloned-test
  (testing "given a spec in another repository → that repository's origin"
    (is (= spec-url (url-for {"." cwd-url "/spec-repo/work" spec-url}
                             {:spec/source-dir "/spec-repo/work"}))))
  (testing "given a spec whose repository has no origin → none, not the working directory's"
    (is (nil? (url-for {"." cwd-url} {:spec/source-dir "/spec-repo/work"}))))
  (testing "given a spec with no source directory → the working directory's origin"
    (is (= cwd-url (url-for {"." cwd-url} {}))))
  (testing "given a URL in the spec → that URL"
    (is (= "https://github.com/o/named.git"
           (url-for {"." cwd-url "/spec-repo/work" spec-url}
                    {:spec/source-dir "/spec-repo/work"
                     :spec/repo-url "https://github.com/o/named.git"})))))
