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
(ns ai.miniforge.config.profile
  "User profile management (~/.miniforge/profile.edn).

   Provides token storage, identity, and default preferences using Aero
   for environment variable resolution. Profile is user-scoped — never
   checked into a repository.

   Token resolution order:
   1. MINIFORGE_GIT_TOKEN env (universal override)
   2. Profile token for the requested host kind
   3. Provider-specific env var (GH_TOKEN, GITLAB_TOKEN)
   4. CLI fallback (gh auth token)

   Layer 0: Schema, validation and path
   Layer 1: Load
   Layer 2: Token resolution"
  (:require
   [aero.core :as aero]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.messages :as messages]
   [ai.miniforge.config.profile-settings :as profile-settings]
   [ai.miniforge.config.user :as user]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Schema and path
(def ^{:stratum 0} profile-path
  (str (user/miniforge-home) "/profile.edn"))

(defn ^{:stratum 0} validate-profile
  "Validate a profile map. Returns {:valid? bool :errors [...]}.
   Checks that :tokens is a map whose every value is a non-blank string,
   and that :identity is a map and its :name and :email strings when
   present. Present means any value but nil, so `false` fails. An error
   names the key, never its value: a token is a secret."
  [profile]
  (let [tokens (:tokens profile)
        errors (cond-> []
                 (and (some? tokens) (not (map? tokens)))
                 (conj (messages/t :profile/tokens-not-a-map))

                 (map? tokens)
                 (into (for [[k v] (sort-by (comp str key) tokens)
                             :when (not (and (string? v) (not (str/blank? v))))]
                         (messages/t :profile/token-invalid {:key k})))

                 (and (some? (:identity profile))
                      (not (map? (:identity profile))))
                 (conj (messages/t :profile/identity-not-a-map))

                 (and (some? (get-in profile [:identity :email]))
                      (not (string? (get-in profile [:identity :email]))))
                 (conj (messages/t :profile/identity-field-not-a-string {:key :email}))

                 (and (some? (get-in profile [:identity :name]))
                      (not (string? (get-in profile [:identity :name]))))
                 (conj (messages/t :profile/identity-field-not-a-string {:key :name})))]
    {:valid? (empty? errors)
     :errors errors}))

(def ^{:stratum 0} ^:private profile-reads
  "Profile reads whose thread has not ended, by path (`shared-read`)."
  (atom {}))

(defn- ^{:stratum 0} shared-read
  "The future of the read of KEY that READ! does, shared with every
   lookup made while its thread runs. READS, an atom of KEY to
   {:token :read}, holds each read until its thread ends, which removes
   it. A read stalled in the filesystem, even one that ignores
   interruption, so holds one thread per KEY however many lookups wait
   on it, and a lookup after it ends reads again."
  [reads key read!]
  (locking reads
    (if-let [running (get-in @reads [key :read])]
      @running
      (let [token (Object.)
            read  (delay (future
                           (try (read!)
                                (finally
                                  (swap! reads #(cond-> %
                                                  (identical? token (get-in % [key :token])) (dissoc key)))))))]
        (swap! reads assoc key {:token token :read read})
        @read))))

(defn- ^{:stratum 0} read-profile-file
  "Read the profile at PATH: ::absent when nothing is there, ::not-a-file
   when it is not a regular file (a directory, a FIFO, a device), which
   load-profile refuses before reading, else Aero's result, or nil when
   Aero cannot read it."
  [path]
  (let [f (io/file path)]
    (cond
      (not (.exists f)) ::absent
      (not (.isFile f)) ::not-a-file
      :else (try
              (aero/read-config f)
              (catch Exception _
                nil)))))

(defn ^{:stratum 0} invalid-profile
  "The :invalid-input anomaly for the profile at PATH (nil: one passed in)
   that `validate-profile` gave ERRORS."
  [path errors]
  (anomaly/anomaly :invalid-input
                   (messages/t :profile/invalid {:path (or path (messages/t :profile/passed-in))
                                                 :errors (str/join "; " errors)})
                   {:profile/path path :profile/errors errors}))

;; Token resolution
(defn- ^{:stratum 0} env-value
  "The environment variable NAME, or nil. A function so tests can stand
   one in."
  [name]
  (System/getenv name))

(def ^{:stratum 0} ^:private gh-token-vars
  "The variables gh reads a github.com token from, GH_TOKEN first."
  ["GH_TOKEN" "GITHUB_TOKEN"])

(def ^{:stratum 0} ^:private gh-token-timeout-ms
  "Ceiling on `gh auth token`. A gh that stalls (a keyring prompt, a hung
   credential store) must not block every token lookup behind it."
  10000)

(defn- ^{:stratum 0} destroy-process-tree!
  "Kill `p` and every process it started, leaf first, as the llm and
   dag-executor `destroy-process-tree!` helpers do; config sits below both
   components, so it cannot call them. Descendants are found while `p` is
   alive: a child that outlives `p` is reparented and out of reach."
  [^Process p]
  (doseq [^java.lang.ProcessHandle child (rseq (vec (.toArray (.descendants p))))]
    (.destroyForcibly child))
  (.destroyForcibly p))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} gh-cli-token
  "Attempt to get a GitHub token from the gh CLI (`cmd`, by default
   `gh auth token`). Returns the token; nil when gh fails or gives none;
   :timeout when gh has not exited and printed it within `timeout-ms`; or
   :interrupted when the calling thread is interrupted, with its interrupt
   flag set again. A reader thread takes gh's first output line under the
   same deadline, read only once gh exits 0, so a child that keeps stdout
   open after gh exits cannot hold the read. However it ends, gh and every
   process it started (a credential helper, or the real gh behind a
   wrapper) are killed.

   gh starts with each of `gh-token-vars` as `env-value` reads it, and
   without one that is blank: gh takes any non-empty GH_TOKEN as the
   token, so a blank one would hide the token gh has saved."
  ([] (gh-cli-token ["gh" "auth" "token"] gh-token-timeout-ms))
  ([cmd timeout-ms]
   (try
     (let [pb       (doto (ProcessBuilder. ^java.util.List cmd)
                      (.redirectError java.lang.ProcessBuilder$Redirect/DISCARD))
           env      (.environment pb)
           _        (doseq [k gh-token-vars]
                      (let [v (env-value k)]
                        (if (str/blank? v) (.remove env k) (.put env k v))))
           p        (.start pb)
           deadline (+ (System/nanoTime) (* timeout-ms 1000000))
           line     (future (.readLine (io/reader (.getInputStream p))))]
       (try
         (cond
           (not (.waitFor p timeout-ms java.util.concurrent.TimeUnit/MILLISECONDS)) :timeout
           (not (zero? (.exitValue p))) nil
           :else (let [token (deref line (max 0 (quot (- deadline (System/nanoTime)) 1000000))
                                    ::timeout)]
                   (if (= ::timeout token) :timeout (some-> token str/trim not-empty))))
         (catch InterruptedException _
           (.interrupt (Thread/currentThread))
           :interrupted)
         (finally
           (destroy-process-tree! p)
           (future-cancel line))))
     (catch Exception _ nil))))

(defn- ^{:stratum 1} token-env
  "The token in environment variable NAME (`env-value`), or nil when it
   is unset or blank: a blank token variable counts as unset, as gh
   treats an empty GH_TOKEN."
  [name]
  (let [value (env-value name)]
    (when-not (str/blank? value) value)))

;; Load and validate
(defn ^{:stratum 1} load-profile
  "Load user profile from ~/.miniforge/profile.edn using Aero.
   Returns the profile map; nil if the file does not exist or Aero cannot
   read it; the :invalid-input anomaly (`invalid-profile`) when it fails
   `validate-profile`; an :invalid-input anomaly when the path is not a
   regular file; a :timeout anomaly when the read takes longer than
   :read-timeout-ms (`profile-settings/settings`); or an :unavailable
   anomaly when the calling thread is interrupted, with its interrupt
   flag set again.

   The read runs on another thread (`shared-read`), so a read stalled in
   the filesystem holds that thread, not the caller, until the
   filesystem returns. A lookup of the same path while it runs waits on
   that read and starts no other; a lookup that gives up leaves it
   running."
  ([] (load-profile profile-path))
  ([path]
   (let [timeout-ms (:read-timeout-ms @profile-settings/settings)
         read       (shared-read profile-reads path #(read-profile-file path))
         profile    (try
                      (deref read timeout-ms ::timeout)
                      (catch InterruptedException _
                        (.interrupt (Thread/currentThread))
                        ::interrupted))
         data       {:profile/path path}]
     (cond
       (= ::absent profile)      nil
       (nil? profile)            nil
       (= ::not-a-file profile)  (anomaly/anomaly :invalid-input (messages/t :profile/not-a-file {:path path}) data)
       (= ::timeout profile)     (anomaly/anomaly :timeout
                                                  (messages/t :profile/read-timeout {:path path :timeout-ms timeout-ms})
                                                  (assoc data :timeout-ms timeout-ms))
       (= ::interrupted profile) (anomaly/anomaly :unavailable (messages/t :profile/read-interrupted {:path path}) data)
       :else (let [{:keys [valid? errors]} (validate-profile profile)]
               (if valid? profile (invalid-profile path errors)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-token
  "Resolve a git authentication token for a given host kind.

   Resolution order:
   1. MINIFORGE_GIT_TOKEN env var (universal override)
   2. Profile :tokens entry for the host kind
   3. Provider-specific env var (GH_TOKEN / GITLAB_TOKEN)
   4. gh CLI fallback (GitHub only)

   Arguments:
   - host-kind: :github, :gitlab, :bitbucket, or :custom
   - opts: optional map with :profile (pre-loaded profile map), checked
     with `validate-profile` as a loaded one is

   A blank environment variable counts as unset, so the chain goes on
   past it (`token-env`); a blank profile token fails `validate-profile`.

   Returns a token string, nil, or the anomaly `load-profile` returned
   (or `invalid-profile`'s, for a passed-in profile): a profile that
   fails `validate-profile`, is not a regular file, or is not read in
   time stops the chain at step 2, so its token is never replaced by a
   fallback's. The profile is read only when MINIFORGE_GIT_TOKEN is
   unset."
  [host-kind & [{:keys [profile]}]]
  (or (token-env "MINIFORGE_GIT_TOKEN")
      (let [profile (if profile
                      (let [{:keys [valid? errors]} (validate-profile profile)]
                        (if valid? profile (invalid-profile nil errors)))
                      (load-profile))]
        (if (anomaly/anomaly? profile)
          profile
          (or (get-in profile [:tokens host-kind])
              (case host-kind
                :gitlab  (token-env "GITLAB_TOKEN")
                ;; :timeout and :interrupted are no token; an interrupt stays
                ;; set on the thread, so the caller's next wait stops too.
                :github  (or (token-env "GH_TOKEN") (let [t (gh-cli-token)] (when (string? t) t)))
                ;; bitbucket, custom — no additional fallback
                nil))))))
