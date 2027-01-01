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
(ns ai.miniforge.agent.reviewer.criteria-evidence-test-support
  "A change to check criteria evidence against: a source file, its test, a
   doc, a script, a script under `tests/` and a Clojure file that does not
   read; and the files it left alone.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} source-path "components/x/src/ai/x/core.clj")

(def ^{:stratum 0} unchanged-path "components/y/src/ai/y/main.clj")

(def ^{:stratum 0} unchanged-script-path "scripts/app.py")

(def ^{:stratum 0} unchanged-native-path "native/app.cpp")

(def ^{:stratum 0} test-path "components/x/test/ai/x/core_test.clj")

(def ^{:stratum 0} doc-path "docs/x.md")

(def ^{:stratum 0} deleted-path
  "A doc the change deleted: `changed` holds it empty, as `file-artifacts` reads a deletion."
  "docs/old.md")

(def ^{:stratum 0} script-path "scripts/check.py")

(def ^{:stratum 0} tests-dir-path "projects/x/tests/check_client.py")

(def ^{:stratum 0} broken-path "components/x/src/ai/x/broken.clj")

(def ^{:stratum 0} new-fn "run-checks")

(def ^{:stratum 0} live-call "(run-checks ctx :strict)")

(def ^{:stratum 0} old-fn "old-fn")

(def ^{:stratum 0} old-call "(old-fn ctx)")

(def ^{:stratum 0} changed-var-call "(core/run-checks ctx)")

(def ^{:stratum 0} nested-call "(core/nested-fn ctx)")

(def ^{:stratum 0} keyword-call "(:x/run-checks ctx)")

(def ^{:stratum 0} method-call "(core/stop job)")

(def ^{:stratum 0} conditional-method-call "(core/halt job)")

(def ^{:stratum 0} spliced-method-call "(core/pause job)")

(def ^{:stratum 0} nested-method-call "(core/resume job)")

(def ^{:stratum 0} spliced-nested-method-call "(core/retire job)")

(def ^{:stratum 0} conditional-name-call "(core/guard ctx)")

(def ^{:stratum 0} spliced-conditional-method-call "(core/drain job)")

(def ^{:stratum 0} conditional-params-method-call "(core/reset job)")

(def ^{:stratum 0} struct-call "(struct core/layout 1)")

(def ^{:stratum 0} inline-call "(core/twice ctx)")

(def ^{:stratum 0} broken-call "(broken/f ctx)")

(def ^{:stratum 0} script-call "run_checks(ctx)")

(def ^{:stratum 0} dotted-script-call "check.run_checks(ctx)")

(def ^{:stratum 0} global-native-call "::run_checks(ctx);")

(def ^{:stratum 0} dotted-call "(ai.x.core.run-checks ctx)")

(def ^{:stratum 0} constructor-call "(Job. ctx)")

(def ^{:stratum 0} extended-call "(core/finish job)")

(def ^{:stratum 0} cljs-method-call "(core/settle n)")

(def ^{:stratum 0} helper-call "(core/helper ctx)")

(def ^{:stratum 0} dropped-call "(core/dropped-fn ctx)")

(def ^{:stratum 0} templated-call "(core/spawned ctx)")

(def ^{:stratum 0} unquoted-call "(core/snapshot-fn ctx)")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} changed
  {source-path (str "(ns ai.x.core\n  (:require [ai.x.check :as check]))\n\n"
                    ";; (run-checks ctx :loose)\n"
                    "(defn- ^{:stratum 0} run-checks [ctx]\n  (check/all ctx))\n\n"
                    "(defn run! [ctx]\n  (run-checks\n    ctx\n    :strict))\n\n"
                    "(do #?@(:clj [(defn nested-fn [ctx] ctx)]))\n"
                    "(extend-type String check/Runner (stop [s] s) #?(:clj (halt [s] s)) #?@(:cljs [(pause [s] s)])\n"
                    "  #?(:clj #?(:clj (resume [s] s))) #?@(:cljs [#?(:cljs (retire [s] s))]))\n"
                    "(defn #?(:clj guard :cljs browser-guard) [ctx] ctx)\n"
                    "(extend-type Long check/Runner #?@(:clj #?(:clj [(drain [n] n)])) (reset #?(:clj [n] :cljs [m]) n))\n"
                    "(def registry (do (defn helper [x] (default-of old-fn x)) (defstruct layout :id) (definline twice [x] x) {}))\n"
                    "(defrecord Job [ctx])\n"
                    "(extend Job check/Runner {:finish (fn [job] job)})\n"
                    "(cljs.core/extend-type Long check/Runner (settle [n] n))\n"
                    "#_#?@(:clj []) (defn dropped-fn [ctx] ctx)\n"
                    "(defn skip [ctx] #_#?@(:clj []) (run-checks ctx :dropped))\n"
                    "(defmacro later [ctx] `(do #_(run-checks ~ctx :macro) nil))\n"
                    "(defmacro spawn [ctx] `(defn spawned [c#] ~ctx))\n"
                    "(def snapshot `~(defn snapshot-fn [] :new))\n"
                    "(def quoted '#?(:clj (f)) #?(:cljs (run-checks ctx :quoted)))\n"
                    "(comment (run-checks {} :strict) (defn old-fn [ctx] ctx))\n"
                    "(clojure.core/comment (defn old-fn [ctx] ctx))\n"
                    "(cljs.core/comment (defn old-fn [ctx] ctx))\n")
   test-path   "(ns ai.x.core-test)\n\n(deftest run-checks-test\n  (is (core/run! {})))\n;; (deftest ghost-test)\n"
   doc-path    "# X\n"
   deleted-path ""
   script-path "def run_checks(ctx):\n    return check_all(ctx)\n"
   tests-dir-path "def check_client():\n    run_checks(client)\n"
   broken-path "(defn f ["})

(def ^{:stratum 1} unchanged
  {unchanged-path (str "(ns ai.y.main)\n\n(defn main [ctx]\n  " old-call "\n  " changed-var-call "\n  " nested-call "\n  " keyword-call "\n  " method-call "\n  " conditional-method-call "\n  " spliced-method-call "\n  " helper-call "\n  " dropped-call "\n  " templated-call "\n  " unquoted-call "\n  " nested-method-call "\n  " spliced-nested-method-call "\n  " conditional-name-call "\n  " spliced-conditional-method-call "\n  " conditional-params-method-call "\n  " struct-call "\n  " inline-call "\n  " broken-call "\n  " dotted-call "\n  " constructor-call "\n  " extended-call "\n  " cljs-method-call ")\n")
   unchanged-script-path (str script-call "\n" dotted-script-call "\n")
   unchanged-native-path (str "int main() {\n  " global-native-call "\n}\n")})
