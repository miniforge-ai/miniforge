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
(ns ai.miniforge.dag-executor.kubernetes-task-token-test
  (:require [ai.miniforge.dag-executor.kubernetes-pod-fixtures :as pods]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token :as task-token]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} clean
  "A pod spec that draws on no Secret, with the volume, env and envFrom
   shapes the check allows."
  {"automountServiceAccountToken" false
   "volumes" [{"name" "workspace" "emptyDir" {}}
              {"name" "public" "projected" {"sources" [{"configMap" {"name" "public"}}
                                                       {"downwardAPI" {"items" []}}
                                                       {"clusterTrustBundle" {"path" "ca.pem"}}]}}
              {"name" "settings" "configMap" {"name" "public"}}
              {"name" "labels" "downwardAPI" {"items" []}}]
   "initContainers" [{"name" "git-config" "env" [{"name" "HOME" "value" "/home/capsule"}]}]
   "containers" [{"name" "task"
                  "env" [{"name" "A" "value" "1"}
                         {"name" "B" "valueFrom" {"configMapKeyRef" {"name" "public" "key" "b"}}}
                         {"name" "C" "valueFrom" {"fieldRef" {"fieldPath" "metadata.name"}}}]
                  "envFrom" [{"configMapRef" {"name" "public"}}]}]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-spec-that-draws-on-no-secret-passes
  (testing "given emptyDir, configMap, downwardAPI and projected volumes, literal, configMap and field env, configMap envFrom → passes"
    (is (true? (task-token/mount-disabled? clean)))))

(deftest ^{:stratum 1} test-each-way-to-draw-on-a-secret-is-refused
  (doseq [[key items] pods/secret-placements]
    (testing (str "given " (pr-str items) " added to " key " → refused")
      (is (false? (task-token/mount-disabled? (update clean key (fnil into []) items))))))
  (testing "given a projected service-account token → refused"
    (is (false? (task-token/mount-disabled? (update clean "volumes" conj (pods/token-volume)))))))

(deftest ^{:stratum 1} test-a-list-not-in-the-servers-shape-is-refused
  (doseq [[path value] [[["volumes"] nil]
                        [["volumes" 0] "workspace"]
                        [["containers"] {"name" "task"}]
                        [["containers" 0 "env"] {"name" "A" "value" "1"}]
                        [["containers" 0 "env" 0] "A=1"]
                        [["containers" 0 "env" 0 "valueFrom"] "secret"]
                        [["containers" 0 "envFrom"] "public"]
                        [["containers" 0 "envFrom" 0] "public"]
                        [["volumes" 1 "projected"] "public"]
                        [["initContainers" 0] "git-config"]]]
    (testing (str "given " (pr-str value) " at " (pr-str path) " → refused")
      (is (false? (task-token/mount-disabled? (assoc-in clean path value)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.kubernetes-task-token-test)
  :leave-this-here)
