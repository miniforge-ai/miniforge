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
(ns ai.miniforge.agent-environment-readiness.declaration
  "The readiness checks an environment's requester declares, as data. A
   check names a Service in the environment's namespace and a port, or runs
   a command, or runs a digest-pinned check image; it never names a host or
   a host port. Naming a Service does not confine where traffic goes; that
   is runtime policy's job."
  (:require
   [ai.miniforge.agent-environment-readiness.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} contract-version "The contract every declaration names." "agent-environment-readiness/v1")

(defn- ^{:stratum 0} check-map
  "A closed check of `kind`: a name, a timeout, and `entries`."
  [kind & entries]
  (into [:map {:closed true} [:check/name simple-keyword?] [:check/kind [:= kind]] [:check/timeout-seconds pos-int?]]
        entries))

(defn- ^{:stratum 0} distinct-names? [checks] (= (count checks) (count (set (map :check/name checks)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Check
  "One readiness check. HTTP passes on the expected status, TCP when it
   connects, a command or check image when it exits 0. A Service name
   resolves only in the environment's own namespace."
  [:multi {:dispatch :check/kind}
   [:check/http (check-map :check/http [:check/service schema/DnsLabel] [:check/port schema/Port]
                           [:check/path schema/HttpPath] [:check/expect-status schema/HttpStatus])]
   [:check/tcp (check-map :check/tcp [:check/service schema/DnsLabel] [:check/port schema/Port])]
   [:check/command (check-map :check/command [:check/argv schema/Argv] [:check/expect-exit-code [:= 0]])]
   [:check/image (check-map :check/image [:check/image schema/PinnedImage] [:check/argv schema/Argv]
                            [:check/expect-exit-code [:= 0]])]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Declaration
  "What ready means for one environment: every check passes before the timeout."
  [:map {:closed true}
   [:declaration/contract [:= contract-version]]
   [:declaration/timeout-seconds pos-int?]
   [:declaration/checks [:and [:vector {:min 1} Check] [:fn distinct-names?]]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])
  (m/explain Check {:check/name :api :check/kind :check/tcp :check/service "api" :check/port 3000})
  :rcf)
