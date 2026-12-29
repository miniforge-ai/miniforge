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
(ns ai.miniforge.pr-lifecycle.fix-git-env
  "The environment a fix loop git command and the helper check that
   guards it both start from (`fix-gate`). The check judges the config git
   lists, so a variable that changes what git runs or where it sends a
   credential, and that the listing does not show, is dropped here; the
   variables the pins set (`fix-git-pins/pinned-env`) are left for them to
   replace."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stripped-vars
  "Besides `release/repository-env-vars` and git's trace variables
   (`release/trace-env-var?`): TLS verification off, another directory of
   git programs, the ssh program git runs when GIT_SSH_COMMAND is unset,
   an external diff program, the git:// proxy command, and the program ssh
   asks for a passphrase."
  #{"GIT_SSL_NO_VERIFY" "GIT_EXEC_PATH" "GIT_SSH" "GIT_EXTERNAL_DIFF" "GIT_PROXY_COMMAND" "SSH_ASKPASS"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stripped?
  "True when `clean-env` drops variable `var-name`: one of
   `stripped-vars`, a trace variable, or a GIT_CONFIG_KEY_<n> or
   GIT_CONFIG_VALUE_<n>, which git reads as config with GIT_CONFIG_COUNT."
  [var-name]
  (or (contains? stripped-vars var-name)
      (release/trace-env-var? var-name)
      (str/starts-with? var-name "GIT_CONFIG_KEY_")
      (str/starts-with? var-name "GIT_CONFIG_VALUE_")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} clean-env
  "`env` (a map) without `release/repository-env-vars` and without each
   variable `stripped?` names. GIT_CONFIG_GLOBAL, GIT_CONFIG_SYSTEM, HOME
   and XDG_CONFIG_HOME stay: they choose the config files, the same for
   the check's listing and the command. So do proxy variables such as
   https_proxy, which come from the operator's environment, not the
   worktree's config."
  [env]
  (into {} (remove (comp stripped? key)) (release/without-repository-env env)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clean-env {"PATH" "/usr/bin" "GIT_TRACE_CURL" "1" "GIT_DIR" "/x"})
  :leave-this-here)
