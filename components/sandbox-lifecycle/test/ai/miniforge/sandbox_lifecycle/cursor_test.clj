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
(ns ai.miniforge.sandbox-lifecycle.cursor-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context
  {:stream fixture/scope :caller "local" :principal (random-uuid) :authorization (apply str (repeat 64 "b"))})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bound-and-canonical
  (let [custody (signing/memory-custody)
        token (cursor/issue custody context 42)]
    (doseq [n [0 1 42 9007199254740991]]
      (is (= n (cursor/verify custody context (cursor/issue custody context n)))))
    (doseq [bad [-1 1.0 nil 9007199254740992]]
      (is (nil? (cursor/issue custody context bad))))
    (is (string? token))
    (is (nil? (cursor/verify (signing/memory-custody) context token)))
    (doseq [bad [nil "" [] 42 (str token "=") (str token "/") (str "X" (subs token 1))
                 (subs token 1) (apply str (repeat 10000 "a"))]]
      (is (nil? (cursor/verify custody context bad))))
    (doseq [other [(assoc context :caller "other") (assoc context :principal (random-uuid))
                   (assoc context :authorization (apply str (repeat 64 "c")))
                   (assoc-in context [:stream "tenantId"] (str (random-uuid)))
                   (assoc-in context [:stream "operationId"] (str (random-uuid)))
                   (assoc-in context [:stream "version"] "1.1")]]
      (is (nil? (cursor/verify custody other token))))
    (doseq [bad [nil {} (dissoc context :principal) (dissoc context :authorization)
                 (assoc context :caller "") (update context :stream dissoc "tenantId")
                 (assoc-in context [:stream "version"] "1.1")]]
      (is (nil? (cursor/issue custody bad 42))))))
