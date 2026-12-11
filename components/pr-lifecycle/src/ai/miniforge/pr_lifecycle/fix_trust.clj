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
(ns ai.miniforge.pr-lifecycle.fix-trust
  "The git configuration approved for a worktree, and the quarantine that
   stops fixes in it. Both live outside the worktree and its git dir,
   which a fix session can write: in the PR monitor's state directory
   (`monitor-store/state-root`), one directory per worktree, named by the
   SHA-256 of its canonical path. The approved configuration is a
   `fix-config/snapshot`: digests, never values.

   A worktree's configuration is approved only when a new PR monitor, one
   whose repo has no saved state, is created on it and none is recorded
   (`adopt!`), or by the operator (`approve!`); the fix path never
   records one. A fix starts only when
   the worktree is not quarantined and has an approved configuration,
   both read before any git command (`record-refusal`,
   `admission-refusal!`), and its configuration is the approved one,
   checked before any git command that can run a program the
   configuration names. A refusal the operator must look at quarantines
   the worktree (`quarantine!`) until the operator approves its
   configuration again (`approve!`)."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.pr-lifecycle.fix-config :as fix-config]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.monitor-store :as store]
   [ai.miniforge.release-executor.interface :as release]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} approved-file-name
  "The approved configuration's file in a worktree's state directory."
  "approved-config.edn")

(def ^{:stratum 0} quarantine-file-name
  "The quarantine record's file in a worktree's state directory."
  "quarantine.edn")

(def ^{:stratum 0} quarantine-reasons
  "Fix-loop refusals that leave the worktree for the operator to inspect:
   a configuration or commits the fix session left behind."
  #{:fix-git-config-changed :fix-head-moved})

(def ^{:stratum 0} quarantine-data-keys
  "What a quarantine record keeps of a refusal's data: names and commit
   ids, never values."
  [:changed :commits :base :unpushed-commit])

(defn ^{:stratum 0} canonical-path
  "`worktree-path` resolved to one name: a relative path, `..` or a link
   would otherwise key one worktree's state twice."
  [worktree-path]
  (.getCanonicalPath (io/file (str worktree-path))))

(defn ^{:stratum 0} state-file
  "File `file-name` in the state directory of the worktree whose
   `canonical-path` is `canonical`."
  [canonical file-name]
  (io/file (store/state-root) "worktrees"
           (str/replace (mf-config/sha256-hex canonical) #"^sha256:" "")
           file-name))

(defn ^{:stratum 0} readable?
  "True when git read `snapshot` in a repository, and both attributes
   files and the helper files could be read: outside a repository, git
   still reads the user's and the system's configuration, but there is
   nothing to approve, and a file that is a FIFO, a device or too large
   (`fix-config/file-digest`'s :unreadable) is no digest to compare."
  [snapshot]
  (boolean (and (:git-dir snapshot) (:config snapshot)
                (not-any? #{:unreadable} [(:attributes snapshot) (:attributes-file snapshot)
                                          (:helper-files snapshot)]))))

(defn ^{:stratum 0} refusal
  "A fix refusal as data: `reason`, the message key and its params, and
   the result data."
  [reason message-key params data]
  {:reason reason :message-key message-key :params params :data data})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} records-refusal
  "The `refusal` the stored records alone give for `worktree-path`, nil
   when they allow a fix. `held` is its quarantine record and `approved`
   its approved record, each nil when there is none or the anomaly
   reading it. Quarantined, or no approved configuration: refused."
  [worktree-path held approved]
  (let [path {:path worktree-path}]
    (cond
      (anomaly/anomaly? held)
      (refusal :fix-quarantined :fix/quarantine-unreadable
               (assoc path :error (:anomaly/message held)) {})

      held
      (refusal :fix-quarantined :fix/quarantined
               (assoc path :reason (name (:reason held))) {:quarantine held})

      (anomaly/anomaly? approved)
      (refusal :fix-config-unverified :fix/approved-config-unreadable
               (assoc path :error (:anomaly/message approved)) {})

      (nil? approved)
      (refusal :fix-config-unverified :fix/config-not-approved path {}))))

(defn ^{:stratum 1} record-if-absent!
  "The approved record of `worktree-path`: the one on disk, or one
   holding `snapshot` when there is none. An anomaly when the record
   cannot be read or written."
  [worktree-path snapshot]
  (let [canonical (canonical-path worktree-path)]
    (store/update-file! (state-file canonical approved-file-name)
                        #(or % {:worktree canonical :config snapshot}))))

(defn ^{:stratum 1} quarantine
  "The quarantine record of `worktree-path`, nil when there is none, or an
   anomaly when its file cannot be read."
  [worktree-path]
  (store/read-map (state-file (canonical-path worktree-path) quarantine-file-name)))

(defn ^{:stratum 1} approved-record
  "The approved record of `worktree-path`, nil when there is none, or an
   anomaly when its file cannot be read. Reads no git."
  [worktree-path]
  (store/read-map (state-file (canonical-path worktree-path) approved-file-name)))

(defn ^{:stratum 1} quarantine!
  "Quarantine `worktree-path` after a refusal with `reason` and result
   `data`, when `reason` is one of `quarantine-reasons`. A record already
   there is kept: it names the first refusal. Returns the record, nil
   for another reason, or an anomaly when it cannot be written."
  [worktree-path reason data]
  (when (quarantine-reasons reason)
    (let [canonical (canonical-path worktree-path)]
      (store/update-file! (state-file canonical quarantine-file-name)
                          #(or % {:worktree canonical
                                  :reason reason
                                  :data (select-keys data quarantine-data-keys)
                                  :at (java.util.Date.)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} adopt!
  "Approve the configuration of `worktree-path` when none is approved: a
   new PR monitor created on a worktree takes it as the operator gave it
   (`monitor-state/create-monitor` decides when a monitor is new).
   Returns the approved record, nil when git cannot read the
   configuration, or an anomaly."
  [worktree-path]
  (let [snapshot (fix-config/snapshot worktree-path (release/local-git-env))]
    (when (readable? snapshot)
      (record-if-absent! worktree-path snapshot))))

(defn ^{:stratum 2} approve!
  "The operator's approval of `worktree-path` as it is now: record its
   configuration as approved and clear its quarantine. Returns {:keys
   (the config key names approved, subsections shown as *) :cleared (the
   quarantine record, or nil) :helpers (each program key with its
   values, for the operator to read; not recorded)}, or an anomaly when
   git cannot read the configuration, when it has an entry the fix loop
   may not run with (`fix-config/worktree-helpers`), or when the record
   cannot be written. An unreadable quarantine record
   is deleted too, and reported as nothing cleared."
  [worktree-path]
  (let [canonical (canonical-path worktree-path)
        git-env   (release/local-git-env)
        snapshot  (fix-config/snapshot worktree-path git-env)
        helpers   (:worktree-helpers snapshot)
        cleared   (quarantine worktree-path)
        written   (when (and (readable? snapshot) (empty? helpers))
                    (store/update-file! (state-file canonical approved-file-name)
                                        (constantly {:worktree canonical :config snapshot})))]
    (cond
      (seq helpers)
      (anomaly/anomaly :invalid-input
                       (messages/system-t :fix/approve-helper-in-worktree
                                          {:path worktree-path :keys (str/join ", " helpers)})
                       {:worktree worktree-path :keys helpers})

      (nil? written)
      (anomaly/anomaly :unavailable (messages/system-t :fix/approve-config-unreadable {:path worktree-path})
                       {:worktree worktree-path})

      (anomaly/anomaly? written) written

      :else
      (do (io/delete-file (state-file canonical quarantine-file-name) true)
          {:keys (vec (sort (keys (:config snapshot))))
           :cleared (when-not (anomaly/anomaly? cleared) cleared)
           :helpers (fix-config/helper-values worktree-path git-env)}))))

(defn ^{:stratum 2} record-refusal
  "Why no fix may start in `worktree-path` by its stored records alone
   (`records-refusal`): quarantined, or no approved configuration. Nil
   when they allow one. Reads no git: checked before any."
  [worktree-path]
  (let [held (quarantine worktree-path)]
    (records-refusal worktree-path held (when-not held (approved-record worktree-path)))))

(defn ^{:stratum 2} admission-refusal!
  "Why no fix may start in `worktree-path` as a `refusal`; nil when one
   may. First its stored records (`records-refusal`): quarantined, or no
   approved configuration or one that cannot be read; nothing here
   records one. `snapshot` is a delay of its configuration now, forced
   only when those allow a fix, so no git runs otherwise. Refused too
   when git cannot read the configuration, when it is not the approved
   one, which also quarantines the worktree, and when it has an entry
   the fix loop may not run with (`fix-config/worktree-helpers`)."
  [worktree-path snapshot]
  (let [held (quarantine worktree-path)
        approved (when-not held (approved-record worktree-path))
        stored (records-refusal worktree-path held approved)
        path {:path worktree-path}
        snapshot (when-not stored @snapshot)]
    (or stored
        (cond
          (not (readable? snapshot))
          (refusal :fix-config-unreadable :fix/config-unreadable path {})

          (not= (:config approved) snapshot)
          (let [data {:changed (fix-config/changed (:config approved) snapshot)}]
            (quarantine! worktree-path :fix-git-config-changed data)
            (refusal :fix-git-config-changed :fix/git-config-not-approved
                     (assoc path :keys (str/join ", " (:changed data))) data))

          (seq (:worktree-helpers snapshot))
          (refusal :fix-helper-in-worktree :fix/helper-in-worktree
                   (assoc path :keys (str/join ", " (:worktree-helpers snapshot)))
                   {:keys (:worktree-helpers snapshot)})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (state-file (canonical-path ".") approved-file-name)
  (adopt! ".")
  (record-refusal ".")
  (admission-refusal! "." (delay (fix-config/snapshot "." (release/local-git-env))))
  (approve! ".")
  :leave-this-here)
