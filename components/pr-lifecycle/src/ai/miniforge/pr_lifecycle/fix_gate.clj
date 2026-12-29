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
(ns ai.miniforge.pr-lifecycle.fix-gate
  "The gate a fix loop git command passes before it runs: the helper
   check (`fix-helpers/check`) for the command's direction on the
   environment the command starts from
   (`fix-git-env/clean-env`), for a command that reaches the PR repository
   the address check (`fix-target/check`) on the same listing, for a local
   command, which can sign, the gpg home check (`fix-gpg-home/check`) on
   the same environment, then the address, global options and environment
   to run it with, built once from that listing."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-git-env :as git-env]
   [ai.miniforge.pr-lifecycle.fix-git-pins :as pins]
   [ai.miniforge.pr-lifecycle.fix-gpg-home :as gpg-home]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helpers :as helpers]
   [ai.miniforge.pr-lifecycle.fix-target :as target]
   [ai.miniforge.pr-lifecycle.fix-target-rules :as target-rules]
   [ai.miniforge.pr-lifecycle.fix-signer :as signer]
   [ai.miniforge.pr-lifecycle.fix-target-url :as target-url]
   [ai.miniforge.pr-lifecycle.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} no-ssh-refusal
  "dag/err :git-target-refused for an ssh address with no ssh program the
   worktree cannot replace."
  []
  (dag/err :git-target-refused
           (messages/system-t :fix/target-refused {:reason (messages/system-t :fix/target-no-ssh)})
           {:problem :fix/target-no-ssh}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} gate
  "dag/ok {:url :args :env} for one git command in the worktree at
   `worktree-path`, started from `git-env`, that reaches the PR repository
   at `url` (trusted data) for `direction` :fetch or :push, or reaches no
   repository for :local (`url` nil). :url is the address the check
   returned, git's own rewrite of `url`, and nil for :local; :args the
   global options `fix-git-pins/pinned-args`, and for :local the signer's
   (`fix-signer/pins`); :env the clean environment
   with `fix-git-pins/pinned-env` for the address's transport, and for
   :local GNUPGHOME set to the gpg home the gpg home check judged. ssh runs
   as `fix-helper-paths/program-path` finds it in the check's context.
   Run the command with these three as given, right after the gate, and
   with `release/run-bounded`'s :ignore-defaults-env?, as the check's own
   git runs, so an :extra-env bound in `babashka.process/*defaults*` adds
   nothing to :env: the check judged the config as it stood then, and the
   pins are what keep a setting it allowed or left from mattering. Else
   the check's dag/err, :fix-gpg-home-refused for :local when the
   worktree or a git dir can change the gpg configuration a signer reads,
   :git-signer-refused for :local when it can change which signer runs,
   or :git-target-refused for an ssh address with no such ssh."
  [worktree-path git-env url direction]
  (let [env (git-env/clean-env git-env)]
    (dag/when-let-ok [{{:keys [listing context]} :data} (helpers/check worktree-path env direction)
                      {checked :data} (if (= :local direction)
                                        (gpg-home/check context worktree-path env)
                                        (target/check target-rules/rules listing url direction))
                      {signer-args :data} (if (= :local direction) (signer/pins listing context) (dag/ok []))]
      (let [local? (= :local direction)
            address (when-not local? checked)
            env (cond-> env local? (assoc "GNUPGHOME" checked))
            scheme (some-> address target-url/url-parts :scheme)
            ssh (when (= "ssh" scheme) (:program/path (helper-paths/program-path context "ssh")))]
        (if (and (= "ssh" scheme) (nil? ssh))
          (no-ssh-refusal)
          (dag/ok {:url address :args (into pins/pinned-args signer-args) :env (merge env (pins/pinned-env scheme ssh))}))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (gate "." (into {} (System/getenv)) "https://github.com/o/r" :fetch)
  :leave-this-here)
