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
(ns sandbox-package-test
  (:require
   [ai.miniforge.bb-proc.interface :as proc]
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is]]
   [sandbox-package :as package]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} independent-version
  (is (= "miniforge-sandbox-client-0.1.0-dev.jar" (package/artifact "0.1.0-dev")))
  (is (= "miniforge-sandbox-client-2026.12.31.1.jar" (package/artifact "2026.12.31.1")))
  (is (= "miniforge-sandbox-client-2028.02.29.10.jar" (package/artifact "2028.02.29.10")))
  (doseq [bad [nil "2026.02.29.1" "2026.1.01.1" "2026.01.01.0" "2026.01.01.01" "1.2.3"
               "1" "0.1.0/other" "../1.2.3" " 1.2.3" "0.1.0-" "1.2.3\n" (apply str (repeat 80 "1"))]]
    (is (nil? (package/artifact bad)))))

(deftest ^{:stratum 0} inspect-archive
  (let [client #{"ai/miniforge/sandbox_cli/main.clj"
                 "ai/miniforge/sandbox_client/interface.clj"
                 "ai/miniforge/sandbox_cli/version.txt"}]
    (is (package/client-only? client))
    (doseq [entry client]
      (is (not (package/client-only? (disj client entry)))))
    (doseq [path ["cli" "workflow" "sandbox_http" "sandbox_admission" "agent_environment" "agent_environment_kubernetes" "unknown"]]
      (is (not (package/client-only? (conj client (str "ai/miniforge/" path "/interface.clj"))))))))

(deftest ^{:stratum 0} observable-build
  (let [options (atom nil)
        test-task (get-in (edn/read-string (slurp "bb.edn")) [:tasks 'test:sandbox-client])]
    (is (= '(sandbox-package/build! true) (:task test-task)))
    (with-redefs [proc/sh (fn [opts & _] (reset! options opts) {:exit 1 :out "" :err "diagnostic"})]
      (is (thrown? clojure.lang.ExceptionInfo (package/build!)))
      (is (= :inherit (:err @options))))))
