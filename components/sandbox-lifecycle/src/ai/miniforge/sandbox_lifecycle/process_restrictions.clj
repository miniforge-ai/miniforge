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
(ns ai.miniforge.sandbox-lifecycle.process-restrictions
  "Check the initial local orders process restrictions on an already matched inventory.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} nobody 65534)

(defn- ^{:stratum 0} dropped? [caps]
  (and (map? caps)
       (every? #{"bounding" "effective" "permitted" "inheritable" "ambient"} (keys caps))
       (every? #(and (vector? %) (empty? %)) (vals caps))))

(defn- ^{:stratum 0} container? [box]
  (= {"allowPrivilegeEscalation" false "readOnlyRootFilesystem" true "capabilities" {"drop" ["ALL"]}}
     (get box "securityContext")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runtime? [entry]
  (let [spec (get-in entry ["info" "runtimeSpec"])
        process (get spec "process")
        user (get process "user")
        groups (get user "additionalGids" [])]
    (and (true? (get-in spec ["root" "readonly"]))
         (true? (get process "noNewPrivileges"))
         (= nobody (get user "uid") (get user "gid"))
         (vector? groups) (every? #(= nobody %) groups)
         (dropped? (get process "capabilities")))))

(defn- ^{:stratum 1} pod? [spec]
  (and (false? (get spec "automountServiceAccountToken"))
       (false? (get spec "enableServiceLinks"))
       (every? #(false? (get spec % false)) ["hostNetwork" "hostIPC" "hostPID" "shareProcessNamespace"])
       (= {"runAsNonRoot" true "runAsUser" nobody "runAsGroup" nobody "fsGroup" nobody
           "seccompProfile" {"type" "RuntimeDefault"}}
          (get spec "securityContext"))
       (every? container? (get spec "containers"))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} restricted? [{:keys [namespace pod runtime]}]
  (let [labels (get-in namespace ["metadata" "labels"])]
    (and (= "restricted" (get labels "pod-security.kubernetes.io/enforce"))
         (= "latest" (get labels "pod-security.kubernetes.io/enforce-version"))
         (pod? (get pod "spec"))
         (every? runtime? runtime))))

(comment (dropped? {"permitted" []}))
