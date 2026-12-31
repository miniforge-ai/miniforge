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
  "The git helper's runtime qualification check against a stand-in runtime CLI.
   Each call starts a process, so it is a project test."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as rt-descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-fake-runtime
  "Runs (f descriptor calls) against a stand-in CLI for runtime KIND that
   prints INFO for `info`, writes a fake image id to a `build`'s
   `--iidfile`, prints that id for anything else, and logs each call's
   first two arguments. `calls` returns them as strings."
  [kind info f]
  (let [dir    (.toFile (java.nio.file.Files/createTempDirectory
                         "fake-helper-runtime" (make-array java.nio.file.attribute.FileAttribute 0)))
        log    (java.io.File. dir "calls.log")
        script (java.io.File. dir "runtime")]
    (try
      (spit script (str "#!/bin/sh
"
                        "echo \"$1 $2\" >> '" log "'\n"
                        "if [ \"$1\" = build ]; then printf 'sha256:" (apply str (repeat 64 "a")) "' > \"$3\"; exit 0; fi\n"
                        "if [ \"$1\" = info ]; then printf '%s\\n' '" info "'; else echo " (apply str (repeat 64 "a")) "; fi\n"))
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

(deftest ^{:stratum 1} test-a-runtime-not-qualified-for-the-helpers-network-is-refused-naming-the-fact
  (testing "given Podman 5.7.2, Podman 5.8.3 run rootless, or facts it cannot read → refused naming
            the fact, before any network or container is made"
    (doseq [[info fact] [[(podman-facts "5.7.2") :version]
                         [(str/replace-first (podman-facts "5.8.3") "false|" "true|") :rootless]
                         ["garbage" :info]]]
      (with-fake-runtime :podman info
        (fn [d calls]
          (let [r (git-helper/launch! d "c1" "a1" (+ (System/currentTimeMillis) 90000) nil)]
            (is (= :egress/runtime-unqualified (get-in r [:error :code])) info)
            (is (= fact (get-in r [:error :data :fact])) info)
            (is (= ["info --format"] (calls))))))))
  (testing "given Podman 5.8.3 with the qualified facts → past the check to the image's build and its two
            inspections, where the stand-in's image, an id with no sidecar label, is refused as unmarked; no network
            or container"
    (with-fake-runtime :podman (podman-facts "5.8.3")
      (fn [d calls]
        (let [r (git-helper/launch! d "c1" "a1" (+ (System/currentTimeMillis) 90000) nil)]
          (is (= :git-helper/image-unmarked (get-in r [:error :code])))
          (is (= ["info --format" "build --iidfile" "image inspect" "image inspect"] (calls)))))))
  (testing "given Docker, which passes no options for the network → no version is read"
    (with-fake-runtime :docker "unused"
      (fn [d calls]
        (git-helper/launch! d "c1" "a1" (+ (System/currentTimeMillis) 90000) nil)
        (is (not-any? #(str/starts-with? % "info") (calls)))))))
