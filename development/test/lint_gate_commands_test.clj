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
(ns lint-gate-commands-test
  "The commands this repository declares for its :lint gate, started the way
   the gate starts them in a task's fresh checkout."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refusing-java
  "A `java` that records that it was started, and fails. Babashka takes
   Java from JAVA_CMD before PATH, so the test sets both."
  "#!/bin/sh\ntouch \"$(dirname \"$0\")/started\"\nexit 1\n")

(defn ^{:stratum 0} declared-linters []
  (:lint/linters (edn/read-string (slurp ".miniforge/config.edn"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} each-declared-linter-starts-without-java-test
  (fs/with-temp-dir [dir {:prefix "lint-gate-commands-"}]
    (let [java (fs/file dir "java")
          env  {"PATH"      (str dir fs/path-separator (System/getenv "PATH"))
                "JAVA_CMD"  (str java)
                "CLJ_CACHE" (str (fs/path dir "empty-cache"))}]
      (spit java refusing-java)
      (.setExecutable java true)
      (doseq [{:keys [id command]} (declared-linters)]
        (testing (str "given " id " and no resolved dependencies → its task loads and no java starts")
          (let [{:keys [exit err]} (apply p/sh {:extra-env env} command)]
            (is (zero? exit) err)
            (is (not (fs/exists? (fs/path dir "started"))))))))))
