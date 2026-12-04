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
(ns ai.miniforge.agent-environment-kubernetes.files-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.files :as files]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} outside
  "Paths that name, or could reach, somewhere outside the scratch volumes."
  ["/etc/passwd" "/work" "/workshop/a.txt" "/work/../etc/passwd" "/work/./a.txt" "/work//a.txt" "/tmp/a/../../etc"
   "/work/report\n" "/work/a\tb" "/work/nul\u0000"])

(def ^{:stratum 0} inside ["/work/a.txt" "/work/deep/dir/b.txt" "/tmp/conformance-probe.txt"])

(defn- ^{:stratum 0} run-answering [answer] (fx/scripted (atom []) [[["exec"] answer]]))

(deftest ^{:stratum 0} test-the-scripts-check-every-scratch-root
  (doseq [root files/scratch-roots]
    (is (str/includes? (:read files/scripts) (str root "/*")))
    (is (str/includes? (:write files/scripts) (str root "/*")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-only-paths-strictly-under-a-scratch-root-pass
  (testing "given a path under /work or /tmp with plain segments → allowed"
    (doseq [path inside]
      (is (nil? (files/scope-refusal path)) path)))
  (testing "given a root itself, another directory, a prefix lookalike, ., .. or empty segments, or a control character → refused"
    (doseq [path outside]
      (is (= :anomalies.agent-environment-kubernetes/path-outside-scratch (anomaly/subtype (files/scope-refusal path))) path))))

(deftest ^{:stratum 1} test-a-symlink-escape-in-the-container-is-refused
  (let [escaped (fx/failed-with "")
        escape (assoc escaped :kubectl/exit files/path-escape-exit)]
    (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
           (anomaly/subtype (files/read-back fx/target "/work/link" (run-answering escape)))))
    (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
           (anomaly/subtype (files/written fx/target "/work/link" "text" (run-answering escape)))))
    (is (= :unauthorized (:anomaly/type (files/read-back fx/target "/work/link" (run-answering escape)))))))
