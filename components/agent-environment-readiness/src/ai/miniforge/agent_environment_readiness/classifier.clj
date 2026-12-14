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
(ns ai.miniforge.agent-environment-readiness.classifier
  "Turns evidence into a verdict. Ready needs admission to refuse nothing,
   every image built for its node, every Job succeeded, every Service to
   have a ready endpoint, every workload ready, and every declared check to
   pass. The requester's command exiting 0 never makes an environment ready;
   exiting nonzero fails it."
  (:require
   [ai.miniforge.agent-environment-readiness.reasons :as reasons]
   [ai.miniforge.agent-environment-readiness.schema :as schema]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} step
  "A step applied when `reason` is nil, else failed for `reason` with `causes`."
  [step-name reason causes]
  (if reason
    {:step/name step-name :step/outcome :outcome/failed :step/reason reason :step/causes (set causes)}
    {:step/name step-name :step/outcome :outcome/applied}))

(defn- ^{:stratum 0} passed?
  [check result]
  (case (:check/kind check)
    :check/http (= (:check/expect-status check) (:result/status result))
    :check/tcp (true? (:result/connected? result))
    (= (:check/expect-exit-code check) (:result/exit-code result))))

(defn- ^{:stratum 0} foreign-images
  "The images in a pod not built for its node's architecture."
  [{arch :pod/node-architecture images :pod/images}]
  (when arch (remove #(contains? (:image/architectures %) arch) images)))

(defn- ^{:stratum 0} job-subject
  "A Job's subject, such as `job.migrate`. No workload has the kind `job`, so it is never a workload's subject."
  [{job :job/name}]
  (str "job." job))

(defn- ^{:stratum 0} workload-subject
  "A workload's kind and name, such as `deployment.api`. A kind has no dot, so each pair gives its own subject."
  [{kind :workload/kind workload :workload/name}]
  (str kind "." workload))

(defn- ^{:stratum 0} endpoints
  [{uid :observed/environment-uid ns-name :observed/namespace domain :observed/cluster-domain
    services :observed/services}]
  (vec (for [{service :service/name ports :service/ports} services, port (sort ports)]
         {:endpoint/service service :endpoint/dns (str/join "." [service ns-name schema/service-dns-label domain])
          :endpoint/port port :environment/uid uid})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} admission-step
  [refusals]
  (step :step/admission (when (seq refusals) :reason/policy-refused) refusals))

(defn- ^{:stratum 1} architecture-step
  "A mismatch for `subject` when an image's architectures in `pods` leave
   out its node's, or a container reported an architecture error. The
   causes are the images' digests and each such container as
   `pod/container source`."
  [subject pods]
  (let [errors (for [{pod-name :pod/name :as pod} pods {:error/keys [container source]} (:pod/architecture-errors pod)]
                 (str pod-name "/" container " " (name source)))
        causes (concat (map :image/digest (mapcat foreign-images pods)) errors)]
    (step (keyword "architecture" subject) (when (seq causes) :reason/image-architecture-mismatch)
          causes)))

(defn- ^{:stratum 1} service-step
  [{service :service/name ready :service/ready-endpoints}]
  (step (keyword "service-endpoints" service) (when (empty? ready) :reason/service-without-endpoints) []))

(defn- ^{:stratum 1} workload-step
  "An unready workload's causes are its own, then its pods' waiting and terminated reasons."
  [{:workload/keys [desired ready pods causes] :as workload}]
  (step (keyword "workload-ready" (workload-subject workload)) (when (< ready desired) :reason/dependency-unready)
        (concat causes (mapcat #(concat (:pod/waiting-reasons %) (:pod/terminated-reasons %)) pods))))

(defn- ^{:stratum 1} job-step
  "A running Job leaves the environment waiting on it; a failed one fails it."
  [{job :job/name status :job/status}]
  (step (keyword "job-succeeded" job)
        ({:job/running :reason/dependency-unready :job/failed :reason/job-failed} status)
        []))

(defn- ^{:stratum 1} check-step
  "A declared check with no result did not finish before the environment's timeout."
  [results {check :check/name :as declared}]
  (let [result (get results check)]
    (step (keyword "check-passed" (name check))
          (cond (nil? result) :reason/readiness-timeout
                (not (passed? declared result)) :reason/check-failed)
          [])))

(defn- ^{:stratum 1} command-step
  [exit-code]
  (step :step/command (when-not (contains? #{nil 0} exit-code) :reason/command-failed) [(str exit-code)]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} classify
  "The verdict for valid `evidence` against a valid `declaration`."
  [declaration {:evidence/keys [observed results command-exit-code]}]
  (let [by-check (into {} (map (juxt :result/check identity)) results)
        workloads (:observed/workloads observed)
        jobs (:observed/jobs observed)
        seen (vec (concat [(admission-step (:observed/refusals observed))]
                          (map #(architecture-step (workload-subject %) (:workload/pods %)) workloads)
                          (map #(architecture-step (job-subject %) (get % :job/pods [])) jobs)
                          (map service-step (:observed/services observed))
                          (map workload-step workloads)
                          (map job-step jobs)
                          (map #(check-step by-check %) (:declaration/checks declaration))
                          [(command-step command-exit-code)]))
        failed (keep :step/reason seen)
        reason (reasons/decisive failed)]
    {:readiness/ready? (empty? failed)
     :readiness/reason reason
     :readiness/exit-code (if reason (reasons/exit-code reason) 0)
     :readiness/steps seen
     :readiness/endpoints (if (empty? failed) (endpoints observed) [])}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (command-step 1)
  :rcf)
