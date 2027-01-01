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
(ns ai.miniforge.evidence-bundle.interface
  "API surface class 1: in-process evidence operations using EDN values.
   Handles evidence collection, storage, and provenance tracing per N6 spec."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.evidence-bundle.artifact-material :as artifact-material]
   [ai.miniforge.evidence-bundle.boundary.artifact-material :as material-boundary]
   [ai.miniforge.evidence-bundle.canonical-validation :as canonical]
   [ai.miniforge.evidence-bundle.chain-evidence :as chain-evidence]
   [ai.miniforge.evidence-bundle.collector :as collector]
   [ai.miniforge.evidence-bundle.edn-codec :as edn-codec]
   [ai.miniforge.evidence-bundle.edn-file :as edn-file]
   [ai.miniforge.evidence-bundle.extraction :as extraction]
   [ai.miniforge.evidence-bundle.extraction-bulk :as extraction-bulk]
   [ai.miniforge.evidence-bundle.opsv-assembly :as opsv-assembly]
   [ai.miniforge.evidence-bundle.opsv-finalization :as opsv-finalization]
   [ai.miniforge.evidence-bundle.interface.opsv-policy :as opsv-policy]
   [ai.miniforge.evidence-bundle.opsv-run-detail :as run-detail]
   [ai.miniforge.evidence-bundle.opsv-sealed-validation :as opsv-sealed-validation]
   [ai.miniforge.evidence-bundle.opsv-sealed-restoration :as opsv-sealed-restoration]
   [ai.miniforge.evidence-bundle.publication-validation :as publication-validation]
   [ai.miniforge.evidence-bundle.schema :as schema]
   [ai.miniforge.evidence-bundle.schema.compliance :as compliance]
   [ai.miniforge.evidence-bundle.schema.domain :as domain]
   [ai.miniforge.evidence-bundle.schema.opsv :as opsv-schema]
   [ai.miniforge.evidence-bundle.interface.protocols.evidence-bundle :as p]
   [ai.miniforge.evidence-bundle.protocols.records.evidence-bundle :as records]
   [ai.miniforge.redaction.interface :as redaction]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} prepare-artifact-content
  "Scan and redact finite content before hashing or storing an artifact.
   Returns protected :artifact/content and :artifact/metadata compliance fields,
   or a value-free anomaly for unsupported content. This does not seal a bundle
   or authorize use of the reporting copy as an execution/recovery contract."
  [content]
  (material-boundary/prepare content))

(defn ^{:stratum 0} valid-protected-artifact-content?
  "Verify protected content and its original bound compliance metadata without rescanning away historical findings.
   This validates reporting material only; its immutable identity and run binding are the producer's responsibility."
  [value]
  (and (redaction/supported? value)
       (m/validate artifact-material/Content value)
       (artifact-material/protected? value)))

(def ^{:stratum 0} OpsvEvidence
  "Canonical N6 section 2.8 OPSV evidence schema."
  opsv-schema/OpsvEvidence)

(defn ^{:stratum 0} create-opsv-assembly-store
  "Create a run-scoped store for OPSV evidence assembly records."
  []
  (opsv-assembly/create-store))

(defn ^{:stratum 0} restore-opsv-assembly-store
  "Restore a run-scoped store from a durable OPSV assembly record."
  [assembly]
  (opsv-assembly/restore-store assembly))

(defn ^{:stratum 0} allocate-opsv-assembly!
  "Preallocate an evidence bundle identifier before the first OPSV event."
  [store workflow-id]
  (opsv-assembly/allocate! store workflow-id))

(defn ^{:stratum 0} accumulate-opsv-evidence!
  "Accumulate references from canonical OPSV evidence or evidence fragments."
  [store bundle-id material]
  (opsv-assembly/accumulate! store bundle-id material))

(defn ^{:stratum 0} get-opsv-assembly
  "Retrieve an active or finalized OPSV assembly record."
  [store bundle-id]
  (opsv-assembly/get-assembly store bundle-id))

(defn ^{:stratum 0} finalize-opsv-evidence!
  "Finalize an OPSV assembly exactly once as an immutable N6 bundle."
  [store bundle-id base-bundle evidence available-artifact-ids]
  (opsv-finalization/finalize! store bundle-id base-bundle evidence
                               available-artifact-ids))

(defn ^{:stratum 0} restore-finalized-opsv-bundle!
  "Adopt an existing verified seal into its matching assembly without resealing."
  [store bundle available-artifact-ids]
  (opsv-sealed-restoration/restore! store bundle available-artifact-ids))

(defn ^{:stratum 0} valid-finalized-opsv-bundle?
  "Read-only seal and assembly-reference validation; never reseals or mutates evidence."
  [assembly bundle available-artifact-ids]
  (opsv-sealed-validation/valid-with-exception-handling? assembly bundle available-artifact-ids))

;; Protocol re-exports
(def ^{:stratum 0} EvidenceBundle
  "Protocol for creating, storing, and querying evidence bundles.
   Methods: create-bundle, get-bundle, get-bundle-by-workflow,
   query-bundles, validate-bundle, export-bundle.
   Implemented by the manager returned from create-evidence-manager."
  p/EvidenceBundle)

(def ^{:stratum 0} ProvenanceTracer
  "Protocol for tracing artifact provenance chains.
   Methods: query-provenance, trace-artifact-chain, query-intent-mismatches.
   Implemented by the manager returned from create-evidence-manager."
  p/ProvenanceTracer)

(def ^{:stratum 0} SemanticValidator
  "Protocol for semantic intent validation.
   Methods: validate-intent, analyze-terraform-plan, analyze-kubernetes-manifest.
   Implemented by the manager returned from create-evidence-manager."
  p/SemanticValidator)

;; Evidence Bundle Manager Creation
(defn ^{:stratum 0} create-evidence-manager
  "Create an evidence bundle manager.

   Options:
   - :artifact-store - Artifact store instance (required)
   - :logger - Optional logger instance

   The evidence manager implements three protocols:
   - EvidenceBundle: Create and query evidence bundles
   - ProvenanceTracer: Trace artifact provenance chains
   - SemanticValidator: Validate intent vs. implementation

   Example:
     (def artifact-store (artifact/create-store))
     (def evidence-mgr (create-evidence-manager {:artifact-store artifact-store}))"
  [opts]
  (records/create-evidence-bundle-manager opts))

;; Evidence Bundle Operations
(defn ^{:stratum 0} create-bundle
  "Create an evidence bundle for a completed workflow.

   Arguments:
   - manager: Evidence manager instance
   - workflow-id: UUID of the workflow
   - opts: Map with:
     - :workflow-state - Current workflow state (required)
     - :intent - Intent declaration (optional, extracted from workflow-state if not provided)
     - :semantic-validation - Pre-computed semantic validation (optional)
     - :policy-checks - Policy check results (optional)
     - :outcome - Workflow outcome (optional)

   Returns evidence bundle map with :evidence-bundle/id.

   Example:
     (create-bundle manager workflow-id {:workflow-state state})"
  [manager workflow-id opts]
  (p/create-bundle manager workflow-id opts))

(defn ^{:stratum 0} get-bundle
  "Retrieve an evidence bundle by ID.
   Returns evidence bundle map or nil if not found."
  [manager bundle-id]
  (p/get-bundle manager bundle-id))

(defn ^{:stratum 0} get-bundle-by-workflow
  "Retrieve evidence bundle for a specific workflow.
   Returns evidence bundle map or nil if not found."
  [manager workflow-id]
  (p/get-bundle-by-workflow manager workflow-id))

(defn ^{:stratum 0} query-bundles
  "Query evidence bundles by criteria.

   Criteria options:
   - :time-range [start-inst end-inst] - Filter by creation time
   - :intent-type keyword - Filter by intent type (:import, :create, etc.)
   - :status boolean - Filter by success/failure

   Returns vector of evidence bundles.

   Example:
     (query-bundles manager {:intent-type :import})
     (query-bundles manager {:time-range [start end]})"
  [manager criteria]
  (p/query-bundles manager criteria))

(defn ^{:stratum 0} validate-bundle
  "Legacy required-field and intent validation; does not check canonical integrity.
   Use validate-canonical-bundle for published evidence.
   Returns {:valid? bool :errors [...]}"
  [manager bundle]
  (p/validate-bundle manager bundle))

(defn ^{:stratum 0} validate-canonical-bundle
  "Validate portable N6 schema, intent, outcome, policy checks and optional OPSV.
   A declared content hash must match. Base bundles may omit the content hash.
   Returns {:valid? bool :errors [...]}; does not establish authenticity."
  [bundle]
  (canonical/validate-with-exception-handling bundle))

(defn ^{:stratum 0} validate-published-bundle
  "Validate canonical domain values and a required complete N6 seal. No authenticity claim."
  [bundle]
  (publication-validation/validate bundle))

(def ^{:stratum 0} opsv-policy-state
  "Project a sealed N6 OPSV bundle into a run-scoped read model, or nil when
   evidence is absent, invalid, or missing declared artifact links. Candidate
   rows preserve the N6 proposal and add :policy-candidate/status. Only a sole
   candidate inherits the run verdict. :policy-state/current is :unknown:
   this query does not observe deployment, establish authenticity, or grant authority."
  opsv-policy/run-state)

(def ^{:stratum 0} opsv-run-services
  "List distinct, sorted service names available to policy lookup for a sealed
   run and its finite positioned replay. Missing or conflicting targets return
   nil. Supply an authorized source for the entire run. Names identify plan
   targets, not repository names, deployment observations or permissions."
  opsv-policy/run-services)

(def ^{:stratum 0} opsv-service-policy-state
  "Scope the sealed run view to a service using its linked N3 planned event.
   Supply finite positioned replay events from the authorized run. Missing or
   conflicting targets return nil. Multi-service runs have no per-service
   verdict. Verified does not mean deployed; current remains unknown.
   This query makes no authenticity or authority claim."
  opsv-policy/service-state)

(defn ^{:stratum 0} opsv-service-run-detail
  "Return service policy labels and separate run-level verification and links,
   or nil under the same conditions as opsv-service-policy-state. Supply a
   sealed bundle and finite positioned events from an authorized source.
   Link IDs do not prove availability, event order, or deployment."
  [service bundle events]
  (when-let [state (opsv-policy/service-state service bundle events)]
    (run-detail/project state (:evidence/opsv bundle))))

(defn ^{:stratum 0} export-bundle
  "Export a valid, sealed evidence bundle to canonical EDN.
   Unsealed create-bundle values must be finalized before export.

   Arguments:
   - manager: Evidence manager instance
   - bundle-id: UUID of the bundle to export
   - output-path: Path to output file

   Returns true on success. Invalid, unsealed or missing evidence returns false
   without touching the destination; filesystem errors also return false.

   Example:
     (export-bundle manager bundle-id \"/tmp/evidence.edn\")"
  [manager bundle-id output-path]
  (p/export-bundle manager bundle-id output-path))

(defn ^{:stratum 0} encode-bundle-edn
  "Serialize an already-validated bundle in its canonical N6 EDN form."
  [bundle]
  (edn-codec/encode bundle))

(defn ^{:stratum 0} decode-bundle-edn
  "Read one bounded EDN form preserving instant precision; nil on malformed input.
   Validate the resulting bundle before presentation or export."
  [text]
  (edn-codec/decode-with-exception-handling text))

(defn ^{:stratum 0} read-bundle-edn
  "Read at most 16 MiB of UTF-8 file input; nil on oversize or malformed input.
   Validate the resulting bundle before presentation or export."
  [file]
  (edn-file/read-with-exception-handling file))

;; Provenance Tracing
(defn ^{:stratum 0} query-provenance
  "Get full provenance for an artifact.

   Returns map with:
   - :artifact - The artifact itself
   - :workflow-id - Workflow that created it
   - :original-intent - Intent from workflow
   - :created-by-phase - Phase that created artifact
   - :created-by-agent - Agent that created artifact
   - :created-at - Creation timestamp
   - :source-artifacts - Input artifacts
   - :full-evidence-bundle - Complete evidence bundle

   Example:
     (query-provenance manager artifact-id)"
  [manager artifact-id]
  (p/query-provenance manager artifact-id))

(defn ^{:stratum 0} trace-artifact-chain
  "Trace complete artifact chain for a workflow.

   Returns map with:
   - :intent - Original intent
   - :chain - Vector of phase steps with artifacts
   - :outcome - Final outcome

   Example:
     (trace-artifact-chain manager workflow-id)"
  [manager workflow-id]
  (p/trace-artifact-chain manager workflow-id))

(defn ^{:stratum 0} query-intent-mismatches
  "Find workflows where declared intent != actual behavior.

   Options:
   - :time-range [start end] - Filter by time range

   Returns vector of mismatch records with:
   - :workflow-id
   - :declared-intent
   - :actual-behavior
   - :violation-details

   Example:
     (query-intent-mismatches manager {})
     (query-intent-mismatches manager {:time-range [start end]})"
  [manager opts]
  (p/query-intent-mismatches manager opts))

;; Semantic Validation
(defn ^{:stratum 0} validate-intent
  "Validate implementation matches declared intent.

   Arguments:
   - manager: Evidence manager instance
   - intent: Intent map with :intent/type
   - implementation-artifacts: Vector of artifacts from implement phase

   Returns map with:
   - :passed? - Whether validation passed
   - :violations - Vector of violations (if any)
   - :semantic-validation/* - Detailed validation results

   Example:
     (validate-intent manager intent artifacts)"
  [manager intent implementation-artifacts]
  (p/validate-intent manager intent implementation-artifacts))

(defn ^{:stratum 0} analyze-terraform-plan
  "Analyze Terraform plan for resource changes.

   Returns map with:
   - :creates - Number of resources created
   - :updates - Number of resources updated
   - :destroys - Number of resources destroyed

   Example:
     (analyze-terraform-plan manager plan-artifact)"
  [manager plan-artifact]
  (p/analyze-terraform-plan manager plan-artifact))

(defn ^{:stratum 0} analyze-kubernetes-manifest
  "Analyze Kubernetes manifest for resource changes.

   Returns map with:
   - :creates - Number of resources created
   - :updates - Number of resources updated
   - :destroys - Number of resources destroyed

   Example:
     (analyze-kubernetes-manifest manager manifest-artifact)"
  [manager manifest-artifact]
  (p/analyze-kubernetes-manifest manager manifest-artifact))

;; Evidence Collection Helpers
(defn ^{:stratum 0} extract-intent
  "Extract intent from workflow specification.
   Returns intent evidence map per N6 spec.

   Example:
     (extract-intent {:intent/type :import :description \"Import RDS\"})"
  [workflow-spec]
  (collector/extract-intent workflow-spec))

(defn ^{:stratum 0} assemble-evidence-bundle
  "Assemble complete evidence bundle from workflow state.

   This is a convenience function that combines all evidence collection steps.
   Use create-bundle for storage.

   Arguments:
   - workflow-id: UUID of the workflow
   - workflow-state: Current workflow state
   - artifact-store: Artifact store instance

   Compliance defaults (data-classification :internal, 90-day retention, no PII)
   are applied automatically. Override via a :compliance map on the workflow-spec
   or the optional opts argument:

     (assemble-evidence-bundle wf-id state store
       {:compliance {:evidence/data-classification :confidential
                     :evidence/contains-pii? true
                     :evidence/retention-policy {:retain-days 365}}})

   :evidence/retention-policy overrides merge one level deep — supply only the
   keys you need to change.

   Returns evidence bundle map (not yet stored)."
  [workflow-id workflow-state artifact-store & [opts]]
  (collector/assemble-evidence-bundle workflow-id workflow-state artifact-store opts))

(defn ^{:stratum 0} append-access-log-entry
  "Append an access log entry to the bundle's :evidence/access-log.
   Stamps :access-log/timestamp on the entry when absent.
   Append-only contract: existing entries are never removed or mutated.
   Returns the updated bundle.

   Entry map should include at minimum:
   - :access-log/principal  string  — identity of the accessor
   - :access-log/action     keyword — e.g. :read, :export, :validate

   Example:
     (append-access-log-entry bundle
       {:access-log/principal \"alice@example.com\"
        :access-log/action    :read})"
  [bundle entry]
  (collector/append-access-log-entry bundle entry))

(defn ^{:stratum 0} auto-collect-evidence
  "Automatically collect evidence when workflow reaches terminal state.

   This function checks if the workflow is complete/failed and automatically
   assembles the evidence bundle if ready.

   Returns evidence bundle or nil if not ready.

   Example:
     (when-let [bundle (auto-collect-evidence workflow-id state artifact-store)]
       (create-bundle manager workflow-id {:workflow-state state}))"
  [workflow-id workflow-state artifact-store]
  (collector/auto-collect-evidence workflow-id workflow-state artifact-store))

;; Content Hashing
(defn ^{:stratum 0} content-hash
  "Compute SHA-256 digest of artifact content.
   Returns hex-encoded hash string.

   Delegates to the content-hash component, which uses canonical EDN
   (sorted map keys) so that logically equal data produces equal hashes
   regardless of insertion order.

   Example:
     (content-hash {:type :terraform-plan :body \"resource ...\"})
     ;; => \"a3f2b7c9...\" (64-char hex string)"
  [content]
  (content-hash/content-hash content))

;; Chain Evidence
(defn ^{:stratum 0} create-chain-evidence
  "Project a run-chain result into chain evidence, retaining admitted identity/snapshot and child UUIDs.
   Admitted results retain canonical :chain/* identity alongside compatible definition-only aliases.
   Observed summary count is separate from declared :chain/step-count. Upstream anomalies pass through unchanged.
   Reporting fields and the projected snapshot are redacted; this projection does not authorize recovery."
  [chain-def chain-result & [opts]]
  (if (anomaly/any-anomaly? chain-result) chain-result
      (chain-evidence/create-chain-evidence chain-def chain-result opts)))

(defn ^{:stratum 0} summarize-step
  "Create a summary of a single chain step."
  [step-result step-index]
  (chain-evidence/summarize-step step-result step-index))

(defn ^{:stratum 0} aggregate-metrics
  "Aggregate metrics across chain step results."
  [step-results]
  (chain-evidence/aggregate-metrics step-results))

;; Schema Exports
(def ^{:stratum 0} intent-types
  "Valid intent types per N6 spec."
  domain/intent-types)

(def ^{:stratum 0} semantic-validation-rules
  "Validation rules per N6 section 2.4.1."
  domain/semantic-validation-rules)

(def ^{:stratum 0} data-classifications
  "Valid data classification levels for evidence bundles.
   Members: :public :internal :confidential :restricted."
  compliance/data-classifications)

(def ^{:stratum 0} regulatory-tag-values
  "Regulatory frameworks that may apply to an evidence bundle.
   Members: :gdpr :hipaa :sox :pci."
  compliance/regulatory-tag-values)

(def ^{:stratum 0} default-retention-days
  "Default retention period for evidence bundles — 90 days.
   Callers can override per-bundle retention through :evidence/retention-policy
   in workflow-spec or opts compliance metadata."
  compliance/default-retention-days)

(def ^{:stratum 0} default-data-classification
  "Default data classification for new evidence bundles — :internal.
   Operators must explicitly assign :public, :confidential, or :restricted."
  compliance/default-data-classification)

(defn ^{:stratum 0} create-evidence-template
  "Create an empty evidence bundle template.
   Useful for testing or manual bundle construction."
  []
  (schema/create-evidence-bundle-template))

;; Artifact Extraction
(defn ^{:stratum 0} extract-file
  "Extract a single file from artifact and write to disk.

   File map should contain:
   - :path - File path to write
   - :content - File content
   - :action - One of :create, :modify, or :delete

   Returns map with operation result.

   Example:
     (extract-file {:path \"src/foo.clj\"
                    :content \"(ns foo)\"
                    :action :create})"
  [file-map]
  (extraction/extract-file file-map))

(defn ^{:stratum 0} extract-files
  "Extract multiple files from artifact and write to disk.

   Artifact should be a map containing:
   - :code/files - Vector of file maps

   Returns map with extraction results including:
   - :total - Total files processed
   - :successful - Successful operations
   - :failed - Failed operations
   - :results - Vector of individual results

   Example:
     (extract-files {:code/files [{:path \"src/foo.clj\"
                                   :content \"(ns foo)\"
                                   :action :create}]})"
  [artifact]
  (extraction-bulk/extract-files artifact))

(defn ^{:stratum 0} load-artifact
  "Load artifact from an EDN file.

   Arguments:
   - artifact-path: Path to EDN file

   Returns artifact map.

   Example:
     (load-artifact \"/tmp/artifact.edn\")"
  [artifact-path]
  (extraction/load-artifact artifact-path))

(defn ^{:stratum 0} extract-artifact-from-file
  "Load artifact from file and extract all files to disk.

   Convenience function combining load-artifact and extract-files.

   Arguments:
   - artifact-path: Path to EDN file

   Returns extraction results.

   Example:
     (extract-artifact-from-file \"/tmp/artifact.edn\")"
  [artifact-path]
  (extraction-bulk/extract-artifact-from-file artifact-path))

(defn ^{:stratum 0} validate-artifact
  "Validate artifact structure for extraction.

   Returns map with:
   - :valid? - true if valid
   - :errors - Error messages if invalid

   Example:
     (validate-artifact {:code/files [...]})"
  [artifact]
  (extraction/validate-artifact artifact))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[ai.miniforge.artifact.interface :as artifact])

  ;; Create artifact store and evidence manager
  (def artifact-store (artifact/create-transit-store))
  (def evidence-mgr (create-evidence-manager {:artifact-store artifact-store}))

  ;; Create evidence bundle for workflow
  (def workflow-state
    {:workflow/id #uuid "00000000-0000-0000-0000-000000000001"
     :workflow/status :completed
     :workflow/spec {:intent/type :import
                     :description "Import RDS instance"}
     :workflow/phases {:plan {:agent :planner
                              :artifacts []
                              :started-at (java.time.Instant/now)
                              :completed-at (java.time.Instant/now)
                              :duration-ms 1000}}})

  (def bundle (create-bundle evidence-mgr
                             (:workflow/id workflow-state)
                             {:workflow-state workflow-state}))

  ;; Query bundles
  (query-bundles evidence-mgr {:intent-type :import})
  (opsv-policy-state nil)

  ;; Trace provenance
  (def example-artifact-id #uuid "00000000-0000-0000-0000-000000000000")
  (query-provenance evidence-mgr example-artifact-id)
  (def example-workflow-id #uuid "00000000-0000-0000-0000-000000000000")
  (trace-artifact-chain evidence-mgr example-workflow-id)

  ;; Find intent mismatches
  (query-intent-mismatches evidence-mgr {})

  ;; Validate intent
  (def example-implementation-artifacts [{:artifact/type :terraform-plan}])
  (validate-intent evidence-mgr
                   {:intent/type :import}
                   example-implementation-artifacts)

  ;; Export bundle
  (def example-bundle-id #uuid "00000000-0000-0000-0000-000000000000")
  (export-bundle evidence-mgr example-bundle-id "/tmp/evidence.edn")

  :end)
