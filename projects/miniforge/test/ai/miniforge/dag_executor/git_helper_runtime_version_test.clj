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
(ns ai.miniforge.dag-executor.git-helper-runtime-version-test
  "The git helper's runtime version check against a stand-in runtime CLI.
   Each call starts a process, so it is a project test."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as rt-descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-fake-runtime
  "Runs (f descriptor calls) against a stand-in CLI for runtime KIND that
   prints INFO for `info` and a fake id for anything else, and logs each
   call's first two arguments. `calls` returns them as strings."
  [kind info f]
  (let [dir    (.toFile (java.nio.file.Files/createTempDirectory
                         "fake-helper-runtime" (make-array java.nio.file.attribute.FileAttribute 0)))
        log    (java.io.File. dir "calls.log")
        script (java.io.File. dir "runtime")]
    (try
      (spit script (str "#!/bin/sh
"
                        "echo \"$1 $2\" >> '" log "'\n"
                        "if [ \"$1\" = info ]; then printf '%s\\n' '" info "'; else echo abc123; fi\n"))
      (.setExecutable script true)
      (f (rt-descriptor/make-descriptor {:runtime-kind kind :executable (str script)})
         #(if (.exists log) (str/split-lines (slurp log)) []))
      (finally
        (run! #(.delete ^java.io.File %) (reverse (file-seq dir)))))))

(defn- ^{:stratum 0} podman-facts
  "Podman `info` output for the qualification fields, at VERSION."
  [version]
  (str "false|netavark|netavark 1.17.2|fedora|coreos|44|7.0.9-205.fc44.aarch64|" version))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-runtime-too-old-for-the-helpers-network-is-refused-naming-its-version
  (testing "given Podman 5.7.2, or facts it cannot read → refused before any network or container is made"
    (doseq [[info shown] [[(podman-facts "5.7.2") "5.7.2"] ["garbage" "unreadable"]]]
      (with-fake-runtime :podman info
        (fn [d calls]
          (let [r (git-helper/launch! d "c1" "a1" 90000 nil)]
            (is (= :git-helper/runtime-too-old (get-in r [:error :code])))
            (is (str/includes? (get-in r [:error :message]) shown))
            (is (str/includes? (get-in r [:error :message]) "5.8.3"))
            (is (= ["info --format"] (calls))))))))
  (testing "given Podman 5.8.3 → past the version check, to the image"
    (with-fake-runtime :podman (podman-facts "5.8.3")
      (fn [d calls]
        (let [r (git-helper/launch! d "c1" "a1" 90000 nil)]
          (is (not= :git-helper/runtime-too-old (get-in r [:error :code])))
          (is (= "info --format" (first (calls))))
          (is (not-any? #{"network create" "run -d"} (calls)))))))
  (testing "given Docker, which passes no options for the network → no version is read"
    (with-fake-runtime :docker "unused"
      (fn [d calls]
        (git-helper/launch! d "c1" "a1" 90000 nil)
        (is (not-any? #(str/starts-with? % "info") (calls)))))))
