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
(ns ai.miniforge.agent.planner.budget
  "Fits the planner's user prompt into the model's context window,
   shedding inlined file bodies to a manifest when needed."
  (:require
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.planner.prompt :as planner-prompt]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assemble-with-shed
  "One budget pass: `shed-fn` renders the shed-path file list and
   `shed-count` is how many bodies it drops."
  [spec-text existing-files effective-system model reserve shed-fn shed-count]
  (context-budget/assemble-within-budget
   {:effective-system    effective-system
    :model               model
    :reserve             reserve
    :max-inline-fraction (get @planner-prompt/planner-prompt-data
                              :prompt/max-inline-window-fraction 1.0)
    :build-full          (partial planner-prompt/build-user-prompt spec-text existing-files)
    :build-shed          (partial planner-prompt/build-user-prompt spec-text existing-files shed-fn)
    :shed-count          shed-count}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} assemble-within-budget
  "Assemble the planner user-prompt within the model's context window
   (N12 §5). If the prompt reaches the configured inline cap or overflows
   the window, shed the eagerly-inlined file bodies down to a manifest
   (paths only), except `:keep-inline?` bodies (the codex pin), which drop
   only if they alone still overflow the window. Shed bodies stay reachable
   via the context MCP cache (seeded separately in invoke-planner-session),
   so the agent keeps a query
   surface, and the section's already-satisfied evidence-bundle instructions
   are preserved. Returns
   {:user-prompt :shed? :over-after-shed? :window :reserve :effective-window
    :reserve-clamped? :inline-cap :est-full :est-final :file-count};
   :over-after-shed? marks an irreducible WINDOW overflow, not merely an
   inline-cap crossing.

   `reserve` is headroom kept below the real window: the estimate covers
   only miniforge's assembled prompt, while the agent CLI adds its own
   unmeasured baseline (system prompt, tools, host plugins/skills) on top.
   The shed/bail fire against `effective-window = window - reserve`. The
   reserve is clamped to at most half the window so a reserve >= window
   (misconfig, or a tiny-window model) can't zero the effective window and
   make every prompt look over-budget; `:reserve-clamped?` flags that.

   Thin role wrapper over `context-budget/assemble-within-budget`: supplies
   the planner's full/shed prompt builders, its sheddable-unit count
   (the eagerly-inlined existing files), and the planner's inline cap
   (`:prompt/max-inline-window-fraction`) — bodies shed to a manifest well
   before window fit, so a barely-fitting prompt can't stall a turn past
   the phase timeout."
  [spec-text existing-files effective-system model reserve]
  (let [assemble (partial assemble-with-shed
                         spec-text existing-files effective-system model reserve)
        total    (count existing-files)
        kept     (count (filter :keep-inline? existing-files))
        r        (assemble planner-prompt/format-existing-files-shed (- total kept))]
    ;; A pin too big on its own must not fail a plan the plain manifest fits.
    (if (and (pos? kept) (:over-after-shed? r))
      (assemble planner-prompt/format-existing-files-manifest total)
      (assoc r :file-count total))))
