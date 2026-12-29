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
(ns ai.miniforge.dag-executor.capsule-default-mounts-integration-test
  "On a real Podman, a task capsule started by `create-container`: what
   is mounted at /run/secrets, the path Podman's mounts.conf default line
   names. It runs only where Podman answers and the default task image is
   local, never builds or pulls it, bounds the capsule's start, and
   removes the capsule it starts."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as acquisition]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} runtime-timeout-ms
  "The bound on each runtime command this test runs, the capsule's start included."
  60000)

(def ^{:stratum 0} capsule-life-ms
  "The capsule's own time limit, so one this test could not remove ends by itself."
  600000)

(defn- ^{:stratum 0} mount-at
  "{:options :fstype} of the topmost mount at POINT in a /proc/self/mountinfo
   text, or nil. A line is `id parent dev root point options ... - fstype ...`."
  [mountinfo point]
  (last (for [line (str/split-lines (str mountinfo))
              :let [[before after] (str/split (str/trim line) #" - " 2)
                    fields (str/split (str before) #" ")]
              :when (= point (get fields 4))]
          {:options (set (str/split (str (get fields 5)) #","))
           :fstype  (first (str/split (str after) #" "))})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-podman-capsule-has-an-empty-read-only-tmpfs-at-run-secrets
  (when (zero? (:exit (runtime "image" "exists" (images/default-image))))
    (let [capsule (str "mf-capsule-it-" (subs (str (random-uuid)) 0 8))
          remove! (fn [] (runtime "rm" "-f" "--ignore" capsule))
          ;; `create-container` runs `run` with no deadline of its own, so the
          ;; start is bounded here, and a capsule that starts after the bound
          ;; is removed.
          created (acquisition/with-acquisition-timeout
                    runtime-timeout-ms
                    #(container/create-container
                      podman capsule (images/default-image) "/workspace" nil nil nil
                      :execution-plan {:trust-level     :untrusted
                                       :network-profile :none
                                       :env             {}
                                       :mounts          []
                                       :time-limit-ms   capsule-life-ms
                                       :command         (launch/keep-alive-command capsule-life-ms)})
                    (fn [_] (remove!)))
          exec    (fn [& argv] (apply runtime "exec" capsule argv))]
      (try
        (is (result/ok? created) (pr-str (:error created)))
        (when (result/ok? created)
          (testing "given a running capsule → /run/secrets is a read-only tmpfs with nothing in it, so no
                    mounts.conf line puts a path of the host's there"
            (let [mount   (mount-at (:out (exec "cat" "/proc/self/mountinfo")) "/run/secrets")
                  listing (exec "ls" "-A" "/run/secrets")]
              (is (= "tmpfs" (:fstype mount)) (pr-str mount))
              (is (contains? (:options mount) "ro") (pr-str mount))
              (is (= [0 ""] [(:exit listing) (str/trim (str (:out listing)))]) (pr-str listing)))))
        (finally
          (is (zero? (:exit (remove!))) "the capsule this test started is removed"))))))
