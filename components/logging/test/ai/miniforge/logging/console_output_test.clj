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
(ns ai.miniforge.logging.console-output-test
  "The default console outputs, `:edn` and `:human`, print on stderr, from
   any thread, so a command's stdout carries only its result (N5 §8.1)."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private thread-join-timeout-ms
  ;; How long the test waits for the raw thread to log and end while the
  ;; root bindings point at its writers. One log call takes well under a
  ;; millisecond; the margin is for a loaded host.
  5000)

(deftest ^{:stratum 0} test-a-bound-log-line-goes-to-stderr
  (doseq [output [:edn :human]]
    (testing (str "given " output " output on a thread that binds *out* → the line on stderr, none on stdout")
      (let [err (java.io.StringWriter.)
            out (with-out-str
                  (binding [*err* err]
                    (log/warn (log/create-logger {:output output}) :test :test/bound {:message "bound"})))]
        (is (str/includes? (str err) "test/bound"))
        (is (= "" out))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} raw-thread-output
  "Log one warn line through a logger with `output` from a raw `Thread`,
   which conveys no bindings, with the root bindings of `*out*` and `*err*`
   pointed at writers of their own. The roots are global, so they are set
   only for the thread's start and join, which waits at most
   `thread-join-timeout-ms`, and are restored in `finally`. Returns
   {:out :err :finished?}."
  [output]
  (let [logger   (log/create-logger {:output output})
        thread   (Thread. ^Runnable (fn [] (log/warn logger :test :test/raw-thread {:message "from a raw thread"})))
        out      (java.io.StringWriter.)
        err      (java.io.StringWriter.)
        root-out (.getRawRoot #'*out*)
        root-err (.getRawRoot #'*err*)]
    (try
      (alter-var-root #'*out* (constantly out))
      (alter-var-root #'*err* (constantly err))
      (.start thread)
      (.join thread (long thread-join-timeout-ms))
      (finally
        (alter-var-root #'*out* (constantly root-out))
        (alter-var-root #'*err* (constantly root-err))))
    {:out (str out) :err (str err) :finished? (not (.isAlive thread))}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-raw-thread-s-log-line-goes-to-stderr
  (doseq [output [:edn :human]]
    (testing (str "given " output " output from a raw Thread with no *out* binding → the line on stderr, none on stdout")
      (let [{:keys [out err finished?]} (raw-thread-output output)]
        (is finished? "the thread logged and ended within thread-join-timeout-ms")
        (is (str/includes? err "raw-thread") "the line is on stderr")
        (is (= "" out) "nothing is on stdout")))))
