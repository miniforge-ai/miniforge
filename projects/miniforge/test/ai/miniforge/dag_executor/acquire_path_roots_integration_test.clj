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
(ns ai.miniforge.dag-executor.acquire-path-roots-integration-test
  "An acquire whose workdir and caller mount paths are under the roots
   goes on to the runtime: `acquire-environment!` on the stand-in runtime
   CLI (`with-fake-runtime`), which runs the whole launch, over 100 ms.
   The refusals are in the component's `oci-cli-path-roots-test`."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :refer [with-fake-runtime]]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-path-under-a-root-goes-on-to-the-runtime
  (testing "given a workdir that is a root or under one, written with repeated or trailing /, no workdir,
            or a mount under /mnt → not refused for its path, and the acquire reaches the runtime"
    (doseq [env-config [{:workdir "/workspace"} {:workdir "/workspace//sub/"} {:workdir "/tmp"} {}
                        {:workdir "/workspace"
                         :mounts  [{:host-path "/workspace" :container-path "/mnt/cache" :read-only? true}]}]]
      (with-fake-runtime :podman []
        (fn [descriptor calls]
          (let [executor (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :descriptor descriptor)
                r        (proto/acquire-environment! executor "abcd1234efgh" env-config)]
            (is (not= :capsule-path-refused (get-in r [:error :code])) (pr-str env-config))
            (is (seq (calls)) (pr-str env-config))))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.acquire-path-roots-integration-test))
