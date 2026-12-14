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
(ns ai.miniforge.cli.main.commands.pr-monitor
  "PR monitor loop — work-list resume and fresh-monitor paths.

   Stratified design (3 layers; constants and shell primitives live in
   pr-monitor-primitives):
     Layer 0  monitor session (run-monitor!), config approval
              (approve-config!) and their helpers
     Layer 1  work-list resume (resume-from-worklist!)
     Layer 2  entry point (pr-monitor-cmd)"
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.main.commands.pr-monitor-agent :as pr-agent]
   [ai.miniforge.cli.main.commands.pr-monitor-primitives :as prim]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remote-origin-url
  "Return the git remote origin URL for `repo-path`, or nil on failure."
  [repo-path]
  (let [r (prim/sh! "git" "-C" repo-path "remote" "get-url" "origin")]
    (when (zero? (:exit r))
      (str/trim (:out r)))))

(defn- ^{:stratum 0} posting-login
  "The login gh is authenticated as, which the monitor's own replies are
   posted under, or nil."
  []
  (let [result (prim/sh! "gh" "api" "user" "--jq" ".login")]
    (when (zero? (:exit result))
      (not-empty (str/trim (:out result))))))

(defn- ^{:stratum 0} resolve-author
  "Resolve the GitHub author login from `author-opt` flag, the gh `login`, or `default-author`."
  [author-opt login default-author]
  (or author-opt login default-author))

(defn- ^{:stratum 0} parse-poll-interval
  "Parse poll-interval string in seconds, with bounds checking.
   Returns milliseconds, or nil when the value is out-of-range or unparseable."
  [interval-str {:keys [min-poll-interval-s max-poll-interval-s]}]
  (when interval-str
    (try
      (let [seconds (Long/parseLong (str interval-str))]
        (if (<= min-poll-interval-s seconds max-poll-interval-s)
          (* seconds prim/ms-per-second)
          (do (display/print-error
               (messages/t :pr/monitor-interval-bounds
                           {:min min-poll-interval-s :max max-poll-interval-s :value seconds}))
              nil)))
      (catch NumberFormatException _
        (display/print-error (messages/t :pr/monitor-interval-invalid {:value interval-str}))
        nil))))

(defn- ^{:stratum 0} worklist-poll-ms
  "Derive poll-interval in milliseconds from the PR entries in a worklist.
   Takes the minimum :pr/poll-interval (seconds) across all entries.
   Returns nil when no entries carry that key — caller uses monitor default."
  [prs]
  (some->> (seq (keep :pr/poll-interval prs))
           (apply min)
           (* prim/ms-per-second)))

(defn- ^{:stratum 0} approve-config!
  "Approve the git configuration of the checkout at `repo-path` as the
   one the monitor's fixes may run with, and clear its quarantine,
   printing the key names approved and each program key with its value,
   so the operator sees what they accept. Exits 1 when it cannot."
  [repo-path]
  (let [path   (.getCanonicalPath (io/file repo-path))
        result (pr-lifecycle/approve-fix-config! path)]
    (if (anomaly/anomaly? result)
      (do (display/print-error (messages/t :pr/monitor-approve-failed {:error (:anomaly/message result)}))
          (shared/exit! 1))
      (do (display/print-info (messages/t :pr/monitor-config-approved
                                          {:dir path :count (count (:keys result))}))
          (run! #(display/print-info (str "  " %)) (:keys result))
          (when (seq (:helpers result))
            (display/print-info (messages/t :pr/monitor-config-programs))
            (doseq [[k values] (:helpers result)
                    v values]
              (display/print-info (str "  " k " = " v))))
          (when-let [cleared (:cleared result)]
            (display/print-info (messages/t :pr/monitor-quarantine-cleared
                                            {:reason (name (:reason cleared))})))))))

;; Monitor session — compose the primitives with pr-lifecycle calls
(defn- ^{:stratum 0} run-monitor!
  "Create a PR monitor from `mon-opts` plus the generate-fn and trusted
   authors built from `cmd-opts` and the operator logger, install a
   shutdown hook, run the loop. Single implementation shared by the
   fresh-monitor and resume paths. The monitor gets the canonical
   `:worktree-path`: the implementer starts its session there and passes
   the path on to the MCP server and the hook, which would read a
   relative one against that directory a second time."
  [mon-opts author cmd-opts]
  (let [mon-opts (update mon-opts :worktree-path #(.getCanonicalPath (io/file %)))
        monitor (pr-lifecycle/create-pr-monitor
                 (merge mon-opts (pr-agent/monitor-agent-opts cmd-opts)
                        {:logger (prim/operator-logger)}))
        ;; Guard nil: create-pr-monitor may not populate [:config :poll-interval-ms]
        ;; before the atom is first deref'd. Fall back to default-poll-interval-ms.
        eff-ms  (or (get-in @monitor [:config :poll-interval-ms])
                    prim/default-poll-interval-ms)
        path    (:worktree-path mon-opts)]
    (display/print-info (messages/t :pr/monitor-starting {:author author}))
    (display/print-info (messages/t :pr/monitor-polling {:seconds (/ eff-ms prim/ms-per-second) :dir path}))
    (display/print-info (messages/t :pr/monitor-stop-hint))
    (let [shutdown (fn []
                     (display/print-info (messages/t :pr/monitor-stopping))
                     (try (pr-lifecycle/stop-pr-monitor-loop monitor) (catch Exception _)))]
      (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable shutdown))
      (let [evidence (pr-lifecycle/run-pr-monitor-loop monitor author)]
        (display/print-info (messages/t :pr/monitor-stopped {:evidence (pr-str evidence)}))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resume-from-worklist!
  "Load persisted worklist for `repo-path`, prune closed PRs, then run monitor.

   Scope note: the work-list is used as a resume GATE (only resume when a
   persisted list with still-open PRs exists) and as the POLL-CADENCE source
   (worklist-poll-ms). The monitor loop itself polls the author's open PRs via
   pr-poller — the work-list PRs are a subset of that set, not an explicit
   filter. Strict per-PR scoping would need a pr-lifecycle API that accepts an
   explicit PR set; tracked as a follow-up.

   Return-type contract (see monitor_worklist.clj ns-doc):
     - load-worklist    → schema/success | schema/failure  → checked via schema/failed?
     - prune-closed-prs → WorklistEntry  | anomaly map    → checked via anomaly/anomaly?

   schema/success :worklist entry produces {:success? true :worklist <entry>}.
   :worklist is the data-key passed to schema/success; there is no separate
   value accessor in the schema component (see schema.interface/success).

   Exit semantics:
     - returns normally (exit 0 by default) when worklist is empty after pruning
     - shared/exit! 1 on unresolvable remote, missing worklist, prune failure, nil author"
  [repo-path cli-cfg cmd-opts]
  (let [origin-url (remote-origin-url repo-path)]     ; A
    (when-not origin-url
      (display/print-error (messages/t :pr/monitor-no-remote {:path repo-path}))
      (shared/exit! 1))
    (let [rkey        (pr-lifecycle/worklist-repo-key origin-url)
          wl-path     (pr-lifecycle/worklist-path (app-config/home-dir) rkey)
          load-result (pr-lifecycle/load-worklist wl-path)]     ; B
      (when (schema/failed? load-result)
        (display/print-error (messages/t :pr/monitor-no-worklist))
        (shared/exit! 1))
      (let [worklist       (:worklist load-result)
            original-count (count (:worklist/prs worklist))]    ; C
        (display/print-info (messages/t :pr/monitor-worklist-loaded {:count original-count}))
        (display/print-info (messages/t :pr/monitor-worklist-pruning))
        (let [pruned (pr-lifecycle/prune-closed-prs worklist)]  ; D
          (when (anomaly/anomaly? pruned)
            (display/print-error
             (messages/t :pr/monitor-worklist-prune-error
                         {:error (:anomaly/message pruned)}))
            (shared/exit! 1))
          (let [prs     (:worklist/prs pruned)
                removed (- original-count (count prs))]         ; E
            (when (pos? removed)
              (display/print-info
               (messages/t :pr/monitor-worklist-pruned
                           {:removed removed :remaining (count prs)})))
            (if (empty? prs)                                    ; F
              (display/print-info (messages/t :pr/monitor-worklist-empty))
              (let [author (resolve-author nil (posting-login) (:default-self-author cli-cfg))]  ; G
                (when-not author
                  (display/print-error (messages/t :pr/monitor-no-author))
                  (shared/exit! 1))
                (let [poll-ms  (worklist-poll-ms prs)
                      mon-opts (cond-> {:worktree-path repo-path :self-author author}
                                 poll-ms (assoc :poll-interval-ms poll-ms))]    ; H
                  (run-monitor! mon-opts author cmd-opts))))))))))  ; H G F E D C B A defn

;------------------------------------------------------------------------------ Layer 2

;; Entry point
(defn ^{:stratum 2} pr-monitor-cmd
  "Start the PR monitor loop for autonomous comment resolution.

   With --author: creates a fresh monitor polling that author's open PRs.
   --trusted-authors a,b: logins whose comments are acted on even without
   an OWNER, MEMBER or COLLABORATOR association.
   Without --author: resumes from a persisted work-list, using --repo (or
   cwd) as the repo path for work-list key derivation.
   With --approve-config: approves the git configuration of --repo (or
   cwd) for the monitor's fixes, clears its quarantine, and returns.

   Returns normally when the work-list is empty after pruning (exit 0).
   Calls shared/exit! 1 when no work-list exists and no --author is supplied."
  [opts]
  (let [{:keys [author poll-interval repo approve-config]} opts
        cli-cfg   (app-config/pr-monitor-config)
        cwd       (System/getProperty "user.dir")
        repo-path (or repo cwd)]
    (cond
      approve-config
      (approve-config! repo-path)

      author
      (let [login    (posting-login)
            resolved (resolve-author author login (:default-self-author cli-cfg))
            poll-ms  (parse-poll-interval poll-interval cli-cfg)
            ;; The watched author can differ from the login the replies are
            ;; posted as; filtering only the former would read the monitor's
            ;; own replies as new requests.
            mon-opts (cond-> {:worktree-path repo-path
                              :self-author (or login resolved)}
                       poll-ms (assoc :poll-interval-ms poll-ms))]
        (run-monitor! mon-opts resolved opts))

      :else
      (resume-from-worklist! repo-path cli-cfg opts))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Fresh monitor for a specific author
  (pr-monitor-cmd {:author "alice" :repo "/path/to/repo" :poll-interval "60"})

  ;; Resume from persisted work-list in the current directory
  (pr-monitor-cmd {})

  ;; Resume from an explicit repo path
  (pr-monitor-cmd {:repo "/path/to/other-repo"})

  :leave-this-here)
