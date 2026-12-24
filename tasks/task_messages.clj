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
(ns task-messages
  "Message catalogs for bb tasks (rule 050). A task requires this as `msg`
   and prints `(msg/t :key)` or `(msg/t :key params)`, never a prose
   literal: `t` reads the system locale, for what only a developer sees
   (logs, CI output), and `user-t` the user locale, for what a task writes
   to a product surface, such as a release page."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} catalog-resource
  "Classpath path of the catalog. It sits under tasks/ because that
   directory is already on every task's classpath (bb.edn :paths) and on
   the test JVM's (deps.edn :test), so neither needs another entry."
  "config/bb-tasks/messages/system.edn")

(def ^{:stratum 0} user-catalog-resource
  "Classpath path of the user-locale catalog, beside `catalog-resource`."
  "config/bb-tasks/messages/en-US.edn")

(def ^{:stratum 0} catalog-section
  "Root key of both catalog files."
  :bb-tasks/messages)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} t
  "Look up a bb-task message by key, filling its {placeholder} tokens from
   `params`. A key with no entry renders its bare name and warns once on
   stderr; `task-messages-test` fails on any such key."
  (messages/create-translator catalog-resource catalog-section))

(def ^{:stratum 1} user-t
  "`t` for the user-locale catalog, `user-catalog-resource`."
  (messages/create-translator user-catalog-resource catalog-section))

(comment
  (t :stratum/autofix-failed {:exit 1}))
