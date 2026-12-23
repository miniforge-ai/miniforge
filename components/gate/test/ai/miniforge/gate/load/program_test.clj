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
(ns ai.miniforge.gate.load.program-test
  "The load gate picks the kept .clj/.cljc files of a change and maps each
   outcome of its load command to a gate result. No command runs here."
  (:require [ai.miniforge.gate.load.program :as sut]
            [ai.miniforge.gate.messages :as messages]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private clojure-path "src/demo/caller.clj")

(def ^{:stratum 0} ^:private off-classpath-path "scripts/tool.clj")

(def ^{:stratum 0} ^:private aliases [:dev :test])

(def ^{:stratum 0} ^:private any-bound-ms
  "A time bound for result mapping; no command runs against it."
  1000)

(defn- ^{:stratum 0} written-file
  "A :code/files entry as the implement artifact collector writes it."
  [path action]
  {:path path :content "(ns demo.caller)\n" :action action})

(defn- ^{:stratum 0} report-line
  "Stdout ending in REPORT on a line of its own, after a namespace's output."
  [report]
  (str "loading...\n" (pr-str report) "\n"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} load-target-picks-kept-clojure-files-test
  (testing "given a kept .clj/.cljc file → its path"
    (is (= clojure-path (sut/load-target (written-file clojure-path :create))))
    (is (= "src/demo/caller.cljc" (sut/load-target (written-file "src/demo/caller.cljc" :modify)))))
  (testing "given a deleted file or a file a JVM does not require → nil"
    (is (nil? (sut/load-target (written-file clojure-path :delete))))
    (is (nil? (sut/load-target (written-file "src/demo/caller.cljs" :create))))
    (is (nil? (sut/load-target (written-file "deps.edn" :modify))))))

(deftest ^{:stratum 1} outcome-maps-to-a-gate-result-test
  (testing "given a run past its bound → fails as timed out"
    (is (= (messages/t :load/timed-out {:timeout-ms any-bound-ms})
           (-> (sut/outcome->result {:timed-out? true} aliases any-bound-ms) :errors first :message))))
  (testing "given a JVM killed by timeout(1), with uutils' 124 or GNU's or BusyBox's 137, and the script's timed-out report → fails as timed out"
    (doseq [exit [124 137]]
      (is (= (messages/t :load/timed-out {:timeout-ms any-bound-ms})
             (-> (sut/outcome->result {:exit exit :out (report-line {:gate.load/timed-out true}) :err "stderr"}
                                      aliases any-bound-ms)
                 :errors first :message)))))
  (testing "given 124 or 137 without that report, as from a JVM killed before the kill time → fails with its output"
    (doseq [exit [124 137]]
      (is (= (messages/t :load/failed {:output "stderr"})
             (-> (sut/outcome->result {:exit exit :out "" :err "stderr"} aliases any-bound-ms)
                 :errors first :message)))))
  (testing "given the JVM's self-stop status without a report → fails with the JVM's error"
    (is (= (messages/t :load/failed {:output "boom"})
           (-> (sut/outcome->result {:exit sut/self-stop-exit-code :out "" :err "boom"} aliases any-bound-ms)
               :errors first :message))))
  (testing "given the JVM's own timed-out report → fails as timed out"
    (is (= (messages/t :load/timed-out {:timeout-ms any-bound-ms})
           (-> (sut/outcome->result {:exit sut/self-stop-exit-code :out (report-line {:gate.load/timed-out true})
                                     :err ""}
                                    aliases any-bound-ms)
               :errors first :message))))
  (testing "given the no-deps.edn exit and report → passes, warning that nothing loaded"
    (is (= sut/skipped-result
           (sut/outcome->result {:exit sut/no-deps-exit-code :out (report-line sut/no-deps-report) :err ""}
                                aliases any-bound-ms))))
  (testing "given exit 78 without the no-deps.edn report → a loaded namespace exited 78, so it fails"
    (is (false? (:passed? (sut/outcome->result {:exit sut/no-deps-exit-code :out "" :err ""}
                                               aliases any-bound-ms)))))
  (testing "given the no-clojure exit and report → fails, saying `clojure` is not on PATH"
    (is (= (messages/t :load/no-clojure)
           (-> (sut/outcome->result {:exit sut/no-clojure-exit-code :out (report-line sut/no-clojure-report) :err ""}
                                    aliases any-bound-ms)
               :errors first :message))))
  (testing "given that exit without the no-clojure report → a loaded namespace exited with it, so it fails with its output"
    (is (= (messages/t :load/failed {:output "boom"})
           (-> (sut/outcome->result {:exit sut/no-clojure-exit-code :out "" :err "boom"} aliases any-bound-ms)
               :errors first :message))))
  (testing "given exit 0 and a report → passes, warning of each path off the classpath"
    (let [result (sut/outcome->result {:exit 0 :err ""
                                       :out  (report-line {:gate.load/not-on-classpath [off-classpath-path]})}
                                      aliases any-bound-ms)]
      (is (true? (:passed? result)))
      (is (= [off-classpath-path] (mapv :path (:warnings result))))))
  (testing "given exit 0 with no report → a loaded namespace ended the JVM, so it fails"
    (is (false? (:passed? (sut/outcome->result {:exit 0 :out "" :err ""} aliases any-bound-ms)))))
  (testing "given a failed run → fails with its stderr, or its stdout when stderr is empty"
    (is (= (messages/t :load/failed {:output "Syntax error"})
           (-> (sut/outcome->result {:exit 1 :out "noise" :err "Syntax error\n"} aliases any-bound-ms)
               :errors first :message)))
    (is (= (messages/t :load/failed {:output "only out"})
           (-> (sut/outcome->result {:exit 1 :out "only out" :err ""} aliases any-bound-ms)
               :errors first :message)))))

(deftest ^{:stratum 1} no-clojure-reads-the-scripts-report-test
  (testing "given the no-clojure exit and report → true; either alone → false"
    (is (true? (sut/no-clojure? {:exit sut/no-clojure-exit-code :out (report-line sut/no-clojure-report)})))
    (is (false? (sut/no-clojure? {:exit sut/no-clojure-exit-code :out ""})))
    (is (false? (sut/no-clojure? {:exit 1 :out (report-line sut/no-clojure-report)})))))

(deftest ^{:stratum 1} load-command-ignores-the-callers-printer-test
  (testing "given bounded, unreadable printer bindings → the same command as with the defaults"
    (is (= (sut/load-command aliases [clojure-path] any-bound-ms)
           (binding [*print-length* 1 *print-level* 1 *print-readably* false]
             (sut/load-command aliases [clojure-path] any-bound-ms))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (sut/outcome->result {:exit 0 :out (report-line {:gate.load/not-on-classpath []}) :err ""}
                       aliases any-bound-ms)
  :leave-this-here)
