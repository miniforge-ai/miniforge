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
   4. CLI fallback (gh auth token --hostname github.com)

   Layer 0: Schema and path
   Layer 1: Load and validate
   Layer 2: Token resolution"
  (:require
   [aero.core :as aero]
   [ai.miniforge.config.user :as user]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Schema and path
(def ^{:stratum 0} profile-path
  (str (user/miniforge-home) "/profile.edn"))

(defn ^{:stratum 0} validate-profile
  "Validate a profile map. Returns {:valid? bool :errors [...]}.
   Checks that :tokens is a map with keyword keys and string values,
   and that :identity has :name and :email when present."
  [profile]
  (let [errors (cond-> []
                 (and (:tokens profile)
                      (not (map? (:tokens profile))))
                 (conj ":tokens must be a map")

                 (and (:identity profile)
                      (not (map? (:identity profile))))
                 (conj ":identity must be a map")

                 (and (get-in profile [:identity :email])
                      (not (string? (get-in profile [:identity :email]))))
                 (conj ":identity/:email must be a string")

                 (and (get-in profile [:identity :name])
                      (not (string? (get-in profile [:identity :name]))))
                 (conj ":identity/:name must be a string"))]
    {:valid? (empty? errors)
     :errors errors}))

;; Token resolution
(defn- ^{:stratum 0} env-value
  "The environment variable NAME, or nil. A function so tests can stand
   one in."
  [name]
  (System/getenv name))

(def ^{:stratum 0} ^:private gh-token-argv
  "github.com's token from the gh CLI. Without --hostname gh prints the
   token of its default host, which can be an Enterprise host."
  ["gh" "auth" "token" "--hostname" "github.com"])

(def ^{:stratum 0} ^:private gh-token-timeout-ms
  "Ceiling on `gh auth token`. A gh that stalls (a keyring prompt, a hung
   credential store) must not block every token lookup behind it."
  10000)

(def ^{:stratum 0} ^:private gh-token-max-chars
  "Most characters `gh auth token` may print, its line break included.
   GitHub's tokens are far shorter; more is not a token."
  4096)

(defn- ^{:stratum 0} read-first-line
  "[LINE MORE?]: LINE is what READER gives up to and with its first LF, or
   up to its end, and nil once more than MAX-CHARS come before either.
   MORE? is true when READER gives anything after that LF: past the LF it
   reads one more character, waiting for it or for READER's end."
  [^java.io.Reader reader max-chars]
  (let [sb (StringBuilder.)]
    (loop []
      (let [c (.read reader)]
        (cond
          (neg? c)                     [(str sb) false]
          (>= (.length sb) max-chars) [nil false]
          (= 10 c)                     [(str (.append sb (char c))) (not (neg? (.read reader)))]
          :else                        (do (.append sb (char c)) (recur)))))))

(defn- ^{:stratum 0} output-token
  "The token in `read-first-line`'s [LINE MORE?] when nothing came after
   LINE: LINE without one final LF, trimmed, when no CR, LF or NUL is
   left in it. nil otherwise, and for a nil LINE: a token ending in CR
   would otherwise read as a CRLF line, shortened."
  [[line more?]]
  (let [token (some-> line (str/replace #"\n\z" ""))]
    (when-not (or (nil? token) more? (re-find #"[\r\n\x00]" token))
      (not-empty (str/trim token)))))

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
   `gh-token-argv`). Returns the token; nil when gh fails or gives none;
   :timeout when gh has not exited and printed it within `timeout-ms`; or
   :interrupted when the calling thread is interrupted, with its interrupt
   flag set again. The token is gh's first line: a reader thread takes
   gh's output up to its first LF, at most `gh-token-max-chars`, then
   looks for anything after it, read only once gh exits 0. Any further
   output gh's own process writes before it exits refuses the token, as
   does a CR, LF or NUL left in it (`output-token`): nil. Output a child
   of gh writes after gh exits may not be read. The read is bounded by
   the same deadline in every case: a child that keeps stdout open past
   it gives :timeout. However it ends,
   gh and every process it started (a credential helper, or the real gh
   behind a wrapper) are killed."
  ([] (gh-cli-token gh-token-argv gh-token-timeout-ms))
  ([cmd timeout-ms]
   (try
     (let [p        (.start (doto (ProcessBuilder. ^java.util.List cmd)
                              (.redirectError java.lang.ProcessBuilder$Redirect/DISCARD)))
           deadline (+ (System/nanoTime) (* timeout-ms 1000000))
           reader   (io/reader (.getInputStream p))
           line     (future (read-first-line reader gh-token-max-chars))]
       (try
         (cond
           (not (.waitFor p timeout-ms java.util.concurrent.TimeUnit/MILLISECONDS)) :timeout
           (not (zero? (.exitValue p))) nil
           :else (let [out (deref line (max 0 (quot (- deadline (System/nanoTime)) 1000000))
                                  ::timeout)]
                   (if (= ::timeout out) :timeout (output-token out))))
         (catch InterruptedException _
           (.interrupt (Thread/currentThread))
           :interrupted)
         (finally
           (destroy-process-tree! p)
           (future-cancel line))))
     (catch Exception _ nil))))

;; Load and validate
(defn ^{:stratum 1} load-profile
  "Load user profile from ~/.miniforge/profile.edn using Aero.
   Returns the profile map, or nil if file does not exist."
  ([] (load-profile profile-path))
  ([path]
   (let [f (io/file path)]
     (when (.exists f)
       (try
         (aero/read-config f)
         (catch Exception _
           nil))))))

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
   - opts: optional map with :profile (pre-loaded profile map)

   The profile is read only when MINIFORGE_GIT_TOKEN is unset.

   Returns: token string or nil."
  [host-kind & [{:keys [profile]}]]
  (or (env-value "MINIFORGE_GIT_TOKEN")
      (get-in (or profile (load-profile)) [:tokens host-kind])
      (case host-kind
        :gitlab  (env-value "GITLAB_TOKEN")
        ;; :timeout and :interrupted are no token; an interrupt stays
        ;; set on the thread, so the caller's next wait stops too.
        :github  (or (env-value "GH_TOKEN") (let [t (gh-cli-token)] (when (string? t) t)))
        ;; bitbucket, custom — no additional fallback
        nil)))
