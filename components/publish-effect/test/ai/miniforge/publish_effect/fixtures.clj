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
(ns ai.miniforge.publish-effect.fixtures
  "One pipeline's publish stage, the write it makes, and a directory for each
   test."
  (:require
   [ai.miniforge.publish-effect.interface :as publish-effect]
   [clojure.java.io :as io])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-14T09:00:00Z"))

(def ^{:stratum 0} target "handbook/leave")

(def ^{:stratum 0} payload {:title "Leave" :days 25})

(def ^{:stratum 0} writer
  "Who writes: one stage of one run of one tenant."
  {:tenant-id #uuid "0a9c3f0e-3f0f-4d55-8f6e-0d1f4b0c7a11"
   :run-id    #uuid "b4bd9e4f-57ac-40fb-a724-26f4619a47fe"
   :stage-id  #uuid "5f7a1e36-0b3a-4c6e-9a53-6a1f6b1f2d22"})

(def ^{:stratum 0 :dynamic true :doc "A directory of this test's own."} *dir* nil)

(defn ^{:stratum 0} in-own-directory
  "A fixture that gives each test an empty directory and deletes it. Its path
   has no links, as a grant store needs."
  [test-fn]
  (let [made (Files/createTempDirectory "publish-effect" (into-array FileAttribute []))
        dir  (.toFile (.toRealPath made (into-array LinkOption [])))]
    (try
      (binding [*dir* dir] (test-fn))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} new-directory
  "The path of a directory in the test's own that nothing has used."
  []
  (str (io/file *dir* (str (random-uuid)))))

(defn ^{:stratum 1} write
  "The writer's write of `content` to the target, expecting revision 7."
  ([] (write payload))
  ([content] (write content {}))
  ([content identity]
   (publish-effect/operation (merge writer {:target target :target-revision "7"} identity) content)))

(comment
  (in-own-directory #(prn (new-directory) (write))))
