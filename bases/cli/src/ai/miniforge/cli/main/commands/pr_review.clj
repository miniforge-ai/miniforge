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
(ns ai.miniforge.cli.main.commands.pr-review
  "PR Review implementation — N13 §2.2 Standards Reviewer entry point.

   Runs compliance-scanner in PR-scoped read-only mode, classifies
   violations, and emits comment records (the renderer shape from
   `compliance-scanner.comments`).

   By default this namespace only renders to stdout — the operator
   can pipe / inspect / forward the output. When invoked with the
   `--post` flag (URL flow) or `:post? true` programmatically, it
   additionally batch-posts the comments as a single PR review via
   `pr-lifecycle/post-review!` (N13 §2.2 Standards Reviewer end-cap).
   Posting requires a PR number and the PR head SHA (`commit-id`);
   the URL flow derives both automatically.

   This namespace does NOT apply fixes — that remains the Comment
   Response Agent's job per the pr-monitoring-workflow informative
   spec.

   The programmatic entry point is `run-pr-review!`, called from
   `commands.pr`'s `pr-review-cmd`. The table layout and the posted
   summary body live in `pr-review.render` (rule 210: this namespace
   measured 5 layers)."
  (:require
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.pprint :as pprint]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main.commands.pr-review.render :as render]
   [ai.miniforge.cli.main.commands.pr-review.rule-source :as rule-source]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.main.commands.scan.refusals :as refusals]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.util :as util]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private default-standards-path "standards/miniforge")

(defn ^{:stratum 0} no-pack-standards-refusal
  "With no `:pack` in `opts`, the anomaly when the standards path the
   review reads, `:standards` or else the default, holds a link
   (`rule-source/linked-refusal`), is not a directory, or defines no rule
   (`options/standards-dir-refusal`). Nil with a pack. The link check
   comes first: compiling follows links, and two links back to the
   standards directory would stall it. `pr review-monitor` checks this
   before listing any PR: its pass prints each review's refusal and
   moves on, so a pass whose every review was refused would exit 0."
  [{:keys [pack standards] :or {standards default-standards-path}}]
  (when-not pack
    (or (rule-source/linked-refusal standards) (options/standards-dir-refusal standards))))

(defn- ^{:stratum 0} out-refusal
  "The `:invalid-input` anomaly when `out` is not an output format the
   review can emit; nil otherwise."
  [out]
  (when-not (contains? #{:edn :json :table} out)
    (anomaly/anomaly :invalid-input
                     (messages/t :pr/review-unknown-out {:fmt (name out)})
                     {:out out})))

(defn- ^{:stratum 0} pack-info
  "Best-effort pack-info extraction for the rendered comment payload.
   Falls back to {:pack/id <pack-ref-or-default> :pack/version \"0.0.0\"}
   when the pack does not declare an id/version."
  [pack pack-ref]
  (cond
    (and (map? pack)
         (or (:pack/id pack) (:pack/version pack)))
    {:pack/id      (or (:pack/id pack)
                       (when pack-ref (str pack-ref))
                       "miniforge-standards")
     :pack/version (or (:pack/version pack) "0.0.0")}

    pack-ref
    {:pack/id (str pack-ref) :pack/version "0.0.0"}

    :else
    {:pack/id "miniforge-standards" :pack/version "0.0.0"}))

(defn- ^{:stratum 0} print-summary
  "Print a one-line summary of the review, then each file not scanned."
  [{:pr-review/keys [summary files-skipped]}]
  (display/print-info
   (messages/t :pr/review-summary
               {:total        (:total summary)
                :auto-fixable (:auto-fixable summary)
                :needs-review (:needs-review summary)
                :files        (:files-affected summary)
                :rules        (:rules-violated summary)}))
  (refusals/print-skipped! files-skipped))

(defn- ^{:stratum 0} emit-edn
  "Print the comments vector as pretty EDN to stdout."
  [comments]
  (pprint/pprint comments))

(defn- ^{:stratum 0} emit-json
  "Print the comments vector as RFC 8259-compliant JSON via cheshire.
   Keywords are stringified; the internal `(str)` call in the key-fn
   handles the leading colon for deterministic output."
  [comments]
  (println (json/generate-string comments {:key-fn name})))

(defn- ^{:stratum 0} maybe-post-review!
  "When the operator opted in via `--post`, batch-post the rendered
   comments to the PR via `pr-lifecycle.interface/post-review!`.

   Surfaces three operator-facing outcomes:
   - zero violations  → prints the `:pr/review-post-skipped-empty`
                        info line so the operator sees that the post
                        step ran and intentionally did nothing
   - PR number missing → prints `:pr/review-post-pr-required` error
   - missing commit-id → prints `:pr/review-post-commit-id-required` error
   - otherwise        → posts via `post-review!` and prints either
                        `:pr/review-posted` (with comment count + URL)
                        or `:pr/review-post-failed` (typed code + msg).

   Returns nil when the post ran or was skipped as empty. A missing PR
   number or commit-id, or a failed post, is printed and returned as an
   anomaly, so the command exits 1 on a review it could not post."
  [repo-path pr-number commit-id result]
  (let [comments (:pr-review/comments result)
        failure  (fn [category message data]
                   (display/print-error message)
                   (anomaly/anomaly category message data))]
    (cond
      (not (pos? (count comments)))
      (display/print-info (messages/t :pr/review-post-skipped-empty))

      (not (pos-int? pr-number))
      (failure :invalid-input (messages/t :pr/review-post-pr-required) {:pr-number pr-number})

      (or (nil? commit-id) (and (string? commit-id) (str/blank? commit-id)))
      (failure :invalid-input (messages/t :pr/review-post-commit-id-required) {:pr-number pr-number})

      :else
      (let [body (render/review-summary-body result)
            r    (pr-lifecycle/post-review! repo-path pr-number commit-id body comments)]
        (if (dag/ok? r)
          (display/print-info
           (messages/t :pr/review-posted
                       {:count (:comment-count (:data r))
                        :url   (:url (:data r))}))
          (failure :fault
                   (messages/t :pr/review-post-failed
                               {:code    (str (get-in r [:error :code]))
                                :message (get-in r [:error :message])})
                   {:pr-number pr-number :error (get r :error)}))))))

(defn- ^{:stratum 0} emit-table
  "Print a human-readable table of comments."
  [comments]
  (when (seq comments)
    (println)
    (printf render/table-header-fmt "FILE" "LINE" "SEVERITY" "RULE")
    (println (render/separator-row))
    (doseq [c comments]
      (printf render/table-row-fmt
              (:comment/path c)
              (:comment/line c)
              (name (or (get-in c [:comment/payload :violation/severity]) :info))
              (str (get-in c [:comment/payload :violation/rule-id]))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-pr-review!
  "Run a PR-scoped standards review against an existing repo checkout.

   Arguments:
   - repo-path  - string path to a repo/worktree checked out at the PR's
                  head SHA
   - opts       - map with:
       :base-ref   - REQUIRED. Git ref of the PR's base branch
                     (e.g., \"origin/main\"). Passed to compliance-scanner
                     as :since.
       :standards  - path to the standards dir (default
                     \"standards/miniforge\")
       :pack       - pack name or path (optional)
       :rules      - rule selector string or keyword (default :all)
       :out        - :table | :edn | :json (default :table)
       :post?      - when truthy, batch-post the rendered comments to
                     the PR as a single review (event=COMMENT). Requires
                     :pr-number AND :commit-id.
       :pr-number  - integer PR number, required when :post? is truthy.
       :commit-id  - full SHA of the PR's head commit. Required when
                     :post? is truthy. Falls back to
                     `(pr-lifecycle/git-head-sha repo-path)` when
                     omitted, on the assumption the PR is checked out.
       :rules-repo - the checkout whose changes against :base-ref may not
                     touch the rules (default repo-path). The URL flow
                     reviews the PR in a worktree, and its rule paths
                     resolve against the operator's checkout, so it
                     passes that one.

   Side effects:
   - Prints summary + comments to stdout in the requested format.
   - When :post? is set: posts a single review batching all comments
     via `pr-lifecycle.interface/post-review!`.

   Returns the pr-review result map (per scanner/pr-review). When the scan
   refused a rule, scanner/pr-review returns an anomaly instead: each
   refused rule and the failure are printed, nothing is emitted or posted,
   and the anomaly is returned. With `:post?`, a post that cannot run or
   fails returns its anomaly (`maybe-post-review!`) in place of the result.

   The pack and the `:standards` path are checked here, against the tree
   as it is now: by path, the PR's checkout can change either. A pack
   that cannot be found or read, is not a
   pack or does not parse, a named path that is not a directory, or an
   `:out` format it cannot emit, is printed and returned as its anomaly,
   and nothing is scanned or posted. With no `:pack`, the same is done when
   the standards path, the default included, is not a directory or defines
   no rule (`no-pack-standards-refusal`): a review that ran no rule
   would otherwise report no findings as a pass. The review is refused,
   too, when its rule source lies in `:rules-repo` and that checkout
   changes it against `base-ref`, or holds a link
   (`rule-source/pr-rules-refusal`): those rules may be the PR's own.
   For a named pack, both the path as given
   and the file `resolve-pack` reads (`options/pack-source`) are checked:
   a PR that deletes a file named for a bundled pack makes `resolve-pack`
   read the bundled one. With no pack, the standards path is checked.
   That check runs before the pack is read or the standards compiled: a
   PR can link the pack to `/dev/zero`, which a read would never finish."
  [repo-path
   {:keys [base-ref standards pack rules out post? pr-number commit-id rules-repo]
    :or   {rules-repo repo-path
           standards default-standards-path
           rules     :all
           out       :table}
    :as   opts}]
  (let [sources  (if pack (distinct [(str pack) (options/pack-source pack)]) [standards])
        early    (or (options/standards-refusal opts)
                     (some #(rule-source/pr-rules-refusal rules-repo base-ref %) sources))
        pack-map (when (and pack (not early)) (options/resolve-pack pack))
        refusal  (or early
                     (when (anomaly/anomaly? pack-map) pack-map)
                     (out-refusal out)
                     (no-pack-standards-refusal opts))]
    (if refusal
      (do (display/print-error (options/refusal-message refusal))
          refusal)
      (let [rules-kw (cond
                       (keyword? rules) rules
                       (string? rules)  (keyword rules)
                       :else            :all)
            result   (scanner/pr-review
                      repo-path standards
                      (cond-> {:base-ref  base-ref
                               :rules     rules-kw
                               :pack-info (pack-info pack-map pack)}
                        pack-map (assoc :pack pack-map)))]
        (if (anomaly/anomaly? result)
          (do (refusals/print-refusals! (get-in result [:anomaly/data :rules-refused]))
              (display/print-error
               (messages/t :pr/review-failed {:message (:anomaly/message result)}))
              result)
          (do (print-summary result)
              (case out
                :edn   (emit-edn (:pr-review/comments result))
                :json  (emit-json (:pr-review/comments result))
                :table (emit-table (:pr-review/comments result)))
              (or (when post?
                    (maybe-post-review! repo-path
                                        pr-number
                                        (or commit-id (pr-lifecycle/git-head-sha repo-path))
                                        result))
                  result)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-pr-review-by-path-cmd
  "CLI entry point for `miniforge pr review --repo <path> --base <ref>`.

   For when the operator already has a checkout — useful in dogfood and
   from janitors that operate on existing worktrees.

   Flags: required `--base <git-ref>`; optional `--repo <path>`
   (defaults to `(fs/cwd)`), `--standards <path>`, `--pack <name|path>`,
   `--rules <selector>`, `--out edn|json|table`. The CLI surface in
   `commands.pr` registers `[:url]` as the only positional via
   `:args->opts`, so the repo path comes from the `--repo` flag, not
   from a positional argument.

   Returns the review's result. A repo path that does not exist, a
   missing `--base`, and a review that throws are printed and returned as
   an anomaly, the last as a `:fault` carrying the exception's message, so
   the command can exit 1 on any failed review."
  [opts]
  (let [repo-path (get opts :repo (str (fs/cwd)))
        base-ref  (get opts :base)
        refusal   (cond
                    (not (fs/exists? repo-path))
                    (anomaly/anomaly :not-found
                                     (messages/t :pr/review-repo-not-found {:path repo-path})
                                     {:repo repo-path})

                    (or (nil? base-ref) (= "" base-ref))
                    (anomaly/anomaly :invalid-input
                                     (messages/t :pr/review-base-required)
                                     {:repo repo-path}))]
    (if refusal
      (do (display/print-error (:anomaly/message refusal))
          refusal)
      (try+
        (run-pr-review! repo-path
                        (cond-> {:base-ref base-ref}
                          (:standards opts) (assoc :standards (:standards opts))
                          (:pack opts)      (assoc :pack (:pack opts))
                          (:rules opts)     (assoc :rules (:rules opts))
                          (:out opts)       (assoc :out (keyword (:out opts)))
                          (:post opts)      (assoc :post? true)
                          (:pr-number opts) (assoc :pr-number
                                                   (cond
                                                     (integer? (:pr-number opts)) (:pr-number opts)
                                                     :else (try (Long/parseLong (str (:pr-number opts)))
                                                                (catch Exception _ nil))))
                          (:commit-id opts) (assoc :commit-id (:commit-id opts))))
        (catch InterruptedException interrupted
          (.interrupt (Thread/currentThread))
          (throw interrupted))
        (catch Error fatal (throw fatal))
        (catch Object caught
          (let [message (util/caught-message caught (:throwable &throw-context))]
            (display/print-error (messages/t :pr/review-failed {:message message}))
            (anomaly/anomaly :fault message {:repo repo-path})))))))
