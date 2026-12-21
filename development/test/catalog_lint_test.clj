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
(ns catalog-lint-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-lint :as lint]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} command
  ["-Sdeps" (pr-str {:deps {'io.github.miniforge-ai/stratum-lint
                            {:git/sha lint/pin :deps/root "clojure"}}}) "-m" "stratum-lint.interface"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bounded-contents-only
  (doseq [request [[true []] ["--fix" ["x"]] [true [{"path" "/etc/passwd"}]]
                   [true ["x"] "file"] [false (vec (repeat 65 ""))]]]
    (is (thrown? Exception (lint/inspect! "unused" request))))
  (is (thrown? Exception (lint/run-client! (constantly [0 [] nil]) (assoc command 1 "{}"))))
  (is (thrown? Exception (lint/run-client! (constantly nil) command)))
  (is (thrown? Exception (lint/run-client! (constantly [2 [] nil]) command))))

(deftest ^{:stratum 1} worker-round-trip
  (fs/with-temp-dir [root {:prefix "lint-"}]
    (let [file (str (fs/path root "user.clj"))
          socket (str (fs/path root "s"))
          invoke (partial lint/run-client! (partial lint/connect! socket))
          observed (atom [])
          run-tool (fn [opts _bb & argv]
                     (let [basename (last argv)
                           copy (str (fs/path (:dir opts) basename))]
                       (swap! observed conj [argv (keys (:env opts)) (slurp copy)])
                       (if (= "--fix" (nth argv 4))
                         (do (spit copy "fixed") {:exit 0 :out ""})
                         {:exit 1 :out "0.clj:1:2: SL003 private details\n" :err "private"})))]
      (spit file "input")
      (with-redefs [p/sh run-tool]
        (lint/serve! socket "/tool"
                     (fn []
                       (is (thrown? Exception (lint/connect! socket [false []])))
                       (is (= (str file ":1:2: SL003\n") (with-out-str (is (= 1 (invoke (conj command file)))))))
                       (is (= "input" (slurp file)))
                       (is (= 0 (invoke (conj command "--fix" file))))
                       (is (= "fixed" (slurp file))))))
      (is (= [[["-cp" "/tool" "-m" "stratum-lint.interface" "0.clj"] ["HOME"] "input"]
              [["-cp" "/tool" "-m" "stratum-lint.interface" "--fix" "0.clj"] ["HOME"] "input"]]
             @observed))
      (is (thrown? Exception (invoke (conj command file)))))))
