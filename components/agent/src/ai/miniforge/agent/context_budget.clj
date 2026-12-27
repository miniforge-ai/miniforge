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
(ns ai.miniforge.agent.context-budget
  "Shared N12 §5 context-window budgeting for agent prompt assembly.

   A role assembles its user-prompt with eagerly-inlined bodies — the
   planner's in-scope files, the reviewer's artifact-under-review. When
   that prompt would overflow the model's context window, the inlined
   bodies are shed to a manifest (paths + size): the bodies stay reachable
   via the MCP context cache (`context_read`, which reads through to the
   worktree/source-root on a miss), so the agent keeps a query surface,
   and only if the shed form still overflows do we mark an irreducible
   overflow so the caller can bail pre-flight rather than pay for a request
   the model will reject.

   This namespace holds the role-agnostic ladder. Each role supplies its
   full/shed prompt builders and its sheddable-unit count via
   `assemble-within-budget`; the planner and reviewer each wrap it with a
   role-specific signature (and tests) over this core. The roles also share
   the shed path's manifest (`format-manifest`), the `:agent/prompt-size`
   event (`emit-prompt-size!`), and the window settings their prompt EDN
   carries, checked against `WindowConfig` (`window-config`)."
  (:require
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-reserve-tokens
  "Headroom kept below a model's context window when a role's prompt EDN
   leaves :prompt/context-window-reserve-tokens out. The planner and
   reviewer EDN both ship 50,000."
  50000)

(def ^{:stratum 0} default-max-inline-fraction
  "Inline cap, as a fraction of the effective window, when a role's prompt
   EDN leaves :prompt/max-inline-window-fraction out: 1.0 sheds only on
   window overflow."
  1.0)

(def ^{:stratum 0} manifest-header
  "The line above a shed prompt's file list. It is prompt text for the
   model, so it stays out of the message catalog, which holds UI and log
   text, as the roles' other prompt text does."
  "_File bodies omitted to fit the context window — fetch any on demand with `context_read`:_")

(def ^{:stratum 0} WindowConfig
  "The window settings a role's prompt EDN may carry: a reserve of zero or
   more tokens, and an inline cap between 0 and 1 of the effective window."
  [:map
   [:prompt/context-window-reserve-tokens {:optional true} [:int {:min 0}]]
   [:prompt/max-inline-window-fraction {:optional true}
    [:and number? [:>= 0] [:<= 1]]]])

(defn ^{:stratum 0} emit-prompt-size!
  "Publish an :agent/prompt-size event recording `agent-id`'s pre-flight
   `budget` (N12 §3), so the estimate against the window can be queried
   from the event log; the logger is not shown in headless runs. A no-op
   without an event stream or a workflow id in `context`."
  [context agent-id budget]
  (when-let [stream (or (:event-stream context) (:execution/event-stream context))]
    (when-let [wf-id (or (:execution/id context) (:workflow/id context))]
      (try
        (es/publish!
         stream
         (-> (es/create-envelope stream :agent/prompt-size wf-id
                                 (msg/t (if (:shed? budget)
                                          :context-budget/prompt-size-shed
                                          :context-budget/prompt-size)
                                        {:role (name agent-id)
                                         :estimated (:est-full budget)
                                         :window (:window budget)}))
             (assoc :agent/id agent-id
                    :prompt/estimated-input-tokens (:est-full budget)
                    :prompt/context-window (:window budget)
                    :prompt/reserve (:reserve budget)
                    :prompt/reserve-clamped? (:reserve-clamped? budget)
                    :prompt/effective-window (:effective-window budget)
                    :prompt/inline-cap (:inline-cap budget)
                    :prompt/shed? (:shed? budget)
                    :prompt/estimated-after-shed (:est-final budget)
                    :prompt/file-count (:file-count budget))))
        (catch Exception _ nil)))))

(defn ^{:stratum 0} assemble-within-budget
  "Assemble a user-prompt within `model`'s context window (N12 §5).

   Options map:
   - `:effective-system` — the system prompt as it will be sent (including
     any standards addendum). Counted toward the estimate; never trimmed
     here — shedding the inlined bodies is preferred, and an irreducible
     overflow bails rather than silently dropping system content.
   - `:model` — backend model-id string. A nil/uncatalogued window means
     the budget is unknown, so nothing is ever shed (files stay inlined).
   - `:reserve` — headroom kept below the real window for the agent CLI's
     own unmeasured baseline (its system prompt, tool schemas, host
     plugins/skills). The shed/bail decision fires against
     `effective-window = window - reserve`. Clamped to at most half the
     window so a misconfigured reserve >= window can't zero the effective
     window and make every prompt look over-budget; `:reserve-clamped?`
     flags that.
   - `:build-full` — 0-arg fn returning the user-prompt with bodies inlined.
   - `:build-shed` — 0-arg fn returning the user-prompt with bodies shed to
     a manifest. Only called when the full prompt is over budget and there
     is something to shed.
   - `:shed-count` — number of sheddable units (e.g. inlined file bodies).
     Zero means nothing to shed, so an over-budget prompt is irreducibly
     over.
   - `:max-inline-fraction` — ceiling on the eagerly-inlined form as a
     fraction of the effective window (default 1.0 = shed only on window
     overflow). Window-FIT alone is a trap: the 2026-07-21 dogfood sent a
     planner prompt at 99.2% of the effective window — it fit, and the turn
     could not complete inside the phase timeout. Roles that inline large
     bodies should cap well below 1.0; the shed keeps the bodies reachable
     via `context_read`, so shedding early costs a fetch, not information.

   Returns {:user-prompt :shed? :over-after-shed? :window :reserve
            :effective-window :reserve-clamped? :inline-cap :est-full
            :est-final :file-count}; `:over-after-shed?` marks an
   irreducible overflow of the WINDOW (not of the inline cap). A manifest
   can outweigh tiny bodies: when the shed prompt is past the window but
   the full one fits it, the full prompt goes, unshed and not over."
  [{:keys [effective-system model reserve build-full build-shed shed-count
           max-inline-fraction]
    :or   {max-inline-fraction 1.0}}]
  (let [window      (llm/context-window-for-model-id model)
        ;; A misconfigured reserve (nil, non-numeric, NaN/Inf, negative) is
        ;; treated as 0 — never crash prompt assembly, and never let a
        ;; negative value INFLATE the effective window above the real one
        ;; (which would wave genuinely overflowing prompts through).
        ;; Extreme-but-numeric values (BigInt > Long/MAX) saturate at a
        ;; ceiling far above any window instead of throwing on the cast;
        ;; the window/2 clamp below governs the actual effect either way.
        sane-reserve (if (and (number? reserve)
                              (Double/isFinite (double reserve))
                              (not (neg? (double reserve))))
                       (long (min (double reserve) 1e15))
                       0)
        eff-reserve (when window (min sane-reserve (quot window 2)))
        clamped?    (boolean (and window (> sane-reserve eff-reserve)))
        effective   (when window (- window eff-reserve))
        inline-fraction (if (and (number? max-inline-fraction)
                                 (Double/isFinite (double max-inline-fraction)))
                          (-> (double max-inline-fraction) (max 0.0) (min 1.0))
                          1.0)
        inline-cap  (when effective (long (* effective inline-fraction)))
        est         (fn [user] (:estimated-input-tokens
                                (llm/prompt-size-telemetry effective-system user)))
        full        (build-full)
        est-full    (est full)
        base        {:window window :reserve sane-reserve :effective-window effective
                     :reserve-clamped? clamped? :inline-cap inline-cap
                     :est-full est-full :file-count shed-count}]
    (cond
      (or (nil? effective) (< est-full inline-cap))
      (merge base {:user-prompt full :shed? false :over-after-shed? false :est-final est-full})

      (zero? shed-count)                 ; nothing to shed — over only if past the window
      (merge base {:user-prompt full :shed? false
                   :over-after-shed? (>= est-full effective) :est-final est-full})

      :else
      (let [shed     (build-shed)
            est-shed (est shed)]
        (if (and (>= est-shed effective) (< est-full effective))
          (merge base {:user-prompt full :shed? false :over-after-shed? false :est-final est-full})
          (merge base {:user-prompt shed :shed? true
                       :over-after-shed? (>= est-shed effective) :est-final est-shed}))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} format-manifest
  "The shed path's list of files (N12 §5): one line per file with its path,
   its `:action` when it has one, and its size (`:lines`, else the
   characters of `:content`), under a line telling the agent to fetch
   bodies with `context_read`. Nil when `files` is empty."
  [files]
  (when (seq files)
    (str manifest-header "\n"
         (->> files
              (map (fn [{:keys [path action lines content]}]
                     (str "- " path
                          (when action (str " (" (name action) ")"))
                          (cond lines   (str " (" lines " lines)")
                                content (str " (" (count content) " chars)")
                                :else   ""))))
              (str/join "\n")))))

(defn ^{:stratum 1} window-config
  "The reserve and inline cap a role's `prompt-data` sets, as
   {:reserve :max-inline-fraction}, with `default-reserve-tokens` and
   `default-max-inline-fraction` for keys it leaves out. Throws when a value
   fails `WindowConfig`, so a bad setting stops startup instead of reaching
   a prompt."
  [prompt-data]
  (let [checked (m/coerce WindowConfig prompt-data)]
    {:reserve (get checked :prompt/context-window-reserve-tokens default-reserve-tokens)
     :max-inline-fraction (get checked :prompt/max-inline-window-fraction
                               default-max-inline-fraction)}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (window-config {:prompt/context-window-reserve-tokens 50000
                  :prompt/max-inline-window-fraction 0.5})
  (format-manifest [{:path "src/a.clj" :lines 120} {:path "src/b.clj" :action :modify :content "x"}])
  :leave-this-here)
