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
(ns catalog-policy
  "Validate host settings before creating a worker, mounting anything or starting the parser."
  (:require [ai.miniforge.bb-config.interface :as config]
            [malli.core :as m]
            [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource
  "The host reads only the checked-out policy, never a copy written by a worker."
  "tasks/resources/config/catalog-isolation.edn")

(defn ^{:stratum 0} require!
  "Fail a host or worker preparation step without exposing its inputs."
  [ok stage]
  (when-not ok
    (throw (ex-info (msg/t :catalog/isolation-failed {:stage stage}) {:stage stage}))))

(def ^{:stratum 0} ContainerPath
  "Absolute container paths without traversal or bind-option delimiters."
  [:re #"^/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)?\z"])

(def ^{:stratum 0} SearchTool
  "Only the static Linux binary from the upstream release archive is eligible."
  [:map {:closed true}
   [:url [:re #"^https://github\.com/BurntSushi/ripgrep/releases/download/([0-9]+(?:\.[0-9]+){2})/ripgrep-\1-x86_64-unknown-linux-musl\.tar\.gz\z"]]
   [:member [:re #"^ripgrep-[0-9]+(?:\.[0-9]+){2}-x86_64-unknown-linux-musl/rg\z"]]
   [:sha256 [:re #"^[a-f0-9]{64}\z"]]
   [:max-bytes pos-int?]])

(def ^{:stratum 0} Inspector
  "The offline tool must have explicit, positive limits."
  [:map {:closed true}
   [:pids pos-int?]
   [:memory-mib pos-int?]
   [:cpus pos-int?]
   [:scratch-mib pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Policy
  "Keep image selection digest-only. The policy cannot introduce host paths or arbitrary run flags."
  [:map {:closed true}
   [:catalog/image [:re #"^docker\.io/library/node@sha256:[a-f0-9]{64}\z"]]
   [:catalog/artifact-limit-bytes pos-int?]
   [:catalog/signing-lifetime-seconds pos-int?]
   [:catalog/startup-attempts pos-int?]
   [:catalog/poll-interval-ms pos-int?]
   [:catalog/inspector Inspector]
   [:catalog/workspace [:re #"^[a-z0-9-]+\z"]]
   [:catalog/job ContainerPath]
   [:catalog/tool ContainerPath]
   [:catalog/socket [:and ContainerPath [:re #"^/[^/]+/.+\z"]]]
   [:catalog/binaries ContainerPath]
   [:catalog/jdk ContainerPath]
   [:catalog/trust-store ContainerPath]
   [:catalog/root-account [:tuple [:= "root"] [:= "!"] [:= "0"] [:= "0"] [:re #"^[a-z]+\z"] ContainerPath ContainerPath]]
   [:catalog/worker-shell ContainerPath]
   [:catalog/worker-path [:vector {:min 1} ContainerPath]]
   [:catalog/ripgrep SearchTool]
   [:catalog/worker-env [:map {:closed true} ["MINIFORGE_LLM_BACKEND" :string]
                         ["LC_ALL" [:re #"^[a-zA-Z_]+\.UTF-8\z"]]]]
   [:catalog/prepare [:vector {:min 1} [:re #"^[a-z-]+:[a-z-]+\z"]]]
   [:catalog/worker [:re #"^catalog:[a-z-]+\z"]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-policy
  "Return the checked policy or stop the task with the first offending key."
  [path]
  (let [settings (config/load path)
        problem (first (:errors (m/explain Policy settings)))]
    (when problem
      (let [key (pr-str (:in problem))]
        (throw (ex-info (msg/t :catalog/invalid-isolation-setting {:key key}) {:key key}))))
    settings))
