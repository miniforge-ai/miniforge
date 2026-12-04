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
(ns ai.miniforge.agent-environment-kubernetes.kubectl-boundary-test
  "The kubectl boundary against real processes standing in for kubectl:
   the argument vector it builds, a binary that cannot start, and a call
   that outlives its deadline. No cluster is involved."
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.kubectl :as kubectl]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context "kind-boundary-test")

(def ^{:stratum 0} kubeconfig "/nonexistent/kubeconfig")

(def ^{:stratum 0} generous-deadline-ms
  "Long enough for `echo` or `cat` to start and exit on a loaded CI runner."
  10000)

(def ^{:stratum 0} short-deadline-ms
  "A deadline `sleep` is certain to outlive."
  200)

(def ^{:stratum 0} sleeper
  "A stand-in that ignores its arguments and sleeps far past `short-deadline-ms`."
  "sleep 30")

(def ^{:stratum 0} stdin-echo
  "A stand-in that ignores its arguments and copies stdin to stdout."
  "cat")

(defn- ^{:stratum 0} stand-in
  "An executable shell script running `body`, deleted when the JVM exits."
  [body]
  (let [file (.toFile (Files/createTempFile "kubectl-stand-in" ".sh" (make-array FileAttribute 0)))]
    (spit file (str "#!/bin/sh\n" body "\n"))
    (.setExecutable file true)
    (.deleteOnExit file)
    (.getPath file)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} settings
  "Boundary settings with `binary` standing in for kubectl."
  [binary deadline-ms]
  {:kubernetes/kubectl binary
   :kubernetes/context context
   :kubernetes/command-timeout-ms deadline-ms})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-call-names-the-configured-context
  (testing "given no kubeconfig → --context, then the call's arguments"
    (let [result (kubectl/run (settings "echo" generous-deadline-ms) ["get" "namespace"] nil)]
      (is (= 0 (:kubectl/exit result)))
      (is (= (str "--context " context " get namespace") (str/trim (:kubectl/out result))))))
  (testing "given a kubeconfig → --kubeconfig before --context"
    (let [result (kubectl/run (assoc (settings "echo" generous-deadline-ms) :kubernetes/kubeconfig kubeconfig) ["version"] nil)]
      (is (= (str "--kubeconfig " kubeconfig " --context " context " version") (str/trim (:kubectl/out result)))))))

(deftest ^{:stratum 2} test-stdin-reaches-the-process
  (let [result (kubectl/run (settings (stand-in stdin-echo) generous-deadline-ms) ["apply" "-f" "-"] "manifest body")]
    (is (= "manifest body" (:kubectl/out result)))))

(deftest ^{:stratum 2} test-a-binary-that-cannot-start-is-unavailable
  (let [result (kubectl/run (settings "/nonexistent/kubectl" generous-deadline-ms) ["get" "namespace"] nil)]
    (is (anomaly/anomaly? result))
    (is (= :unavailable (:anomaly/type result)))))

(deftest ^{:stratum 2} test-a-call-past-its-deadline-times-out
  (let [result (kubectl/run (settings (stand-in sleeper) short-deadline-ms) ["get" "namespace"] nil)]
    (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout (anomaly/subtype result)))))
