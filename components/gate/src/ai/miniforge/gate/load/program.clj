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
   [ai.miniforge.gate.shell-quote :as shell-quote]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-deps-exit-code
  "The load script's status without deps.edn: sysexits' EX_CONFIG, which
   neither sh nor clojure.main exits with."
  78)

(def ^{:stratum 0} no-deps-report
  "What the load script prints without deps.edn. A skip needs it and
   `no-deps-exit-code` both: a loaded namespace can exit 78 too."
  {:gate.load/no-deps true})

(def ^{:stratum 0} clojure-cli
  "The command the load script runs the JVM with, which its sh looks up."
  "clojure")

(def ^{:stratum 0} no-clojure-exit-code
  "The load script's status when its sh finds no `clojure-cli` on PATH:
   sysexits' EX_UNAVAILABLE, which neither sh nor clojure.main exits with."
  69)

(def ^{:stratum 0} no-clojure-report
  "What the load script prints when its sh finds no `clojure-cli`. Reading
   it needs `no-clojure-exit-code` too: a loaded namespace can exit 69."
  {:gate.load/no-clojure true})

(def ^{:stratum 0} self-stop-exit-code
  "The load JVM's status when it stops itself at its bound: sysexits'
   EX_TEMPFAIL, which timeout(1) does not exit with, so that each of
   `timeout-exit-codes` is timeout(1)'s."
  75)

(def ^{:stratum 0} kill-grace-ms
  "How long past the load JVM's bound timeout(1) lets the JVM run: the
   bound starts once the JVM has started and run a classpath user.clj, and
   at its bound the JVM prints its timed-out report before it halts."
  10000)

(def ^{:stratum 0} no-main-alias
  "The alias the load command defines last, with empty :main-opts, so
   that no :main-opts of the configured aliases runs."
  :miniforge.gate.load/no-main-opts)

(def ^{:stratum 0} runner-ns
  "The namespace `load-program` is evaluated in, with clojure.core referred.
   clojure.main's -e starts in user, where what a classpath user.clj
   defines, such as a user/read, would stand in for the clojure.core
   functions the program calls."
  'miniforge.gate.load.runner)

(def ^{:stratum 0} timeout-exit-codes
  "The load script's statuses when timeout(1) kills the JVM with SIGKILL:
   124 where timeout(1) exits with its own status, as uutils' does, and
   137 (128 + 9) where the signal ends the process the caller waits on:
   GNU timeout(1) signals its own process group, and BusyBox's execs the
   command. A JVM killed by another SIGKILL, as by the OOM killer, also
   exits 137."
  #{124 137})

(def ^{:stratum 0} timed-out-report
  "What `load-program` prints at its bound, and the load script once
   timeout(1) has killed the JVM at its kill time."
  {:gate.load/timed-out true})

(defn ^{:stratum 0} readable-str
  "X printed readably and in full, whatever printer bindings the caller
   has: the load command evaluates what this prints."
  [x]
  (binding [*print-length* nil *print-level* nil *print-readably* true
            *print-meta* false *print-dup* false]
    (pr-str x)))

(defn ^{:stratum 0} clojure-source?
  "True for a path a JVM can require."
  [path]
  (boolean (re-find #"\.cljc?$" (str path))))

(defn ^{:stratum 0} report-of
  "The map the load script or `load-program` printed as STDOUT's last line,
   or nil when that line is not one: a loaded namespace ended the JVM
   before the report."
  [stdout]
  (let [line   (last (remove str/blank? (str/split-lines (str stdout))))
        report (try+ (edn/read-string line) (catch Exception _ nil))]
    (when (map? report)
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

(def ^{:stratum 1} load-program
  "Evaluated with `targets` bound to written file paths, `bound-ms` to the
   gate's time bound, `self-stop-exit` to `self-stop-exit-code`,
   `timed-out-report` to itself and `misnamed-message` to :load/misnamed:
   loads each one under a classpath
   directory whose first form is an ns form, plain or clojure.core/ns,
   with load-file, so each written source is compiled: `require` skips a
   name an earlier ns form registered. A file is under a classpath
   directory when that directory, or one reached from it through links,
   holds it or a link to it, links resolved: a file below a link in a
   classpath directory, or linked from one, counts, by either path and
   whatever the link's name or the file's ns form, and so does one written
   through a link to a classpath directory. Paths that resolve to one
   file load it once, by the first of them. Only a file under no
   classpath directory's own path costs a walk of the classpath
   directories. First come the files whose
   namespace name the classpath resolves to them, each after the written
   namespaces its ns form loads (an :as-alias alone in :require loads
   none, while :use loads each lib it names): its
   dependencies' ns forms register their names, so its require does not
   load them again. While they load, a
   namespace's compiled class in a classpath directory does not load when
   the namespace has a source, so each namespace they reach compiles from
   source, as in a fresh build. That covers unwritten namespaces too: a
   compiled class requires through its own class loader. A namespace
   loaded before the program, as by a classpath user.clj, whose class
   would be refused is unloaded first, and so is each one loaded before
   the program whose ns form loads an unloaded one, so a require compiles
   it from source too and loads what it loads. The other files come last,
   so a written namespace is compiled against the file its required names
   resolve to. Each of them is unloaded once it has loaded, with the
   loaded namespaces whose ns forms load it, so a later one's require loads
   the file its name resolves to, not this one. Each file goes into a
   fresh namespace: one that an earlier
   load populated, as a file declaring its name does, is removed first, so
   it holds only the vars its written source defines. When that namespace
   was loaded, each loaded one whose ns form loads it, directly or through
   others, is unloaded with it, so a later require loads that one again
   against the fresh namespace, with the methods it adds. A namespace
   whose file declares another fails the load when it loaded here or
   before the program, also once it is unloaded: the declared name is
   registered as loaded, so a later require skips the declared
   namespace's own file, and loading that file into the reused namespace
   keeps the vars the misnamed file defined. The name a written file that
   goes last declares does not count when that file registered it and
   no loaded namespace's ns form loads that name: the file is not the
   one the name resolves to, and a require of the name would load that
   one. The files load in a thread
   that rebinds the vars clojure.main binds, so a file can set! one as in
   clojure.main's own thread. What they print to stdout, through *out* or System/out, is
   discarded: the report the gate reads, printed
   with the printer's defaults, is stdout's last line, and no flood of
   output reaches the run's capture limit.
   :gate.load/not-on-classpath lists the paths off it, and the JVM halts
   with status 0. Halting runs no shutdown hook and waits for no thread a
   loaded namespace started. Past `bound-ms` it reports
   `timed-out-report` and halts instead: in a capsule the executor's
   deadline stops the command's process group, and timeout(1) runs this
   JVM in a group of its own. When a file does not
   read or load, or anything else fails, the JVM prints the error to
   stderr as clojure.main would and halts with status 1, so no hook starts
   a process once the JVM has killed its own. Before each halt, and in a shutdown
   hook for an exit a loaded namespace makes, it kills each process
   descended from the JVM, so no process a load started outlives it."
  '(let [real-path (fn [file] (.toPath (.getCanonicalFile file)))
         classpath-dirs (filterv (fn [file] (.isDirectory file))
                                 (map (fn [entry] (java.io.File. entry))
                                      (.split (System/getProperty "java.class.path") java.io.File/pathSeparator)))
         on-cp? (fn [path]
                  (let [file    (real-path (java.io.File. path))
                        holds?  (fn [dir] (.startsWith file (real-path dir)))
                        links?  (fn [entry] (and (java.nio.file.Files/isSymbolicLink entry)
                                                 (= file (real-path (.toFile entry)))))
                        found   (atom false)
                        stop-if (fn [hit?]
                                  (if hit?
                                    (do (reset! found true) java.nio.file.FileVisitResult/TERMINATE)
                                    java.nio.file.FileVisitResult/CONTINUE))
                        visitor (proxy [java.nio.file.SimpleFileVisitor] []
                                  (preVisitDirectory [dir _] (stop-if (holds? (.toFile dir))))
                                  (visitFile [entry _] (stop-if (links? entry)))
                                  (visitFileFailed [_ _] java.nio.file.FileVisitResult/CONTINUE))
                        walk    (fn [dir]
                                  (when-not @found
                                    (java.nio.file.Files/walkFileTree (.toPath dir) #{java.nio.file.FileVisitOption/FOLLOW_LINKS}
                                                                      Integer/MAX_VALUE visitor)))]
                    (or (boolean (some holds? classpath-dirs))
                        (do (run! walk classpath-dirs) @found))))
         distinct-files (fn [paths]
                          (first (reduce (fn [[kept seen] path]
                                           (let [file (real-path (java.io.File. path))]
                                             (if (seen file) [kept seen] [(conj kept path) (conj seen file)])))
                                         [[] #{}] paths)))
         ns-form (fn [path]
                   (with-open [r (java.io.PushbackReader. (clojure.java.io/reader path))]
                     (let [form (read {:eof nil :read-cond :allow} r)]
                       (when (and (seq? form) (#{'ns 'clojure.core/ns} (first form))) form))))
         resource-of (fn [ns-sym]
                       (let [root (-> (name ns-sym) (.replace \- \_) (.replace \. \/))]
                         (or (clojure.java.io/resource (str root ".clj"))
                             (clojure.java.io/resource (str root ".cljc")))))
         resolves-to? (fn [ns-sym path]
                        (let [url (resource-of ns-sym)]
                          (and url (= "file" (.getProtocol url))
                               (= (.getCanonicalPath (java.io.File. (.toURI url)))
                                  (.getCanonicalPath (java.io.File. path))))))
         named-here (fn [path]
                      (let [ns-sym (second (ns-form path))]
                        (when (and (symbol? ns-sym) (resolves-to? ns-sym path))
                          ns-sym)))
         lib-names (fn [form]
                     (let [libspec? (fn [x] (or (symbol? x)
                                                (and (vector? x) (or (nil? (second x)) (keyword? (second x))))))
                           lib-of   (fn [spec] (if (symbol? spec) spec (first spec)))
                           loads?   (fn [use? spec]
                                      (or use? (symbol? spec)
                                          (let [opts (set (take-nth 2 (rest spec)))]
                                            (or (opts :as) (not (opts :as-alias))))))
                           names    (fn [use? arg]
                                      (if (libspec? arg)
                                        (when (loads? use? arg) [(lib-of arg)])
                                        (keep (fn [spec] (when (loads? use? spec) (symbol (str (first arg) "." (lib-of spec)))))
                                              (rest arg))))]
                       (set (mapcat (fn [clause]
                                      (when (and (seq? clause) (#{:require :use} (first clause)))
                                        (mapcat (partial names (= :use (first clause)))
                                                (filter (some-fn symbol? sequential?) (rest clause)))))
                                    form))))
         dependency-order (fn [paths]
                            (let [path-of (zipmap (map named-here paths) paths)
                                  visit (fn visit [[done seen] path]
                                          (if (seen path)
                                            [done seen]
                                            (let [deps (keep path-of (lib-names (ns-form path)))
                                                  [done seen] (reduce visit [done (conj seen path)] deps)]
                                              [(conj done path) seen])))]
                              (first (reduce visit [[] #{}] paths))))
         misnamed (fn [libs]
                    (into {} (for [lib libs
                                   :let [declared (some-> (resource-of lib) ns-form second)]
                                   :when (and (symbol? declared) (not= lib declared))]
                               [lib declared])))
         compiled-over-source? (fn [loader class-name]
                                 (when (.endsWith class-name "__init")
                                   (let [base (.replace (subs class-name 0 (- (count class-name) (count "__init"))) \. \/)
                                         url  (.getResource loader (str base "__init.class"))]
                                     (and url (= "file" (.getProtocol url))
                                          (or (.getResource loader (str base ".clj"))
                                              (.getResource loader (str base ".cljc")))))))
         source-loader (fn []
                         (let [parent (clojure.lang.RT/baseLoader)]
                           (proxy [ClassLoader] [parent]
                             (loadClass [class-name & _]
                               (if (compiled-over-source? parent class-name)
                                 (throw (ClassNotFoundException. class-name))
                                 (.loadClass parent class-name))))))
         dependents (fn [roots]
                      (let [libs    (loaded-libs)
                            deps-of (into {} (for [lib libs] [lib (or (some-> (resource-of lib) ns-form lib-names) #{})]))
                            grow    (fn [found] (into found (filter (fn [lib] (some found (deps-of lib))) libs)))]
                        (loop [found (set roots)]
                          (let [more (grow found)]
                            (if (= more found) found (recur more))))))
         unloaded-misnamed (atom {})
         unload (fn [libs own]
                  (let [exempt (if (= #{own} (set libs)) #{own} #{})]
                    (swap! unloaded-misnamed merge (misnamed (remove exempt (filter (loaded-libs) libs)))))
                  (run! (fn [lib] (dosync (alter @#'clojure.core/*loaded-libs* disj lib)) (remove-ns lib)) libs))
         clear (fn [path own]
                 (let [ns-sym (second (ns-form path))]
                   (when (symbol? ns-sym)
                     (unload (if ((loaded-libs) ns-sym) (dependents #{ns-sym}) [ns-sym]) own))))
         load-fresh (fn [path] (clear path nil) (load-file path))
         stop-children (fn []
                         (run! (fn [child] (.destroyForcibly child))
                               (.toArray (.descendants (java.lang.ProcessHandle/current)))))
         halt   (fn [status] (stop-children) (.halt (Runtime/getRuntime) status))
         plain  (fn [f] (binding [*print-length* nil *print-level* nil *print-meta* false
                                  *print-readably* true *print-dup* false
                                  *print-namespace-maps* false]
                          (f)))
         report-out System/out
         report-err System/err
         quiet  (java.io.PrintStream. (java.io.OutputStream/nullOutputStream))]
     (.addShutdownHook (Runtime/getRuntime) (Thread. stop-children))
     (try
       (System/setOut quiet)
       (alter-var-root #'*out* (constantly (java.io.PrintWriter. quiet)))
       (unload (dependents (filter (fn [lib] (compiled-over-source? (clojure.lang.RT/baseLoader)
                                                                    (str (.replace (name lib) \- \_) "__init")))
                                   (loaded-libs)))
               nil)
       (let [loading (future (with-bindings (assoc (get-thread-bindings) clojure.lang.Compiler/LOADER (source-loader))
                               (let [on-cp (filterv on-cp? targets)
                                     paths (distinct-files (filter ns-form on-cp))]
                                 (run! load-fresh (dependency-order (filter named-here paths)))
                                 (run! (fn [path] (load-fresh path) (clear path (second (ns-form path))))
                                       (remove named-here paths))
                                 (when-let [pairs (not-empty (merge @unloaded-misnamed (misnamed (loaded-libs))))]
                                   (throw (ex-info (str misnamed-message pairs) {})))
                                 (vec (remove (set on-cp) targets)))))
             off     (try (deref loading bound-ms nil)
                          (catch java.util.concurrent.ExecutionException e
                            (throw (.getCause e))))
             loaded? (some? off)
             report  (if loaded?
                       {:gate.load/not-on-classpath off}
                       timed-out-report)]
         (.print report-out (str "\n" (plain (fn [] (pr-str report))) "\n"))
         (.flush report-out)
         (halt (if loaded? 0 self-stop-exit)))
       (catch Throwable t
         (.print report-err (plain (fn [] (clojure.main/err->msg t))))
         (.flush report-err)
         (halt 1)))))

(defn ^{:stratum 1} kill-after-seconds
  "Whole seconds after which timeout(1) kills the load JVM:
   `kill-grace-ms` past BOUND-MS."
  [bound-ms]
  (long (Math/ceil (/ (+ bound-ms kill-grace-ms) 1000.0))))

(defn ^{:stratum 1} load-target
  "The path of a written file the gate loads: a .clj/.cljc file the change
   keeps. nil for any other written file."
  [{:keys [path action]}]
  (when (and (not= :delete action) (clojure-source? path))
    path))

(defn ^{:stratum 1} report-and-exit
  "sh that prints REPORT on a line of its own and exits STATUS, for a
   check the load script makes before it starts a JVM."
  [report status]
  (str "{ echo " (shell-quote/command-line [(readable-str report)]) "; exit " status "; }"))

(defn ^{:stratum 1} no-clojure?
  "True for a run OUTCOME of `load-command` whose sh found no `clojure-cli`."
  [{:keys [exit out]}]
  (and (= no-clojure-exit-code exit) (= no-clojure-report (report-of out))))

(defn ^{:stratum 1} loaded-result
  "A pass for a completed load REPORT, warning of each path it lists off
   the classpath of ALIASES."
  [report aliases]
  {:passed?  true
   :warnings (mapv (partial off-classpath-warning aliases) (:gate.load/not-on-classpath report))})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-command
  "argv for a POSIX sh script that prints `no-deps-report` and exits
   `no-deps-exit-code` without deps.edn, and prints `no-clojure-report`
   and exits `no-clojure-exit-code` when its PATH has no `clojure-cli`.
   Otherwise it evaluates `load-program`
   in `runner-ns` over TARGETS, bounded by BOUND-MS, through `clojure -M`
   with ALIASES and then `no-main-alias`, which -Sdeps defines with empty
   :main-opts: the JVM gets the aliases' paths, deps and :jvm-opts, and
   JAVA_OPTS, but no alias's :main-opts runs. A -Spath with the same
   arguments resolves the classpath first, outside the JVM's bound. The
   .cpcache they write is removed unless the checkout already had one, so
   a release's `git add -A` cannot stage it. Where timeout(1) is
   installed, it kills the JVM `kill-after-seconds` after its start:
   clojure.main loads a classpath user.clj before the program's bound
   starts. The script then prints `timed-out-report` when the JVM ended
   with one of `timeout-exit-codes` at or past that time, so a JVM killed
   sooner, as by the OOM killer, fails with its output."
  [aliases targets bound-ms]
  (let [cli        (str clojure-cli " -Sdeps " (shell-quote/command-line [(str "{:aliases {" no-main-alias " {:main-opts []}}}")]))
        alias-flag (str "-M" (str/join (map str (conj (vec aliases) no-main-alias))))
        killed-pattern (str/join "|" (map #(str % ":[0-9]*") (sort timeout-exit-codes)))
        script     (str "[ -f deps.edn ] || " (report-and-exit no-deps-report no-deps-exit-code) "\n"
                        "command -v " clojure-cli " >/dev/null 2>&1 || "
                        (report-and-exit no-clojure-report no-clojure-exit-code) "\n"
                        "kept=; [ -e .cpcache ] && kept=1\n"
                        cli " -Spath " alias-flag " >/dev/null; status=$?\n"
                        "if [ \"$status\" -eq 0 ]; then\n"
                        "  run=; command -v timeout >/dev/null 2>&1 && run=\"timeout -s KILL "
                        (kill-after-seconds bound-ms) "\"\n"
                        "  start=$(date +%s 2>/dev/null)\n"
                        "  $run " cli " " alias-flag " -e \"$1\"; status=$?\n"
                        "  case \"$status:$start\" in " killed-pattern ")\n"
                        "    [ -n \"$run\" ] && [ $(($(date +%s) - start)) -ge " (kill-after-seconds bound-ms) " ] && "
                        "{ echo; echo " (shell-quote/command-line [(readable-str timed-out-report)]) "; } ;;\n"
                        "  esac\n"
                        "fi\n"
                        "[ -n \"$kept\" ] || rm -rf .cpcache\n"
                        "exit \"$status\"")
        bindings   ['targets (list 'quote targets) 'bound-ms bound-ms
                    'self-stop-exit self-stop-exit-code
                    'timed-out-report timed-out-report
                    'misnamed-message (messages/t :load/misnamed)]
        program    (readable-str (list 'do
                                           (list 'clojure.core/in-ns (list 'quote runner-ns))
                                           (list 'clojure.core/refer ''clojure.core)
                                           (list 'let bindings load-program)))]
    ["sh" "-c" script "sh" program]))

(defn ^{:stratum 2} outcome->result
  "The gate result for a run OUTCOME of `load-command`. The JVM's stderr is
   the failure output, or its stdout when stderr is empty. A run past its
   bound or `timed-out-report` reads as timed out, whatever the status. A
   run whose sh found no `clojure-cli` fails; execution skips a host run
   instead."
  [{:keys [exit out err timed-out?] :as outcome} aliases timeout-ms]
  (let [report (report-of out)
        output (str/trim (if (str/blank? err) (str out) (str err)))]
    (cond
      (or timed-out? (:gate.load/timed-out report))
      (failed (messages/t :load/timed-out {:timeout-ms timeout-ms}))

      (and (= no-deps-exit-code exit) (= no-deps-report report))
      skipped-result

      (no-clojure? outcome)
      (failed (messages/t :load/no-clojure))

      (and (zero? exit) (contains? report :gate.load/not-on-classpath))
      (loaded-result report aliases)

      (zero? exit) (failed (messages/t :load/cut-short {:output output}))
      :else        (failed (messages/t :load/failed {:output output})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (load-command [:dev :test] ["components/gate/src/ai/miniforge/gate/load.clj"] 60000)
  :leave-this-here)
