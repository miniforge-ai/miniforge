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
(ns ai.miniforge.release-executor.sandbox.temp-dir
  "A fresh directory in the sandbox for one command, made from
   `dir-template` before the command and removed after it by commands
   that carry no credential. In it git's repository search stops at the
   directory's parent (GIT_CEILING_DIRECTORIES), so the command finds no
   repository."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} dir-template
  "mktemp's template for each command's directory: under /tmp, outside the
   workspace and writable by the sandbox user; mktemp replaces the X's."
  "/tmp/mf-gh.XXXXXXXX")

(defn ^{:stratum 0} posix-parent
  "The parent of DIR, an absolute path in the sandbox: what comes before
   its last /, or / for a directory directly under /. It is read by POSIX
   rules whatever the host, since the sandbox is Linux; java.io.File on a
   Windows host gives \\tmp for /tmp/x."
  [dir]
  (let [i (str/last-index-of dir "/")]
    (if (pos? i) (subs dir 0 i) "/")))

(defn ^{:stratum 0} unusable
  "The failure for a directory MADE, the mktemp result, did not give: its
   error or output, and its stop flags."
  [made]
  (result/shell-failure (msg/t :gh/temp-dir-unusable
                               {:detail (or (not-empty (:error made)) (str/trim (get made :output "")))})
                        (merge {:type :gh-temp-dir-unusable}
                               (select-keys made [:timed-out? :interrupted?]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} in-dir-opts
  "EXEC-OPTS for a command run in DIR, with git's repository search
   stopped at DIR's parent (`posix-parent`)."
  [exec-opts dir]
  (-> exec-opts
      (assoc :workdir dir)
      (update :env assoc "GIT_CEILING_DIRECTORIES" (posix-parent dir))))

(def ^{:stratum 1} mktemp-argv
  "Makes one directory from `dir-template` and prints its path."
  ["mktemp" "-d" dir-template])

(defn ^{:stratum 1} made-dir
  "The directory a succeeded `mktemp-argv` printed: `dir-template` with
   its X's replaced by letters and digits. nil for any other output."
  [r]
  (let [dir    (str/trim (get r :output ""))
        prefix (str/replace dir-template #"X+$" "")]
    (when (and (result/succeeded? r)
               (str/starts-with? dir prefix)
               (re-matches #"[A-Za-z0-9]+" (subs dir (count prefix))))
      dir)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-in-fresh-dir
  "Run COMMAND through EXEC!, a (fn [command opts]) giving a shell result,
   in a directory made for it, with EXEC-OPTS (`in-dir-opts`). mktemp and
   the `rm -rf` after the command get only EXEC-OPTS' :timeout-ms, so no
   credential. The directory is removed even when the command fails or
   throws, and with an interrupt pending, which is cleared while rm runs
   and set again after (`cleanup/holding-interrupt`). A directory that
   cannot be made fails the call (`unusable`), and COMMAND does not run."
  [exec! command exec-opts]
  (let [plain (select-keys exec-opts [:timeout-ms])
        made  (exec! mktemp-argv plain)]
    (if-let [dir (made-dir made)]
      (try
        (exec! command (in-dir-opts exec-opts dir))
        (finally
          (cleanup/holding-interrupt #(exec! ["rm" "-rf" "--" dir] plain))))
      (unusable made))))

(comment
  (run-in-fresh-dir (fn [command opts]
                      (prn command opts)
                      (result/shell-success {:output "/tmp/mf-gh.Ab12Cd34"}))
                    ["gh" "auth" "status"] {:timeout-ms 5000}))
