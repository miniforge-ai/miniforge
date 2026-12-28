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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-path-roots-test
  "An acquire's workdir and caller mount paths, checked against the roots
   before anything runs, through `acquire-environment!` on the stand-in
   runtime CLI (`with-fake-runtime`). An acquire whose paths pass runs
   the whole launch on it, over 100 ms, so that test is a project test:
   `acquire-path-roots-integration-test`."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :refer [with-fake-runtime]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.path-roots :as path-roots]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private roots
  "The packaged roots and the capsule's HOME, as the refusal names them."
  "/workspace, /tmp, /mnt, /home/agent")

(defn- ^{:stratum 0} acquired
  "acquire-environment! with ENV-CONFIG on an executor whose runtime is the
   stand-in CLI: [the result, every runtime call it made]."
  [env-config]
  (with-fake-runtime :podman []
    (fn [descriptor calls]
      (let [executor (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :descriptor descriptor)
            r        (proto/acquire-environment! executor "abcd1234efgh" env-config)]
        [r (calls)]))))

(def ^{:stratum 0} ^:private refused-workdirs
  ["/usr/local/bin" "/usr/local" "/usr/bin/x" "/etc" "/usr/lib" "/" "workspace" "/workspace/../etc"
   "/workspace/./sub" "/workspace2" "/workspace:/usr/local/bin" "/workspace,exec"])

(def ^{:stratum 0} ^:private refused-mounts
  "Caller mounts over a system directory, each [label env-config path]."
  [["a trusted writable mount at /bin"
    {:trust-level :trusted :mounts [{:host-path "/workspace" :container-path "/bin" :read-only? false}]} "/bin"]
   ["an untrusted mount at /usr/local/bin"
    {:mounts [{:host-path "/workspace" :container-path "/usr/local/bin" :read-only? true}]} "/usr/local/bin"]])

(deftest ^{:stratum 0} test-a-root-matches-whole-segments
  (testing "given a root → itself and paths under it match; a longer name beside it does not"
    (is (path-roots/under-a-root? ["/workspace"] "/workspace"))
    (is (path-roots/under-a-root? ["/workspace"] "/workspace/a/b"))
    (is (not (path-roots/under-a-root? ["/workspace"] "/workspace2")))
    (is (not (path-roots/under-a-root? ["/workspace"] "/")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-workdir-under-no-root-launches-nothing
  (testing "given a workdir on, under or above a system directory, relative, with a . or .. segment, beside
            a root, or holding : or , → :capsule-path-refused naming it, and no runtime call"
    (doseq [workdir refused-workdirs]
      (let [[r calls] (acquired {:workdir workdir})]
        (is (= :capsule-path-refused (get-in r [:error :code])) workdir)
        (is (= (messages/t :oci/capsule-path-refused {:path workdir :roots roots}) (get-in r [:error :message]))
            workdir)
        (is (empty? calls) workdir)))))

(deftest ^{:stratum 1} test-a-caller-mount-under-no-root-launches-nothing
  (testing "given a caller mount over a system directory, writable or read-only → refused, and no runtime call"
    (doseq [[label env-config path] refused-mounts]
      (let [[r calls] (acquired (assoc env-config :workdir "/workspace"))]
        (is (= :capsule-path-refused (get-in r [:error :code])) label)
        (is (= path (get-in r [:error :data :path])) label)
        (is (empty? calls) label)))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-path-roots-test))
