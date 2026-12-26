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
(ns ai.miniforge.agent.artifact-session-error-test
  "Regression tests for artifact-session diagnostic message behaviour.

   Covers the artifact-session false-error fix invariants:

   1. `read-artifact` — absent MCP file returns nil silently (no ERROR, no
      output at all). MCP artifact is an optional submission channel; a
      missing file must not pollute the terminal on successful plan-file runs.

   2. `read-artifact` — valid EDN file returns parsed artifact with UUID types.

   3. `read-artifact` — malformed EDN emits WARN (never ERROR) and returns nil.

   4. `run-session` (via `with-session`) — when MCP artifact is absent but a
      worktree artifact was written, returns {:artifact nil} without ERROR.
      The worktree-promoted artifact is the primary channel; the MCP path is
      optional and its absence is not a fault.

   5. `with-session` — emits WARN (not ERROR) only when BOTH the MCP artifact
      path and all worktree role paths are empty, so genuine 'nothing found'
      cases remain visible during post-mortem.

   6. Simulated planner path — body-fn writes .miniforge/plan.edn (mirroring
      what the real planner does via the Write tool) produces no ERROR lines
      in stderr output."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.agent.artifact-session :as session])
  (:import
   [java.nio.file CopyOption Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;; ---------------------------------------------------------------------------
;; Helpers
(defn- ^{:stratum 0} make-temp-workdir
  "Create an isolated temp directory and return its path string.
   Callers are responsible for cleanup via `cleanup-dir!`."
  []
  (str (Files/createTempDirectory
        "miniforge-test-workdir-"
        (into-array FileAttribute []))))

(defn- ^{:stratum 0} cleanup-dir!
  "Delete a directory and all its contents recursively."
  [path]
  (doseq [f (reverse (file-seq (io/file path)))]
    (.delete ^java.io.File f)))

(defn- ^{:stratum 0} write-plan-edn!
  "Write a minimal plan.edn into <workdir>/.miniforge/ and return the file."
  [workdir]
  (let [mf-dir (io/file workdir ".miniforge")
        _      (.mkdirs mf-dir)
        f      (io/file mf-dir "plan.edn")]
    (spit f "{:plan/id \"550e8400-e29b-41d4-a716-446655440000\" :plan/name \"t\" :plan/tasks []}")
    f))

(defn- ^{:stratum 0} make-simulated-planner-body
  "Return a body-fn (suitable for `with-session`) that mimics what the
   real planner does inside its session: write `plan.edn` into the
   worktree's `.miniforge/` directory via the Write tool. Tests use
   this in place of an inline multi-line anon fn so the shape of the
   simulated work is named once and reused."
  [workdir plan-name]
  (fn [_session]
    (let [mf-dir (io/file workdir ".miniforge")]
      (.mkdirs mf-dir)
      (spit (io/file mf-dir "plan.edn")
            (str "{:plan/id \"550e8400-e29b-41d4-a716-446655440000\""
                 " :plan/name \"" plan-name "\" :plan/tasks []}"))
      :planner-done)))

;; ---------------------------------------------------------------------------
;; Case 1 — read-artifact: absent MCP file → nil, no stderr
(deftest ^{:stratum 0} read-artifact-missing-file-silent-test
  (testing "absent MCP artifact file returns nil without emitting anything to stderr"
    (let [s              (session/create-session!)
          stderr-output  (java.io.StringWriter.)]
      (try
        (binding [*err* stderr-output]
          (let [result (session/read-artifact s)]
            (is (nil? result)
                "Should return nil when MCP artifact file is absent")
            (is (str/blank? (str stderr-output))
                "Should emit nothing to stderr — MCP artifact is optional")
            (is (not (re-find #"ERROR" (str stderr-output)))
                "Must NOT emit ERROR for a missing MCP artifact file")))
        (finally
          (session/cleanup-session! s))))))

(deftest ^{:stratum 0} read-artifact-missing-returns-nil-test
  (testing "returns nil when artifact file doesn't exist"
    (let [s (session/create-session!)]
      (try
        (is (nil? (session/read-artifact s)))
        (finally
          (session/cleanup-session! s))))))

;; ---------------------------------------------------------------------------
;; Case 2 — read-artifact: valid EDN → parsed artifact with UUID types
(deftest ^{:stratum 0} read-artifact-valid-edn-returns-parsed-test
  (testing "valid EDN file returns parsed artifact with UUID types"
    (let [s             (session/create-session!)
          artifact-edn  "{:code/id \"550e8400-e29b-41d4-a716-446655440000\" :code/summary \"ok\"}"]
      (try
        (spit (:artifact-path s) artifact-edn)
        (binding [*err* (java.io.StringWriter.)]
          (let [result (session/read-artifact s)]
            (is (map? result)
                "Should return a map for valid EDN")
            (is (instance? java.util.UUID (:code/id result))
                "UUID string should be parsed to java.util.UUID")
            (is (= "ok" (:code/summary result))
                "Plain string values should be preserved")))
        (finally
          (session/cleanup-session! s))))))

;; ---------------------------------------------------------------------------
;; Case 3 — read-artifact: malformed EDN → WARN (not ERROR), nil return
(deftest ^{:stratum 0} read-artifact-malformed-edn-emits-warn-not-error-test
  (testing "malformed EDN file emits WARN to stderr, not ERROR, and returns nil"
    (let [s             (session/create-session!)
          stderr-output (java.io.StringWriter.)]
      (try
        (spit (:artifact-path s) "{{{not valid edn at all")
        (binding [*err* stderr-output]
          (let [result (session/read-artifact s)]
            (is (nil? result)
                "Should return nil for malformed EDN")
            (is (re-find #"WARN" (str stderr-output))
                "Should emit WARN when artifact EDN is malformed")
            (is (not (re-find #"ERROR" (str stderr-output)))
                "Must NOT emit ERROR for malformed EDN — WARN level is correct")))
        (finally
          (session/cleanup-session! s))))))

;; ---------------------------------------------------------------------------
;; Case 5: explicit-workdir? false → no WARN regardless of artifact state
(deftest ^{:stratum 0} with-session-no-warn-when-explicit-workdir-false-test
  (testing "no WARN emitted when no explicit workdir is provided, even with no artifact"
    ;; When called without :execution/worktree-path the worktree scan is
    ;; intentionally skipped. An empty result from the skipped scan must NOT
    ;; be misread as a genuine 'nothing found' failure. This protects against
    ;; false WARN from runs where the worktree path is simply not threaded
    ;; through (e.g. test scaffolding, ad-hoc calls).
    (let [err (java.io.StringWriter.)]
      (binding [*err* err]
        (let [result (session/with-session {}
                       (fn [_session] :no-workdir-result))]
          (is (= :no-workdir-result (:llm-result result))
              "body-fn return value must pass through")
          (is (nil? (:artifact result))
              "no MCP artifact expected — none was written")
          (is (empty? (:worktree-artifacts result))
              "worktree-artifacts must be empty when no explicit workdir")
          (is (not (re-find #"WARN" (str err)))
              "no WARN must fire when worktree scan was not engaged")
          (is (not (re-find #"ERROR" (str err)))
              "ERROR must never appear from the artifact-session layer")))))

  (testing "no WARN when explicit-workdir? false regardless of body-fn return"
    ;; Verify the gate holds across different body-fn return shapes.
    (doseq [ret-val [:some-keyword nil {} [] :already-implemented]]
      (let [err (java.io.StringWriter.)]
        (binding [*err* err]
          (session/with-session {} (constantly ret-val)))
        (is (not (re-find #"WARN" (str err)))
            (str "no WARN for return value " ret-val " without explicit workdir"))))))

;------------------------------------------------------------------------------ Layer 1

;; ---------------------------------------------------------------------------
;; Case 4 — run-session: MCP absent + worktree present → {:artifact nil}, no ERROR
(deftest ^{:stratum 1} with-session-artifact-nil-no-error-when-mcp-absent-worktree-present-test
  (testing "returns {:artifact nil} without ERROR when MCP artifact absent but worktree artifact exists"
    (let [workdir       (make-temp-workdir)
          context       {:execution/worktree-path workdir}
          stderr-output (java.io.StringWriter.)
          result        (atom nil)]
      (try
        (binding [*err* stderr-output]
          ;; body-fn writes plan.edn into the worktree but no MCP artifact
          (reset! result (session/with-session context
                           (fn [_session] (write-plan-edn! workdir) :noop))))
        (let [output (str stderr-output)]
          (is (nil? (:artifact @result))
              ":artifact should be nil — MCP artifact was not written by body-fn")
          (is (not (re-find #"ERROR" output))
              "Must NOT emit ERROR when MCP artifact absent but worktree artifact present")
          ;; Worktree-promoted artifact must be populated
          (is (some? (get-in @result [:worktree-artifacts :plan]))
              "Worktree artifacts should capture the plan.edn the session wrote"))
        (finally
          (cleanup-dir! workdir))))))

(deftest ^{:stratum 1} with-session-no-warn-when-worktree-artifact-present-test
  (testing "with-session does NOT emit 'no artifact found' WARN when worktree artifact exists"
    (let [workdir       (make-temp-workdir)
          context       {:execution/worktree-path workdir}
          stderr-output (java.io.StringWriter.)]
      (try
        (binding [*err* stderr-output]
          (session/with-session context
            (fn [_session] (write-plan-edn! workdir) :noop)))
        (let [output (str stderr-output)]
          (is (not (re-find #"WARN.*no artifact found" output))
              "Should NOT emit 'no artifact found' WARN when worktree artifact exists"))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 5 — with-session: WARN only when both channels empty
(deftest ^{:stratum 1} with-session-warn-when-both-absent-test
  (testing "with-session emits WARN when the MCP artifact is absent and the session wrote no role file"
    ;; Isolated temp dir so we never accidentally pick up real .miniforge/*.edn
    ;; files from the repo root.
    ;; A role file from before the session is not this session's artifact:
    ;; it is neither collected nor counted as written.
    (let [workdir       (make-temp-workdir)
          _             (write-plan-edn! workdir)
          context       {:execution/worktree-path workdir}
          stderr-output (java.io.StringWriter.)]
      (try
        (let [result (binding [*err* stderr-output]
                       (session/with-session context (fn [_session] :noop)))]
          (is (= {} (:worktree-artifacts result)) "the plan.edn from before the session is not collected"))
        (let [output (str stderr-output)]
          (is (re-find #"WARN: no artifact found after session" output)
              "Should emit the :warn/no-artifact-found diagnostic when neither artifact source produced a result")
          (is (re-find #"checked MCP path" output)
              "Diagnostic must mention what was checked so post-mortem readers can trace the miss")
          (is (re-find #"roles: plan, implement, verify, review, release" output)
              "Diagnostic must enumerate the worktree role files probed, not imply a single path")
          (is (not (re-find #"ERROR" output))
              "Must use WARN level, not ERROR, for empty-artifact diagnostic"))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 6 — Simulated planner write: body-fn writes plan.edn → no ERROR output
(deftest ^{:stratum 1} simulated-planner-plan-edn-write-no-error-test
  (testing "body-fn writing .miniforge/plan.edn (planner Write-tool path) produces no ERROR"
    ;; This simulates what the planner agent does: it receives a session from
    ;; with-session, writes plan.edn to the worktree via the Write tool, then
    ;; returns. The runtime's run-session picks up the worktree artifact via
    ;; read-worktree-artifact and must not emit any ERROR line to stderr.
    (let [workdir       (make-temp-workdir)
          context       {:execution/worktree-path workdir}
          stderr-output (java.io.StringWriter.)
          result        (atom nil)]
      (try
        (binding [*err* stderr-output]
          (reset! result (session/with-session context
                                               (make-simulated-planner-body workdir "sim-plan"))))
        (let [output (str stderr-output)]
          (is (not (re-find #"ERROR" output))
              "Planner writing plan.edn via worktree must not produce any ERROR output")
          ;; Verify the plan was picked up from the worktree
          (is (some? (get-in @result [:worktree-artifacts :plan]))
              "Worktree artifacts should contain the plan written by the simulated planner")
          ;; MCP artifact was not used, so :artifact should be nil
          (is (nil? (:artifact @result))
              "MCP artifact channel was unused — :artifact should be nil, not an error"))
        (finally
          (cleanup-dir! workdir))))))

(deftest ^{:stratum 1} simulated-planner-no-warn-when-plan-written-test
  (testing "no 'no artifact found' WARN when planner writes plan.edn during session"
    (let [workdir       (make-temp-workdir)
          context       {:execution/worktree-path workdir}
          stderr-output (java.io.StringWriter.)]
      (try
        (binding [*err* stderr-output]
          (session/with-session context (make-simulated-planner-body workdir "p")))
        (let [output (str stderr-output)]
          (is (not (re-find #"no artifact found" output))
              "No 'no artifact found' message when plan.edn was written during session"))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 1: valid worktree artifact (:plan key populated), nil MCP → no WARN
(deftest ^{:stratum 1} with-session-no-warn-when-plan-key-populated-mcp-nil-test
  (testing "no WARN when worktree has :plan key and MCP artifact is absent"
    ;; Container-promotion path: agent wrote .miniforge/plan.edn (with :plan/id
    ;; populated) but never called MCP submit_artifact. The run-session path
    ;; MUST treat a populated worktree-artifact as a successful delivery and
    ;; suppress :warn/no-artifact-found entirely.
    (let [workdir (make-temp-workdir)
          ctx     {:execution/worktree-path workdir}
          err     (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (let [result (session/with-session ctx (fn [_session]
                                                   (write-plan-edn! workdir)
                                                   :plan-delivered))]
            (is (= :plan-delivered (:llm-result result))
                "body-fn return value must be preserved")
            (is (map? (get-in result [:worktree-artifacts :plan]))
                ":plan key must be populated from the worktree scan")
            (is (some? (get-in result [:worktree-artifacts :plan :plan/id]))
                ":plan/id must be present after UUID parse-through")
            (is (nil? (:artifact result))
                "MCP artifact must be nil — no MCP submission occurred")
            (is (not (re-find #"WARN.*no artifact found" (str err)))
                ":warn/no-artifact-found must be suppressed when worktree :plan key is populated")
            (is (not (re-find #"WARN" (str err)))
                "no WARN of any kind expected when worktree artifact covers the miss")))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 3: worktree artifact fails to parse → parse WARN emitted,
;;          :warn/no-artifact-found NOT emitted
(deftest ^{:stratum 1} with-session-parse-warn-not-no-artifact-warn-when-malformed-edn-test
  (testing ":warn/worktree-artifact-parse fires but :warn/no-artifact-found is suppressed when file exists but is malformed"
    ;; If the agent wrote plan.edn but it contains invalid EDN, the parse
    ;; WARN is the correct single diagnostic. :warn/no-artifact-found must
    ;; be suppressed because the file DID exist — the problem is content,
    ;; not absence.
    (let [workdir (make-temp-workdir)
          mf-dir  (io/file workdir ".miniforge")
          _       (.mkdirs mf-dir)
          ctx     {:execution/worktree-path workdir}
          err     (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (session/with-session ctx
            (fn [_session]
              (spit (io/file mf-dir "plan.edn") "{{{not valid edn at all")
              :malformed)))
        (let [output (str err)]
          (is (re-find #"failed to parse worktree artifact" output)
              ":warn/worktree-artifact-parse must fire to alert on the malformed file")
          (is (not (re-find #"no artifact found after session" output))
              ":warn/no-artifact-found must NOT fire when the file existed — parse WARN covers it")
          (is (not (re-find #"ERROR" output))
              "ERROR must never appear — the issue is a WARN-level parse failure"))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 4: both MCP artifact and worktree artifact present → no WARN
(deftest ^{:stratum 1} with-session-no-warn-when-both-mcp-and-worktree-present-test
  (testing "no WARN when both MCP artifact and worktree artifact are present"
    ;; Belt-and-suspenders case: agent called both MCP submit_artifact AND
    ;; wrote .miniforge/plan.edn. No warning should fire — both channels
    ;; delivered work product. Specifically verifies the WARN gate correctly
    ;; checks `(nil? artifact)` and short-circuits when MCP is present.
    (let [workdir (make-temp-workdir)
          ctx     {:execution/worktree-path workdir}
          err     (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (let [result (session/with-session ctx
                         (fn [sess]
                           (write-plan-edn! workdir)
                           ;; Simulate MCP submit_artifact being called
                           (spit (:artifact-path sess)
                                 "{:code/id \"550e8400-e29b-41d4-a716-446655440000\" :code/summary \"both channels\"}")
                           :both-present))]
            (is (= :both-present (:llm-result result))
                "body-fn return value must be preserved")
            (is (map? (:artifact result))
                "MCP artifact must be read when present")
            (is (map? (get-in result [:worktree-artifacts :plan]))
                ":plan key must be populated from the worktree scan")
            (is (not (re-find #"WARN" (str err)))
                "no WARN of any kind when both channels delivered")))
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 6: already-satisfied plan response → no false ERROR in output
(deftest ^{:stratum 1} with-session-no-error-for-already-implemented-response-test
  (testing "no false ERROR when agent writes :already-implemented response to worktree"
    ;; The implementer writes {:status :already-implemented :summary \"...\"}
    ;; to .miniforge/implement.edn when the work is already done. This is a
    ;; valid successful artifact. run-session must treat it as a populated
    ;; worktree-artifact and suppress :warn/no-artifact-found, and under no
    ;; circumstance emit ERROR-level output for this success case.
    (let [workdir (make-temp-workdir)
          mf-dir  (io/file workdir ".miniforge")
          ctx     {:execution/worktree-path workdir}
          err     (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (let [result (session/with-session ctx
                         (fn [_session]
                           (.mkdirs mf-dir)
                           (spit (io/file mf-dir "implement.edn")
                                 (pr-str {:status   :already-implemented
                                          :summary  "All acceptance criteria already met"}))
                           :already-impl))]
            (is (= :already-impl (:llm-result result))
                "body-fn return must be preserved for already-implemented case")
            (is (map? (get-in result [:worktree-artifacts :implement]))
                ":implement key must be populated from the worktree scan")
            (is (= :already-implemented
                   (get-in result [:worktree-artifacts :implement :status]))
                ":status :already-implemented must survive the EDN round-trip")
            (is (not (re-find #"ERROR" (str err)))
                "ERROR must never be emitted for an already-implemented response")
            (is (not (re-find #"no artifact found after session" (str err)))
                ":warn/no-artifact-found must be suppressed when implement.edn is present")))
        (finally
          (cleanup-dir! workdir)))))

  (testing "already-implemented with no MCP artifact does not emit no-artifact WARN"
    ;; Regression guard: the old code path surfaced :warn/no-artifact-found
    ;; (perceived as ERROR by operators) even when the agent wrote a valid
    ;; already-implemented response. Verify the fix holds for this exact shape.
    (let [workdir (make-temp-workdir)
          mf-dir  (io/file workdir ".miniforge")
          _       (.mkdirs mf-dir)
          ctx     {:execution/worktree-path workdir}
          err     (java.io.StringWriter.)]
      (try
        (binding [*err* err]
          (session/with-session ctx
            (fn [_session]
              (spit (io/file mf-dir "plan.edn")
                    (pr-str {:status  :already-implemented
                             :plan/id "550e8400-e29b-41d4-a716-446655440000"
                             :summary "Plan already satisfied"}))
              :already-plan)))
        (is (not (re-find #"no artifact found" (str err)))
            "no-artifact WARN must not fire when plan.edn contains already-implemented status")
        (is (not (re-find #"ERROR" (str err)))
            "no ERROR output for already-implemented plan response")
        (finally
          (cleanup-dir! workdir))))))

;; ---------------------------------------------------------------------------
;; Case 7: a role file an earlier session left is not this session's output
(deftest ^{:stratum 1} with-session-leaves-out-an-earlier-sessions-role-file-test
  (testing "an implement.edn the session did not write is not in :worktree-artifacts"
    ;; `.miniforge/` is gitignored, so an earlier round's implement.edn is
    ;; still on disk when the next round's session starts. A call that
    ;; writes nothing must not return it as this round's output.
    (let [workdir (make-temp-workdir)
          f       (io/file workdir ".miniforge" "implement.edn")
          ctx     {:execution/worktree-path workdir}]
      (try
        (.mkdirs (.getParentFile f))
        (spit f (pr-str {:status :already-implemented :summary "earlier round"}))
        (let [err    (java.io.StringWriter.)
              result (binding [*err* err]
                       (session/with-session ctx (constantly :wrote-nothing)))]
          (is (= :wrote-nothing (:llm-result result)))
          (is (not (contains? (:worktree-artifacts result) :implement))
              "the earlier round's implement.edn must not be reported as this session's")
          (is (re-find #"no artifact found after session" (str err))
              "a session that wrote nothing is warned about, whatever an earlier session left"))
        (finally
          (cleanup-dir! workdir)))))

  (testing "an unchanged role file whose created-at does not parse is not reported"
    ;; An instant-shaped `created-at` without a zone does not parse, and
    ;; each parse reads it as the current time, so two parses of the same
    ;; file differ. The session's writes are found by raw content.
    (let [workdir (make-temp-workdir)
          f       (io/file workdir ".miniforge" "implement.edn")
          ctx     {:execution/worktree-path workdir}]
      (try
        (.mkdirs (.getParentFile f))
        (spit f (pr-str {:status          :already-implemented
                         :summary         "earlier round"
                         :code/created-at "2026-12-14T02:25:00"}))
        (let [result (binding [*err* (java.io.StringWriter.)]
                       (session/with-session ctx
                         (fn [_session]
                           (Thread/sleep 5)
                           :wrote-nothing)))]
          (is (not (contains? (:worktree-artifacts result) :implement))
              "an unchanged file must not read as written because its parse differs"))
        (finally
          (cleanup-dir! workdir)))))

  (testing "a role-file path that cannot be read does not stop the session"
    ;; The baseline read runs before the body. A directory where
    ;; implement.edn belongs cannot be read; the session still runs, the
    ;; role is left out, and the failed read is logged.
    (let [workdir (make-temp-workdir)
          f       (io/file workdir ".miniforge" "implement.edn")
          ctx     {:execution/worktree-path workdir}
          ran?    (atom false)
          err     (java.io.StringWriter.)]
      (try
        (.mkdirs f)
        (let [result (binding [*err* err]
                       (session/with-session ctx (fn [_session] (reset! ran? true) :wrote-nothing)))]
          (is (true? @ran?) "the session body ran")
          (is (= :wrote-nothing (:llm-result result)))
          (is (not (contains? (:worktree-artifacts result) :implement)))
          (is (str/includes? (str err) "WARN: could not read role file")
              "the failed read is logged"))
        (finally
          (cleanup-dir! workdir)))))

  (testing "a role file in a .miniforge/ that cannot be searched is not the session's"
    ;; File.exists is false for a file in a directory without search
    ;; permission. Read as missing, an earlier session's implement.edn
    ;; would count as written once the directory could be searched again.
    ;; A .miniforge that is a plain file cannot be searched by any user,
    ;; root included, so the session body puts the earlier session's
    ;; directory in its place.
    (let [workdir (make-temp-workdir)
          earlier (make-temp-workdir)
          dir     (io/file workdir ".miniforge")
          parked  (io/file earlier ".miniforge")
          f       (io/file dir "implement.edn")
          ctx     {:execution/worktree-path workdir}
          unpark! (fn [_session]
                    (io/delete-file dir)
                    (Files/move (.toPath parked) (.toPath dir) (make-array CopyOption 0))
                    :wrote-nothing)
          err     (java.io.StringWriter.)]
      (try
        (.mkdirs parked)
        (spit (io/file parked "implement.edn") "{:code/summary \"an earlier session's\" :code/files []}")
        (spit dir "")
        (is (not (.exists f)) "File.exists reads the role file as missing")
        (let [result (binding [*err* err]
                       (session/with-session ctx unpark!))]
          (is (.exists f) "the session body put the earlier session's file in place")
          (is (not (contains? (:worktree-artifacts result) :implement))
              "without a baseline, the unchanged file is not the session's output")
          (is (str/includes? (str err) "WARN: could not read role file")
              "the failed read is logged"))
        (finally
          (cleanup-dir! workdir)
          (cleanup-dir! earlier)))))

  (testing "a role file the session rewrites is reported with its new content"
    (let [workdir (make-temp-workdir)
          f       (io/file workdir ".miniforge" "implement.edn")
          ctx     {:execution/worktree-path workdir}]
      (try
        (.mkdirs (.getParentFile f))
        (spit f (pr-str {:status :already-implemented :summary "earlier round"}))
        (let [result (binding [*err* (java.io.StringWriter.)]
                       (session/with-session ctx
                         (fn [_session]
                           (spit f (pr-str {:status :already-implemented :summary "this round"}))
                           :rewrote)))]
          (is (= "this round" (get-in result [:worktree-artifacts :implement :summary]))
              "a role file the session changed is this session's output"))
        (finally
          (cleanup-dir! workdir))))))
