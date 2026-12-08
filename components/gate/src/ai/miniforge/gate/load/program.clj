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
(ns ai.miniforge.gate.load.program
  "What the load gate runs and how it reads the result: the written files
   to require, the sh + JVM command that requires them on the worktree's
   classpath, and the gate result for that command's outcome."
  (:require
   [ai.miniforge.gate.messages :as messages]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-deps-exit-code
  "The load script's status without deps.edn: sysexits' EX_CONFIG, which
   neither sh nor clojure.main exits with."
  78)

(def ^{:stratum 0} load-program
  "Evaluated with `targets` bound to written file paths: requires the
   namespace each one under a classpath directory declares in its first
   form, then prints the report the gate reads, :gate.load/not-on-classpath
   listing the paths off it, and exits 0 even when a loaded namespace left
   a thread running. A file that does not read or require exits 1 through
   clojure.main, which prints the error to stderr."
  '(let [roots  (map (fn [entry]
                       (str (.getCanonicalPath (java.io.File. entry)) java.io.File/separator))
                     (.split (System/getProperty "java.class.path") java.io.File/pathSeparator))
         on-cp? (fn [path]
                  (let [file (.getCanonicalPath (java.io.File. path))]
                    (some (fn [root] (.startsWith file root)) roots)))
         ns-of  (fn [path]
                  (with-open [r (java.io.PushbackReader. (clojure.java.io/reader path))]
                    (let [form (read {:eof nil :read-cond :allow} r)]
                      (when (and (seq? form) (= 'ns (first form)))
                        (second form)))))]
     (doseq [ns-sym (keep ns-of (filter on-cp? targets))]
       (require ns-sym))
     (prn {:gate.load/not-on-classpath (vec (remove on-cp? targets))})
     (flush)
     (System/exit 0)))

(defn ^{:stratum 0} clojure-source?
  "True for a path a JVM can require."
  [path]
  (boolean (re-find #"\.cljc?$" (str path))))

(defn ^{:stratum 0} report-of
  "The report `load-program` printed as STDOUT's last line, or nil when that
   line is not one: a loaded namespace ended the JVM before it."
  [stdout]
  (let [line   (last (remove str/blank? (str/split-lines (str stdout))))
        report (try+ (edn/read-string line) (catch Exception _ nil))]
    (when (and (map? report) (contains? report :gate.load/not-on-classpath))
      report)))

(defn ^{:stratum 0} failed
  "A failing gate result carrying MESSAGE as its one :load-failed error."
  [message]
  {:passed? false
   :errors  [{:type :load-failed :message message}]})

(def ^{:stratum 0} skipped-result
  "Without deps.edn: a pass that says nothing was loaded."
  {:passed?  true
   :warnings [{:type    :load-skipped
               :message (messages/t :load/no-deps)}]})

(defn ^{:stratum 0} off-classpath-warning
  "The warning for a written PATH off the classpath of ALIASES."
  [aliases path]
  (let [message (messages/t :load/not-on-classpath {:path path :aliases (str/join aliases)})]
    {:type    :load-not-on-classpath
     :path    path
     :message message}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-target
  "The path of a written file the gate loads: a .clj/.cljc file the change
   keeps. nil for any other written file."
  [{:keys [path action]}]
  (when (and (not= :delete action) (clojure-source? path))
    path))

(defn ^{:stratum 1} load-command
  "argv for a POSIX sh script that exits `no-deps-exit-code` without
   deps.edn, else evaluates `load-program` over TARGETS in java on the
   classpath `clojure -Spath` gives for ALIASES. -Spath reads only the
   aliases' paths and deps, so no alias's :main-opts runs. The .cpcache
   -Spath writes is removed unless the checkout already had one, so a
   release's `git add -A` cannot stage it."
  [aliases targets]
  (let [alias-flag (str "-A" (str/join (map str aliases)))
        script     (str "[ -f deps.edn ] || exit " no-deps-exit-code "\n"
                        "kept=; [ -e .cpcache ] && kept=1\n"
                        "cp=$(clojure -Spath " alias-flag "); status=$?\n"
                        "[ -n \"$kept\" ] || rm -rf .cpcache\n"
                        "[ \"$status\" -eq 0 ] || exit \"$status\"\n"
                        "exec java -cp \"$cp\" clojure.main -e \"$1\"")
        program    (pr-str (list 'let ['targets (list 'quote targets)] load-program))]
    ["sh" "-c" script "sh" program]))

(defn ^{:stratum 1} loaded-result
  "A pass for a completed load REPORT, warning of each path it lists off
   the classpath of ALIASES."
  [report aliases]
  {:passed?  true
   :warnings (mapv (partial off-classpath-warning aliases) (:gate.load/not-on-classpath report))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} outcome->result
  "The gate result for a run OUTCOME of `load-command`. The JVM's stderr is
   the failure output, or its stdout when stderr is empty."
  [{:keys [exit out err timed-out?]} aliases timeout-ms]
  (let [report (report-of out)
        output (str/trim (if (str/blank? err) (str out) (str err)))]
    (cond
      timed-out?                 (failed (messages/t :load/timed-out {:timeout-ms timeout-ms}))
      (= no-deps-exit-code exit) skipped-result
      (and (zero? exit) report)  (loaded-result report aliases)
      (zero? exit)               (failed (messages/t :load/cut-short {:output output}))
      :else                      (failed (messages/t :load/failed {:output output})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (load-command [:dev :test] ["components/gate/src/ai/miniforge/gate/load.clj"])
  :leave-this-here)
