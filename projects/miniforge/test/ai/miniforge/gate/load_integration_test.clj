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
(ns ai.miniforge.gate.load-integration-test
  "The load gate requires the namespaces a change wrote and fails when one
   does not load. Each test runs the real `clojure` CLI and a JVM on a temp
   deps.edn project; the fixture mirrors Linux dogfood run 12, whose
   written namespace called a var its required namespace does not define,
   which no static gate caught."
  (:require [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.load.program :as program]
            [ai.miniforge.gate.load.run :as run]
            [ai.miniforge.gate.messages :as messages]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private clojure-version-deps
  "deps.edn of the temp project: the Clojure release the workspace pins,
   so `clojure -Spath` resolves it from the local Maven cache."
  "{:paths [\"src\"] :deps {org.clojure/clojure {:mvn/version \"1.12.0\"}}}")

(def ^{:stratum 0} ^:private dep-source
  "A namespace the written one requires. It defines `present`, not `absent`."
  "(ns demo.dep)\n(defn present [] :present)\n")

(def ^{:stratum 0} ^:private unloadable-caller
  "Calls a var demo.dep does not define: the reader and the formatter
   accept it, and only compiling the namespace fails. A comment header
   precedes its ns form, as in this workspace's sources."
  ";; Licensed under the Apache License, Version 2.0.\n(ns demo.caller\n  (:require [demo.dep :as dep]))\n(defn call [] (dep/absent))\n")

(def ^{:stratum 0} ^:private qualified-ns-caller
  "unloadable-caller declared with the qualified clojure.core/ns."
  "(clojure.core/ns demo.caller\n  (:require [demo.dep :as dep]))\n(defn call [] (dep/absent))\n")

(def ^{:stratum 0} ^:private loadable-caller
  "The same namespace calling the var demo.dep defines."
  "(ns demo.caller\n  (:require [demo.dep :as dep]))\n(defn call [] (dep/present))\n")

(def ^{:stratum 0} ^:private printing-user-source
  "A classpath user.clj, which runs before the program starts, printing
   and flushing with no trailing newline, so the gate's report must start
   a line."
  "(print \"user\")\n(flush)\n")

(def ^{:stratum 0} ^:private slow-source
  "A namespace whose load outlives `inner-bound-ms` by far."
  "(ns demo.slow)\n(Thread/sleep 60000)\n")

(def ^{:stratum 0} ^:private slow-path "src/demo/slow.clj")

(def ^{:stratum 0} ^:private killed-source
  "A namespace that writes to stderr and then has its JVM killed with
   SIGKILL, long before `inner-bound-ms`, as the OOM killer would."
  (str "(ns demo.killed)\n(.println System/err \"killed early\")\n"
       "(.waitFor (.exec (Runtime/getRuntime) (into-array String [\"kill\" \"-9\" (str (.pid (java.lang.ProcessHandle/current)))])))\n"
       "(Thread/sleep 60000)\n"))

(def ^{:stratum 0} ^:private killed-path "src/demo/killed.clj")

(def ^{:stratum 0} ^:private hook-source
  "A loadable namespace whose shutdown hook blocks far past `inner-bound-ms`."
  "(ns demo.hook)\n(.addShutdownHook (Runtime/getRuntime) (Thread. #(Thread/sleep 60000)))\n")

(def ^{:stratum 0} ^:private hook-path "src/demo/hook.clj")

(def ^{:stratum 0} ^:private blocking-user-source
  "A classpath user.clj, which clojure.main loads before -e runs, that
   blocks far past `inner-bound-ms`."
  "(Thread/sleep 60000)\n")

(def ^{:stratum 0} ^:private once-source
  "A namespace that throws when it loads a second time in one JVM."
  (str "(ns demo.once)\n"
       "(when (System/getProperty \"demo.once\") (throw (ex-info \"loaded twice\" {})))\n"
       "(System/setProperty \"demo.once\" \"loaded\")\n"))

(def ^{:stratum 0} ^:private once-path "src/demo/once.clj")

(def ^{:stratum 0} ^:private shared-once-path
  "Outside the classpath, where `once-path` links to in the case that
   writes demo.once by both paths."
  "shared/once.clj")

(def ^{:stratum 0} ^:private client-source
  "A namespace that requires demo.once."
  "(ns demo.client\n  (:require [demo.once]))\n")

(def ^{:stratum 0} ^:private client-path "src/demo/client.clj")

(def ^{:stratum 0} ^:private prefix-client-source
  "demo.client requiring demo.once through a prefix list."
  "(ns demo.client\n  (:require (demo once)))\n")

(def ^{:stratum 0} ^:private flooding-source
  "A namespace whose thread writes 1 MiB lines through *out* and System/out
   without end, past the run's capture limit, while its load sleeps."
  (str "(ns demo.noisy)\n"
       "(let [line (apply str (repeat 1048576 \\x))]\n"
       "  (doto (Thread. #(loop [] (println line) (.println System/out line) (recur))) (.setDaemon true) (.start)))\n"
       "(Thread/sleep 3000)\n"))

(def ^{:stratum 0} ^:private printer-source
  "A namespace that sets the printer's roots and set!s *assert*, which
   clojure.main binds in its own thread."
  (str "(ns demo.printer)\n"
       "(alter-var-root #'*print-dup* (constantly true))\n"
       "(alter-var-root #'*print-readably* (constantly false))\n"
       "(set! *assert* false)\n"))

(def ^{:stratum 0} ^:private noisy-path "src/demo/noisy.clj")

(def ^{:stratum 0} ^:private inner-bound-ms
  "The load JVM's own bound: short, so the JVM stops itself."
  2000)

(def ^{:stratum 0} ^:private outer-bound-ms
  "The run's bound: far past `inner-bound-ms`, so it does not end the run."
  60000)

(def ^{:stratum 0} ^:private caller-path "src/demo/caller.clj")

(def ^{:stratum 0} ^:private shadow-path
  "A written file declaring demo.caller, which caller-path already holds:
   requiring the name loads caller-path, not this file."
  "src/demo/shadow.clj")

(def ^{:stratum 0} ^:private shadow-client-source
  "A namespace that requires demo.shadow, whose file declares demo.caller."
  "(ns demo.client\n  (:require [demo.shadow]))\n")

(def ^{:stratum 0} ^:private dep-shadow-source
  "A file at another path declaring demo.dep, with the `absent` that demo.dep's
   own file lacks."
  "(ns demo.dep)\n(defn present [] :present)\n(defn absent [] :absent)\n")

(def ^{:stratum 0} ^:private dep-shadow-path "src/demo/dep_shadow.clj")

(def ^{:stratum 0} ^:private dep-shadow-cljc-path
  "A .cljc beside dep-shadow-path: requiring demo.dep-shadow loads
   dep-shadow-path, as `load` tries .clj before .cljc."
  "src/demo/dep_shadow.cljc")

(def ^{:stratum 0} ^:private dep-shadow-cljc-source
  "A file declaring demo.dep-shadow, the name dep-shadow-path's file does not."
  "(ns demo.dep-shadow)\n")

(def ^{:stratum 0} ^:private client-requiring-dep-shadow-cljc-source
  "A demo.dep-shadow .cljc whose ns form requires demo.client, which
   requires demo.dep-shadow before this ns form registers that name."
  "(ns demo.dep-shadow\n  (:require [demo.client]))\n")

(def ^{:stratum 0} ^:private defining-caller
  "demo.caller defining old-fn."
  "(ns demo.caller)\n(defn old-fn [] :old)\n")

(def ^{:stratum 0} ^:private local-calling-caller
  "demo.caller calling old-fn, which it does not define."
  "(ns demo.caller)\n(defn call [] (old-fn))\n")

(def ^{:stratum 0} ^:private dep-shadow-client-source
  "A namespace that requires demo.dep-shadow, whose file declares demo.dep."
  "(ns demo.client\n  (:require [demo.dep-shadow]))\n")

(def ^{:stratum 0} ^:private alias-first-client-source
  "demo.client naming demo.dep-shadow with :as-alias, which creates that
   namespace, before it requires it."
  "(ns demo.client\n  (:require [demo.dep-shadow :as-alias shadow]\n            [demo.dep-shadow]))\n")

(def ^{:stratum 0} ^:private spawn-path "src/demo/spawn.clj")

(def ^{:stratum 0} ^:private aot-deps
  "deps.edn of a temp project whose classpath also holds compiled classes."
  "{:paths [\"src\" \"classes\"] :deps {org.clojure/clojure {:mvn/version \"1.12.0\"}}}")

(def ^{:stratum 0} ^:private target-path "src/demo/target.clj")

(def ^{:stratum 0} ^:private compiled-target-source
  "demo.target as compiled: it defines old-fn."
  "(ns demo.target)\n(defn old-fn [] :old)\n")

(def ^{:stratum 0} ^:private broken-target-source
  "demo.target as written: it drops old-fn and still calls it."
  "(ns demo.target)\n(defn call [] (old-fn))\n")

(def ^{:stratum 0} ^:private dropped-target-source
  "demo.target as written: it drops old-fn."
  "(ns demo.target)\n(defn new-fn [] :new)\n")

(def ^{:stratum 0} ^:private bridge-caller-source
  "A namespace that reaches demo.target only through demo.bridge and calls
   old-fn, which only the compiled demo.target defines."
  "(ns demo.client\n  (:require [demo.bridge]))\n(defn call [] (demo.target/old-fn))\n")

(def ^{:stratum 0} ^:private preloading-user-source
  "A classpath user.clj, which runs before the program starts, requiring
   demo.bridge."
  "(require 'demo.bridge)\n")

(def ^{:stratum 0} ^:private preloading-shadow-user-source
  "A classpath user.clj, which runs before the program starts, requiring
   demo.dep-shadow, whose file declares demo.dep."
  "(require 'demo.dep-shadow)\n")

(def ^{:stratum 0} ^:private shadowing-user-source
  "A classpath user.clj, which runs before the program starts, defining
   user/read, which reads nothing, over clojure.core's read."
  "(defn read [& _] nil)\n")

(def ^{:stratum 0} ^:private bridge-source
  "An unwritten namespace that requires demo.target."
  "(ns demo.bridge\n  (:require [demo.target]))\n")

(def ^{:stratum 0} ^:private bridge-client-source
  "A namespace that requires demo.bridge."
  "(ns demo.client\n  (:require [demo.bridge]))\n")

(def ^{:stratum 0} ^:private nameless-ns-path
  "A written file whose ns form names no namespace."
  "src/demo/nameless.clj")

(def ^{:stratum 0} ^:private no-ns-path
  "A file on the classpath that declares no namespace, as data_readers.clj."
  "src/data_readers.clj")

(def ^{:stratum 0} ^:private off-classpath-path
  "A namespace outside the project's :paths, as a build script is."
  "scripts/tool.clj")

(defn- ^{:stratum 0} spawning-source
  "A namespace whose load starts a subprocess that creates MARKER after
   5 s unless it is stopped, and then evaluates the forms in THEN."
  [marker then]
  (str "(ns demo.spawn)\n"
       "(.start (ProcessBuilder. [\"sh\" \"-c\" \"sleep 5; touch " marker "\"]))\n"
       then))

(defn- ^{:stratum 0} hook-spawning-source
  "A namespace that registers a shutdown hook, which starts a subprocess
   creating MARKER after 5 s, and then fails to load. The hook waits 1 s
   first, past any cleanup that runs beside it."
  [marker]
  (str "(ns demo.spawn)\n"
       "(.addShutdownHook (Runtime/getRuntime) (Thread. #(do (Thread/sleep 1000) (.start (ProcessBuilder. [\"sh\" \"-c\" \"sleep 5; touch " marker "\"])))))\n"
       "(throw (ex-info \"hook spawn then fail\" {}))\n"))

(defn- ^{:stratum 0} written-file
  "A :code/files entry as the implement artifact collector writes it."
  [path content action]
  {:path path :content content :action action})

(defn- ^{:stratum 0} temp-project!
  "A temp dir holding FILES ({path content}). Returns its path string."
  [files]
  (let [dir (fs/create-temp-dir {:prefix "mf-load-gate-test-"})]
    (doseq [[path content] files]
      (fs/create-dirs (fs/parent (fs/path dir path)))
      (spit (str (fs/path dir path)) content))
    (str dir)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private alias-once-source
  "demo.once naming demo.client with :as-alias, which does not load it."
  (str/replace-first once-source "(ns demo.once)" "(ns demo.once\n  (:require [demo.client :as-alias client]))"))

(def ^{:stratum 1} ^:private prefix-alias-once-source
  "The same :as-alias in a prefix list."
  (str/replace-first once-source "(ns demo.once)" "(ns demo.once\n  (:require (demo [client :as-alias client])))"))

(defn- ^{:stratum 1} compiled-project!
  "A temp project holding FILES, with COMPILE-NS and what it requires
   compiled into classes/, then REWRITES ({path content}) written over its
   sources, with every class dated an hour ahead of them. Returns its dir."
  [files compile-ns rewrites]
  (let [dir (temp-project! (assoc files "deps.edn" aot-deps "classes/.keep" ""))]
    (run/run-on-host {:execution/worktree-path dir}
                     ["clojure" "-M" "-e" (str "(binding [*compile-path* \"classes\"] (compile '" compile-ns "))")]
                     outer-bound-ms)
    (doseq [[path content] rewrites]
      (spit (str (fs/path dir path)) content))
    (doseq [class (fs/glob dir "classes/**.class")]
      (fs/set-last-modified-time class (.plusSeconds (java.time.Instant/now) 3600)))
    dir))

(defn- ^{:stratum 1} check-in!
  "Run the :load gate on FILES written into a temp project holding
   PROJECT-FILES, and delete the project after."
  [project-files written]
  (let [dir (temp-project! project-files)]
    (try
      (gate/check-gate :load {:code/files written} {:execution/worktree-path dir})
      (finally (fs/delete-tree dir)))))

(defn- ^{:stratum 1} project-with-caller
  "deps.edn, demo.dep, and CALLER-SOURCE as demo.caller."
  [caller-source]
  {"deps.edn"         clojure-version-deps
   "src/demo/dep.clj" dep-source
   caller-path        caller-source})

(defn- ^{:stratum 1} bounded-run!
  "Run the load command on the written PATH of a temp project holding
   FILES ({path content}), bounded by `inner-bound-ms` in the JVM and
   `outer-bound-ms` around it. Returns the run's outcome, with its gate
   result under :result."
  [files path]
  (let [dir (temp-project! (assoc files "deps.edn" clojure-version-deps))]
    (try
      (let [command (program/load-command [:dev :test] [path] inner-bound-ms)
            outcome (run/run-on-host {:execution/worktree-path dir} command outer-bound-ms)]
        (assoc outcome :result (program/outcome->result outcome [:dev :test] inner-bound-ms)))
      (finally (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-newer-compiled-class-does-not-stand-in-for-the-source-test
  (testing "given demo.caller compiled while loadable, then a broken source older than its class → the source fails the gate"
    (let [dir (compiled-project! {"src/demo/dep.clj" dep-source caller-path loadable-caller}
                                 'demo.caller {caller-path unloadable-caller})]
      (try
        (let [result (gate/check-gate :load {:code/files [(written-file caller-path unloadable-caller :modify)]}
                                      {:execution/worktree-path dir})]
          (is (seq (fs/glob dir "classes/demo/caller__init.class")))
          (is (false? (:passed? result)))
          (is (str/includes? (-> result :errors first :message) "No such var: dep/absent")))
        (finally (fs/delete-tree dir)))))
  (testing "given demo.target's class defining old-fn, loaded first through an unwritten bridge, and a written source that drops old-fn but calls it → the source fails the gate"
    (let [dir (compiled-project! {target-path compiled-target-source "src/demo/bridge.clj" bridge-source}
                                 'demo.bridge {target-path broken-target-source client-path bridge-client-source})]
      (try
        (let [result (gate/check-gate :load {:code/files [(written-file client-path bridge-client-source :create)
                                                          (written-file target-path broken-target-source :modify)]}
                                      {:execution/worktree-path dir})]
          (is (seq (fs/glob dir "classes/demo/target__init.class")))
          (is (false? (:passed? result)))
          (is (str/includes? (-> result :errors first :message) "old-fn")))
        (finally (fs/delete-tree dir)))))
  (doseq [[preload user-files] [["" {}] [", with a user.clj that preloads the bridge," {"src/user.clj" preloading-user-source}]]]
    (testing (str "given that class, a written demo.target that drops old-fn, and a written client calling old-fn through the unwritten bridge" preload " → the client fails the gate")
      (let [dir (compiled-project! {target-path compiled-target-source "src/demo/bridge.clj" bridge-source}
                                   'demo.bridge (merge {target-path dropped-target-source client-path bridge-caller-source}
                                                       user-files))]
        (try
          (let [result (gate/check-gate :load {:code/files [(written-file client-path bridge-caller-source :create)
                                                            (written-file target-path dropped-target-source :modify)]}
                                        {:execution/worktree-path dir})]
            (is (false? (:passed? result)))
            (is (str/includes? (-> result :errors first :message) "No such var: demo.target/old-fn")))
          (finally (fs/delete-tree dir))))))
  (testing "given demo.target's class alone, a source-only bridge that a user.clj preloads, and a written client calling old-fn through the bridge → the client passes"
    (let [dir (compiled-project! {target-path compiled-target-source "src/demo/bridge.clj" bridge-source}
                                 'demo.target {client-path bridge-caller-source "src/user.clj" preloading-user-source})]
      (try
        (let [result (gate/check-gate :load {:code/files [(written-file client-path bridge-caller-source :create)]}
                                      {:execution/worktree-path dir})]
          (is (empty? (fs/glob dir "classes/demo/bridge__init.class")))
          (is (true? (:passed? result)) (-> result :errors first :message)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-load-past-its-bound-stops-its-own-jvm-test
  (testing "given a namespace whose load outlives the JVM's bound → the JVM stops itself and reports a timeout"
    (let [outcome (bounded-run! {slow-path slow-source} slow-path)]
      (is (false? (:timed-out? outcome)))
      (is (= program/self-stop-exit-code (:exit outcome)))
      (is (= (messages/t :load/timed-out {:timeout-ms inner-bound-ms})
             (-> outcome :result :errors first :message))))))

(deftest ^{:stratum 2} a-blocking-user-clj-is-killed-past-the-bound-test
  (testing "given a classpath user.clj that blocks, where timeout(1) is installed → the JVM is killed before the run's bound, as a timeout"
    (when (fs/which "timeout")
      (let [outcome (bounded-run! {"src/user.clj" blocking-user-source "src/demo/dep.clj" dep-source} "src/demo/dep.clj")]
        (is (false? (:timed-out? outcome)))
        (is (contains? program/timeout-exit-codes (:exit outcome)))
        (is (= (messages/t :load/timed-out {:timeout-ms inner-bound-ms})
               (-> outcome :result :errors first :message)))))))

(deftest ^{:stratum 2} a-jvm-killed-before-its-bound-fails-with-its-output-test
  (testing "given a namespace whose JVM is killed with SIGKILL early → the gate fails with its stderr, not as timed out"
    (let [outcome (bounded-run! {killed-path killed-source} killed-path)
          message (-> outcome :result :errors first :message)]
      (is (= 137 (:exit outcome)))
      (is (str/includes? message "killed early"))
      (is (not= (messages/t :load/timed-out {:timeout-ms inner-bound-ms}) message)))))

(deftest ^{:stratum 2} a-shutdown-hook-does-not-hold-the-jvm-test
  (testing "given a loadable namespace whose shutdown hook blocks → the JVM exits 0 without running the hook"
    (let [outcome (bounded-run! {hook-path hook-source} hook-path)]
      (is (= 0 (:exit outcome)))
      (is (true? (-> outcome :result :passed?)))))
  (testing "given that hook and then a failing form → the JVM halts with status 1 without running the hook, and the gate fails with the error"
    (let [outcome (bounded-run! {hook-path (str hook-source "(throw (ex-info \"hook then fail\" {}))\n")} hook-path)]
      (is (= 1 (:exit outcome)))
      (is (str/includes? (-> outcome :result :errors first :message) "hook then fail"))))
  (testing "given that hook and then System/exit, which waits on the hook → the JVM stops itself at its bound and the gate fails as timed out"
    (let [outcome (bounded-run! {hook-path (str hook-source "(System/exit 3)\n")} hook-path)]
      (is (false? (:timed-out? outcome)))
      (is (= program/self-stop-exit-code (:exit outcome)))
      (is (= (messages/t :load/timed-out {:timeout-ms inner-bound-ms})
             (-> outcome :result :errors first :message))))))

(deftest ^{:stratum 2} a-namespace-that-does-not-load-fails-test
  (testing "given a written namespace calling a var its dependency lacks → the gate fails with the JVM's error"
    (let [result (check-in! (project-with-caller unloadable-caller)
                            [(written-file caller-path unloadable-caller :create)])]
      (is (false? (:passed? result)))
      (is (= :load-failed (-> result :errors first :type)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given the same namespace declared with clojure.core/ns → the gate fails with the JVM's error"
    (let [result (check-in! (project-with-caller qualified-ns-caller)
                            [(written-file caller-path qualified-ns-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given a user.clj that defines user/read, which reads nothing → the gate still reads and fails the namespace"
    (let [result (check-in! (assoc (project-with-caller unloadable-caller) "src/user.clj" shadowing-user-source)
                            [(written-file caller-path unloadable-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent")))))

(deftest ^{:stratum 2} the-written-file-is-loaded-not-its-namespace-name-test
  (testing "given a written file whose namespace another, loadable file already holds → the written file fails the gate"
    (let [result (check-in! (assoc (project-with-caller loadable-caller) shadow-path unloadable-caller)
                            [(written-file shadow-path unloadable-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given a broken demo.caller written in lib, a classpath directory after src, while src holds a loadable one → the written file fails the gate"
    (let [result (check-in! (assoc (project-with-caller loadable-caller)
                                   "deps.edn" (str/replace clojure-version-deps "[\"src\"]" "[\"src\" \"lib\"]")
                                   "lib/demo/caller.clj" unloadable-caller)
                            [(written-file "lib/demo/caller.clj" unloadable-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (str (-> result :errors first :message)) "No such var: dep/absent"))))
  (testing "given a loadable written file declaring a namespace whose broken file is written after it → the broken file fails the gate"
    (let [result (check-in! (assoc (project-with-caller unloadable-caller) shadow-path loadable-caller)
                            [(written-file shadow-path loadable-caller :create)
                             (written-file caller-path unloadable-caller :modify)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given a written namespace that requires the file declaring demo.caller → the broken demo.caller file fails the gate"
    (let [result (check-in! (assoc (project-with-caller unloadable-caller)
                                   shadow-path loadable-caller client-path shadow-client-source)
                            [(written-file client-path shadow-client-source :create)
                             (written-file caller-path unloadable-caller :modify)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given a written file declaring demo.dep listed first → demo.caller compiles against the demo.dep file and fails"
    (let [result (check-in! (assoc (project-with-caller unloadable-caller) dep-shadow-path dep-shadow-source)
                            [(written-file dep-shadow-path dep-shadow-source :create)
                             (written-file caller-path unloadable-caller :modify)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
  (testing "given a written demo.caller .clj defining old-fn and a written .cljc of it calling old-fn without defining it → the .cljc fails the gate"
    (let [result (check-in! {"deps.edn" clojure-version-deps caller-path defining-caller
                             "src/demo/caller.cljc" local-calling-caller}
                            [(written-file caller-path defining-caller :create)
                             (written-file "src/demo/caller.cljc" local-calling-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "Unable to resolve symbol: old-fn"))))
  (testing "given demo.dep and demo.caller .clj files, a written .cljc of demo.dep defining absent, then a written .cljc of demo.caller calling it → the caller's .cljc fails against demo.dep's .clj"
    (let [dep-cljc (str dep-source "(defn absent [] :absent)\n")
          result   (check-in! (assoc (project-with-caller loadable-caller)
                                     "src/demo/dep.cljc" dep-cljc "src/demo/caller.cljc" unloadable-caller)
                              [(written-file "src/demo/dep.cljc" dep-cljc :create)
                               (written-file "src/demo/caller.cljc" unloadable-caller :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (str (-> result :errors first :message)) "No such var: dep/absent")))))

(deftest ^{:stratum 2} a-required-file-declaring-another-namespace-fails-test
  (let [project (assoc (project-with-caller unloadable-caller)
                       dep-shadow-path dep-shadow-source client-path dep-shadow-client-source)
        client  (written-file client-path dep-shadow-client-source :create)
        caller  (written-file caller-path unloadable-caller :modify)]
    (testing "given a written namespace requiring demo.dep-shadow, whose file declares demo.dep, and then demo.caller → the gate fails, naming both"
      (let [result (check-in! project [client caller])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "{demo.dep-shadow demo.dep}"))))
    (testing "given the same with demo.dep's own file written too → it loads into a fresh demo.dep, and demo.caller fails"
      (let [result (check-in! project [client (written-file "src/demo/dep.clj" dep-source :modify) caller])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "No such var: dep/absent"))))
    (testing "given demo.client naming demo.dep-shadow with :as-alias before it requires it → the gate fails, naming both"
      (let [result (check-in! (assoc project client-path alias-first-client-source)
                              [(written-file client-path alias-first-client-source :create) caller])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "{demo.dep-shadow demo.dep}"))))
    (testing "given a user.clj that requires demo.dep-shadow before the program, and a written demo.caller → the gate fails, naming both"
      (let [result (check-in! (assoc project "src/user.clj" preloading-shadow-user-source) [caller])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "{demo.dep-shadow demo.dep}"))))
    (testing "given demo.client, demo.caller and then a written demo.dep-shadow .cljc, whose load unloads the misnamed demo.dep-shadow → the gate still fails, naming both"
      (let [cljc   (written-file dep-shadow-cljc-path dep-shadow-cljc-source :create)
            result (check-in! (assoc project dep-shadow-cljc-path dep-shadow-cljc-source) [client caller cljc])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "{demo.dep-shadow demo.dep}"))))
    (testing "given a written demo.dep-shadow .cljc requiring demo.client, which loads the misnamed file, then a written demo.caller .cljc calling absent → the gate fails, naming both"
      (let [result (check-in! (assoc (project-with-caller loadable-caller)
                                     dep-shadow-path dep-shadow-source client-path dep-shadow-client-source
                                     dep-shadow-cljc-path client-requiring-dep-shadow-cljc-source
                                     "src/demo/caller.cljc" unloadable-caller)
                              [(written-file dep-shadow-cljc-path client-requiring-dep-shadow-cljc-source :create)
                               (written-file "src/demo/caller.cljc" unloadable-caller :create)])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "{demo.dep-shadow demo.dep}"))))
    (testing "given only that written .cljc, which nothing requires → the gate passes: the name it registers is its own"
      (let [cljc   (written-file dep-shadow-cljc-path dep-shadow-cljc-source :create)
            result (check-in! (assoc project dep-shadow-cljc-path dep-shadow-cljc-source) [cljc])]
        (is (true? (:passed? result)))
        (is (empty? (:errors result)))))))

(deftest ^{:stratum 2} a-loaded-namespace-leaves-no-subprocess-test
  (doseq [[outcome then passed?] [["loads" "" true]
                                  ["throws" "(throw (ex-info \"spawn then fail\" {}))\n" false]
                                  ["exits" "(System/exit 0)\n" false]]]
    (testing (str "given a namespace that starts a subprocess and then " outcome " → the subprocess stops with the JVM")
      (let [dir    (fs/create-temp-dir {:prefix "mf-load-gate-spawn-"})
            marker (str (fs/path dir "survived"))
            source (spawning-source marker then)
            result (check-in! {"deps.edn" clojure-version-deps spawn-path source}
                              [(written-file spawn-path source :create)])]
        (is (= passed? (:passed? result)))
        (Thread/sleep 7000)
        (is (not (fs/exists? marker)))
        (fs/delete-tree dir))))
  (testing "given a namespace whose shutdown hook starts a subprocess, and which then throws → no subprocess starts"
    (let [dir    (fs/create-temp-dir {:prefix "mf-load-gate-spawn-"})
          marker (str (fs/path dir "survived"))
          source (hook-spawning-source marker)
          result (check-in! {"deps.edn" clojure-version-deps spawn-path source}
                            [(written-file spawn-path source :create)])]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :message) "hook spawn then fail"))
      (Thread/sleep 7000)
      (is (not (fs/exists? marker)))
      (fs/delete-tree dir))))

(deftest ^{:stratum 2} an-ns-form-without-a-name-fails-test
  (doseq [source ["(ns)\n" "(clojure.core/ns)\n"]]
    (testing (str "given a written file whose first form is " (str/trim source) " → the gate fails with the ns spec error")
      (let [result (check-in! {"deps.edn" clojure-version-deps nameless-ns-path source}
                              [(written-file nameless-ns-path source :create)])]
        (is (false? (:passed? result)))
        (is (str/includes? (-> result :errors first :message) "clojure.core/ns"))))))

(deftest ^{:stratum 2} a-written-namespace-another-requires-loads-once-test
  (testing "given a written namespace that another written one requires → it loads once, and the gate passes"
    (let [result (check-in! {"deps.edn" clojure-version-deps once-path once-source client-path client-source}
                            [(written-file client-path client-source :create)
                             (written-file once-path once-source :create)])]
      (is (true? (:passed? result)))))
  (testing "given the same namespaces with the require in a prefix list → it loads once, and the gate passes"
    (let [result (check-in! {"deps.edn" clojure-version-deps once-path once-source client-path prefix-client-source}
                            [(written-file client-path prefix-client-source :create)
                             (written-file once-path once-source :create)])]
      (is (true? (:passed? result)))))
  (testing "given demo.client written first, naming demo.once in :use with :as-alias, which loads it → it loads once, and the gate passes"
    (let [client "(ns demo.client\n  (:use [demo.once :as-alias once]))\n"
          result (check-in! {"deps.edn" clojure-version-deps once-path once-source client-path client}
                            [(written-file client-path client :create)
                             (written-file once-path once-source :create)])]
      (is (true? (:passed? result)) (-> result :errors first :message))))
  (testing "given demo.once written at shared/once.clj and through src/demo/once.clj, a link to it → it loads once, and the gate passes"
    (let [dir (temp-project! {"deps.edn" clojure-version-deps "src/demo/.keep" "" shared-once-path once-source})]
      (try
        (fs/create-sym-link (fs/path dir once-path) (fs/path dir shared-once-path))
        (let [result (gate/check-gate :load {:code/files [(written-file once-path once-source :create)
                                                          (written-file shared-once-path once-source :create)]}
                                      {:execution/worktree-path dir})]
          (is (true? (:passed? result)) (-> result :errors first :message)))
        (finally (fs/delete-tree dir)))))
  (doseq [[shape source] [["a vector" alias-once-source] ["a prefix list" prefix-alias-once-source]]]
    (testing (str "given demo.once written first, naming demo.client with :as-alias in " shape ", and demo.client requiring it → it loads once, and the gate passes")
      (let [result (check-in! {"deps.edn" clojure-version-deps once-path source client-path client-source}
                              [(written-file once-path source :create)
                               (written-file client-path client-source :create)])]
        (is (true? (:passed? result)))))))

(deftest ^{:stratum 2} a-refreshed-namespace-keeps-its-extensions-test
  (testing "given written demo.first, demo.multi and demo.second, where demo.first loads demo.multi through an unwritten demo.impl that extends its multimethod, and demo.second calls it → passes"
    (let [files  {"src/demo/first.clj"  "(ns demo.first\n  (:require [demo.impl]))\n"
                  "src/demo/multi.clj"  "(ns demo.multi)\n(defmulti describe :kind)\n"
                  "src/demo/second.clj" (str "(ns demo.second\n  (:require [demo.impl] [demo.multi :as multi]))\n"
                                             "(def described (multi/describe {:kind :thing}))\n")}
          result (check-in! (assoc files
                                   "deps.edn" clojure-version-deps
                                   "src/demo/impl.clj" (str "(ns demo.impl\n  (:require [demo.multi :as multi]))\n"
                                                            "(defmethod multi/describe :thing [_] :a-thing)\n"))
                            (mapv (fn [path] (written-file path (files path) :create))
                                  ["src/demo/first.clj" "src/demo/multi.clj" "src/demo/second.clj"]))]
      (is (true? (:passed? result)) (-> result :errors first :message)))))

(deftest ^{:stratum 2} a-namespace-reached-through-a-link-is-loaded-test
  (doseq [[layout files [link target] path]
          [["src/demo, a link to a directory outside the classpath, and demo.caller written there"
            {"src/.keep" "" "shared/demo/dep.clj" dep-source "shared/demo/caller.clj" unloadable-caller}
            ["src/demo" "shared/demo"] caller-path]
           ["src/demo, a link to shared/demo, and demo.caller written at its path in shared/demo"
            {"src/.keep" "" "shared/demo/dep.clj" dep-source "shared/demo/caller.clj" unloadable-caller}
            ["src/demo" "shared/demo"] "shared/demo/caller.clj"]
           ["src/demo, a link to shared/lib, and demo.caller written at its path in shared/lib"
            {"src/.keep" "" "shared/lib/dep.clj" dep-source "shared/lib/caller.clj" unloadable-caller}
            ["src/demo" "shared/lib"] "shared/lib/caller.clj"]
           ["src/demo, a link to shared/lib, and demo.caller written in shared/lib/shadow.clj"
            {"src/.keep" "" "shared/lib/dep.clj" dep-source "shared/lib/shadow.clj" unloadable-caller}
            ["src/demo" "shared/lib"] "shared/lib/shadow.clj"]
           ["src/demo/caller.clj, a link to shared/caller.clj, and demo.caller written through it"
            {"src/demo/dep.clj" dep-source "shared/caller.clj" unloadable-caller}
            ["src/demo/caller.clj" "shared/caller.clj"] caller-path]
           ["src/demo/caller.clj, a link to shared/caller.clj, and demo.caller written at shared/caller.clj"
            {"src/demo/dep.clj" dep-source "shared/caller.clj" unloadable-caller}
            ["src/demo/caller.clj" "shared/caller.clj"] "shared/caller.clj"]
           ["linked, a link to src, and demo.caller written through it"
            (project-with-caller unloadable-caller) ["linked" "src"] "linked/demo/caller.clj"]]]
    (testing (str "given " layout ", calling a var its dependency lacks → the gate fails with the JVM's error")
      (let [dir (temp-project! (assoc files "deps.edn" clojure-version-deps))]
        (try
          (fs/create-sym-link (fs/path dir link) (fs/path dir target))
          (let [result (gate/check-gate :load {:code/files [(written-file path unloadable-caller :create)]}
                                        {:execution/worktree-path dir})]
            (is (false? (:passed? result)))
            (is (str/includes? (str (-> result :errors first :message)) "No such var: dep/absent")))
          (finally (fs/delete-tree dir)))))))

(deftest ^{:stratum 2} what-a-loaded-namespace-prints-does-not-hide-the-report-test
  (testing "given a namespace whose thread floods stdout past the capture limit → passes"
    (let [result (check-in! {"deps.edn" clojure-version-deps noisy-path flooding-source}
                            [(written-file noisy-path flooding-source :create)])]
      (is (true? (:passed? result)))))
  (testing "given a namespace that sets the printer's roots and set!s *assert* → passes"
    (let [result (check-in! {"deps.edn" clojure-version-deps "src/demo/printer.clj" printer-source}
                            [(written-file "src/demo/printer.clj" printer-source :create)])]
      (is (true? (:passed? result))))))

(deftest ^{:stratum 2} a-namespace-that-loads-passes-test
  (testing "given a loadable namespace, a user.clj that prints without a newline, a file with no ns form, and two off the classpath, one the reader cannot read → passes, warning of the last two"
    (let [unreadable "#tool/config {}\n"
          result (check-in! (assoc (project-with-caller loadable-caller)
                                   "src/user.clj"     printing-user-source
                                   no-ns-path        "{}\n"
                                   off-classpath-path "(ns tool)\n"
                                   "scripts/config.clj" unreadable)
                            [(written-file caller-path loadable-caller :create)
                             (written-file no-ns-path "{}\n" :create)
                             (written-file off-classpath-path "(ns tool)\n" :create)
                             (written-file "scripts/config.clj" unreadable :create)])]
      (is (true? (:passed? result)) (-> result :errors first :message))
      (is (= [off-classpath-path "scripts/config.clj"] (mapv :path (:warnings result))))))
  (testing "given a written namespace that catches a failed require of demo.opt, whose file declares demo.opt → passes"
    (let [client "(ns demo.client)\n(try (require 'demo.opt) (catch Exception _ nil))\n"
          result (check-in! {"deps.edn"         clojure-version-deps
                             "src/demo/opt.clj" "(ns demo.opt)\n(throw (ex-info \"broken\" {}))\n"
                             client-path        client}
                            [(written-file client-path client :create)])]
      (is (true? (:passed? result)))))
  (testing "given a namespace that loads only with the property the :dev alias's :jvm-opts set, and an alias :main-opts that would exit → passes"
    (let [deps   (str "{:paths [\"src\"] :deps {org.clojure/clojure {:mvn/version \"1.12.0\"}}"
                      " :aliases {:dev {:jvm-opts [\"-Ddemo.mode=dev\"] :main-opts [\"-e\" \"(System/exit 9)\"]}}}")
          source "(ns demo.mode)\n(when-not (= \"dev\" (System/getProperty \"demo.mode\")) (throw (ex-info \"demo.mode unset\" {})))\n"
          result (check-in! {"deps.edn" deps "src/demo/mode.clj" source}
                            [(written-file "src/demo/mode.clj" source :create)])]
      (is (true? (:passed? result)) (-> result :errors first :message)))))

(deftest ^{:stratum 2} the-checkout-keeps-no-classpath-cache-test
  (testing "given a checkout without .cpcache → the check leaves none for a release's `git add -A` to stage"
    (let [dir (temp-project! (project-with-caller loadable-caller))]
      (try
        (gate/check-gate :load
                         {:code/files [(written-file caller-path loadable-caller :create)]}
                         {:execution/worktree-path dir})
        (is (not (fs/exists? (fs/path dir ".cpcache"))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-worktree-without-deps-edn-is-not-checked-test
  (testing "given no deps.edn → passes with a warning that nothing was loaded"
    (let [result (check-in! {caller-path unloadable-caller}
                            [(written-file caller-path unloadable-caller :create)])]
      (is (true? (:passed? result)))
      (is (= [:load-skipped] (mapv :type (:warnings result)))))))

(deftest ^{:stratum 2} a-host-whose-sh-finds-no-clojure-is-not-checked-test
  (testing "given deps.edn and a PATH without `clojure` → the load script reports that its sh found none"
    (let [dir  (temp-project! (project-with-caller unloadable-caller))
          path (str (fs/create-temp-dir {:prefix "mf-load-gate-path-"}))]
      (try
        (let [[_ & args] (program/load-command [:dev :test] [caller-path] inner-bound-ms)
              outcome    (apply process/sh {:dir dir :extra-env {"PATH" path}} (str (fs/which "sh")) args)]
          (is (program/no-clojure? outcome) (:err outcome)))
        (finally (fs/delete-tree dir) (fs/delete-tree path))))))
