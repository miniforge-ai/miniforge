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
(ns ai.miniforge.pr-lifecycle.git-object-test
  "Git object bytes read and written with no git: a `git cat-file --batch`
   record, and an object's bytes, id and loose file."
  (:require
   [ai.miniforge.pr-lifecycle.git-object :as git-object :refer [blob-type-name]]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.charset StandardCharsets)
   (java.util.zip InflaterInputStream)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} batch-record-takes-one-whole-record-test
  (testing "a record of the size it states that ends in a newline: its type and content; anything else: nil"
    (let [record #(git-object/batch-record (.getBytes ^String % StandardCharsets/UTF_8))
          {:keys [type content]} (record "x blob 2\nab\n")]
      (is (= [blob-type-name "ab"] [type (String. ^bytes content StandardCharsets/UTF_8)]))
      (doseq [out ["x missing\n" "x blob 2\nabc\n" "x blob 2\nabc" "x blob 2\nab" "x blob -1\n" "x blob two\nab\n"]]
        (is (nil? (record out)) out)))))

(deftest ^{:stratum 0} loose-object-holds-the-bytes-git-hashes-test
  (testing "an object's bytes are its header and content, its id is their hash, and its loose file inflates to them"
    (let [content (.getBytes "ab" StandardCharsets/UTF_8)
          text    #(String. ^bytes % StandardCharsets/UTF_8)
          file    (git-object/loose-object blob-type-name content)]
      (is (= "blob 2\u0000ab" (text (git-object/object-bytes blob-type-name content))))
      (is (= "9ae9e86b7bd6cb1472d9373702d8249973da0832" (git-object/object-id "SHA-1" blob-type-name content))
          "what git hash-object gives")
      (is (= "blob 2\u0000ab" (text (with-open [in (InflaterInputStream. (ByteArrayInputStream. file))]
                                         (.readAllBytes in))))))))
