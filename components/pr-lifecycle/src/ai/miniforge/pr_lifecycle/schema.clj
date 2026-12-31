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
(ns ai.miniforge.pr-lifecycle.schema
  "Shapes of the data the PR monitor reads from GitHub and saves on disk:
   open PRs, their comments, and the per-repository comment watermarks.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} WatermarkEntry
  [:map
   [:last-seen-at :string]
   [:advanced-at :string]])

(def ^{:stratum 0} PrInfo
  [:map
   [:pr/number int?]
   [:pr/url :string]
   [:pr/title :string]
   [:pr/branch :string]
   [:pr/sha :string]
   [:pr/updated-at :string]
   ;; GitHub's isCrossRepository as gh gave it, nil when it gave none.
   [:pr/cross-repository? [:maybe :boolean]]])

(def ^{:stratum 0} PrComment
  [:map
   [:comment/id int?]
   [:comment/body {:optional true} [:maybe :string]]
   [:comment/author {:optional true} [:maybe :string]]
   [:comment/author-association {:optional true} [:maybe :string]]
   [:comment/created-at :string]
   [:comment/type keyword?]
   [:comment/path {:optional true} [:maybe :string]]
   [:comment/line {:optional true} [:maybe int?]]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} PrWatermarks
  "PR number → watermark; also what a repo's watermarks.edn holds."
  [:map-of int? WatermarkEntry])

(def ^{:stratum 1} Watermarks
  "The watermarks of one repository, with the slug they are saved under."
  [:map [:repo-slug [:maybe :string]] [:prs [:map-of int? WatermarkEntry]]])
