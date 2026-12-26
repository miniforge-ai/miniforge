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
(ns ai.miniforge.cli.main.commands.pr-policy-respond
  "N13 §2.5 Comment Response Agent CLI — policy-eval (deterministic) path.

   Distinct from `bb miniforge pr respond <url>`, which uses LLM-driven
   fix generation for general human review comments. This command
   targets the one bot we own (`miniforge-policy-evaluator[bot]`) and
   applies its `:violation/suggested-fix` deterministically — no LLM
   call, no operator hand.

   Pipeline shape — every step is a ctx-transformer that either
   passes the ctx through enriched, or attaches `:error {:kind ...}`
   and short-circuits subsequent steps. The terminal step
   `pr-policy-finalize!` reads `ctx` and prints exactly one of:
   error → failure → summary.

   The PR is checked out through `pr-checkout`, with git hooks off. It
   prints git's or gh's own error before the one the command ends on. A
   fork's PR is refused before that, as `pr respond` does: the command
   pushes to the PR's branch, which is not in this repository. The
   comments are read and answered in the PR's repository too, whatever gh
   would choose."
  (:require
   [clojure.string :as str]
   [ai.miniforge.cli.main.commands.pr-checkout :as pr-checkout]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.main.util :as util]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} error-message
  "Translate the typed `:error` map on `ctx` into the operator-facing
   string. New `:kind`s should land here (and in the messages catalog)
   rather than re-stringifying at call sites."
  [{:keys [error]}]
  (case (:kind error)
    :usage           (messages/t :pr/policy-respond-usage)
    :bad-url         (messages/t :pr/policy-respond-bad-url)
    :fork-refused    (messages/t :pr/policy-respond-fork-refused    {:n (:n error)})
    :fork-unknown    (messages/t :pr/policy-respond-fork-unknown    {:n (:n error)})
    :checkout-failed (messages/t :pr/policy-respond-checkout-failed {:n (:n error)})
    :fetch-failed    (messages/t :pr/policy-respond-fetch-failed    {:n (:n error)})))

(defn- ^{:stratum 0} print-failure!
  [pr-number r]
  (display/print-error
   (messages/t :pr/policy-respond-failed
               {:n pr-number
                :code (str (get-in r [:error :code]))
                :message (or (get-in r [:error :message]) "")})))

(defn- ^{:stratum 0} print-summary!
  "Print how many comments were applied, failed, escalated and skipped,
   the commit, and why each escalated one was."
  [pr-number r]
  (let [d (:data r)
        applied   (count (:applied d))
        failed    (count (:failed-to-apply d))
        escalated (count (:escalated d))
        skipped   (count (:skipped d))
        commit    (:commit-sha d)]
    (display/print-info
     (messages/t :pr/policy-respond-summary
                 {:n        pr-number
                  :applied  applied
                  :failed   failed
                  :escalated escalated
                  :skipped  skipped
                  :commit   (if (string? commit) commit "—")}))
    (doseq [e (:escalated d)]
      (display/print-info
       (messages/t :pr/policy-respond-escalated
                   {:cid (str (-> e :comment :comment/id))
                    :reason (str (:reason e))})))))

(defn- ^{:stratum 0} fetch-comments
  "Fetch the raw PR comments via the pr-lifecycle interface. Returns
   the comments vector or nil on failure."
  [worktree-path pr-number]
  (let [r (pr-lifecycle/fetch-pr-comments worktree-path pr-number)]
    (when (dag/ok? r)
      (get-in r [:data :comments]))))

(defn- ^{:stratum 0} pr-policy-parse-url!
  "Step 1: parse the operator-supplied URL, derive the PR number."
  [{:keys [opts error] :as ctx}]
  (if error
    ctx
    (let [url (:url opts)]
      (cond
        (or (nil? url) (str/blank? url))
        (assoc ctx :error {:kind :usage})

        :else
        (let [{:keys [number] :as pr} (pr-lifecycle/parse-pr-url url)]
          (if-not number
            (assoc ctx :error {:kind :bad-url})
            (assoc ctx :url url :pr pr :number number)))))))

(defn- ^{:stratum 0} pr-policy-cross-repo-check!
  "Step 2: refuse a fork's PR, and one gh cannot tell about, before
   anything is checked out. Adds `:cwd` and the PR's `:head`."
  [{:keys [error pr number] :as ctx}]
  (if error
    ctx
    (let [cwd (System/getProperty "user.dir")
          {:keys [fork?] :as head} (pr-checkout/gh-pr-head cwd pr)]
      (if (false? fork?)
        (assoc ctx :cwd cwd :head head)
        (assoc ctx :error {:kind (if (nil? fork?) :fork-unknown :fork-refused)
                           :n number})))))

(defn- ^{:stratum 0} pr-policy-checkout!
  "Step 3: switch the working tree to the PR's branch."
  [{:keys [error cwd pr number head] :as ctx}]
  (if error
    ctx
    (do
      (display/print-info (messages/t :pr/policy-respond-checkout {:n number}))
      (if-let [branch (pr-checkout/in-repository-of pr #(pr-checkout/checkout-pr! cwd pr head))]
        (assoc ctx :branch branch)
        (assoc ctx :error {:kind :checkout-failed :n number})))))

(defn- ^{:stratum 0} pr-policy-respond!
  "Step 5: hand off to the deterministic responder. Its DAG-result
   becomes `:result` on the ctx — the finalize step decides whether
   to render summary or failure."
  [{:keys [error cwd pr number comments] :as ctx}]
  (if error
    ctx
    (assoc ctx :result
           (pr-checkout/in-repository-of
            pr #(pr-lifecycle/respond-to-policy-comments! cwd number comments)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pr-policy-fetch-comments!
  "Step 4: pull every PR comment via pr-lifecycle."
  [{:keys [error cwd pr number branch] :as ctx}]
  (if error
    ctx
    (do
      (display/print-info (messages/t :pr/policy-respond-on-branch {:branch branch}))
      (if-let [comments (pr-checkout/in-repository-of pr #(fetch-comments cwd number))]
        (assoc ctx :comments comments)
        (assoc ctx :error {:kind :fetch-failed :n number})))))

(defn- ^{:stratum 1} pr-policy-finalize!
  "Step 6: terminal render. Three exclusive branches in order:
   ctx-level error, responder-level error, success summary."
  [{:keys [error number result] :as ctx}]
  (cond
    error                  (display/print-error (error-message ctx))
    (not (dag/ok? result)) (print-failure! number result)
    :else                  (print-summary! number result))
  ctx)

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pr-policy-respond-cmd
  "CLI entry for `bb miniforge pr policy-respond <pr-url>`.

   Pipeline: parse-url → cross-repo-check → checkout → fetch-comments
            → respond → finalize.

   Any step may attach `:error {:kind ... :n? ...}` to the ctx — later
   steps then short-circuit and `pr-policy-finalize!` prints the
   one the command ends on. Anything thrown but a JVM `Error` is caught
   here and rendered as the generic `pr/policy-respond-failed` message
   with `:code \"exception\"`."
  [opts]
  (try+
    (-> {:opts opts}
        pr-policy-parse-url!
        pr-policy-cross-repo-check!
        pr-policy-checkout!
        pr-policy-fetch-comments!
        pr-policy-respond!
        pr-policy-finalize!)
    (catch Error fatal (throw fatal))
    (catch Object caught
      (display/print-error
       (messages/t :pr/policy-respond-failed
                   {:n "?"
                    :code "exception"
                    :message (util/caught-message caught (:throwable &throw-context))})))))
