;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.failure-classifier.interface
  "Runtime classification per N1 §5.3.3. Agents cannot classify their own failures."
  (:require
   [ai.miniforge.failure-classifier.terminal :as terminal]
   [ai.miniforge.failure-classifier.taxonomy :as taxonomy]
   [ai.miniforge.failure-classifier.classifier :as classifier]))

;------------------------------------------------------------------------------ Layer 0

;; Taxonomy
(def ^{:stratum 0} failure-classes
  "The complete set of canonical failure class keywords.
   Loaded from config/failure-classifier/rules.edn — see that file for descriptions."
  taxonomy/failure-classes)

(def ^{:stratum 0} FailureClass
  "Malli schema for a failure class keyword."
  taxonomy/FailureClass)

(def ^{:stratum 0} FailureSource
  "Malli schema for a failure source keyword."
  taxonomy/FailureSource)

(def ^{:stratum 0} DependencyVendor
  "Malli schema for a dependency vendor keyword."
  taxonomy/DependencyVendor)

(def ^{:stratum 0} DependencyClass
  "Malli schema for a dependency class keyword."
  taxonomy/DependencyClass)

(def ^{:stratum 0} DependencyRetryability
  "Malli schema for a dependency retryability keyword."
  taxonomy/DependencyRetryability)

(def ^{:stratum 0} DependencyAttribution
  "Malli schema for canonical dependency attribution."
  taxonomy/DependencyAttribution)

(def ^{:stratum 0} ClassifiedFailure
  "Malli schema: [:map [:failure/class FailureClass] [:failure/message :string] ...]"
  taxonomy/ClassifiedFailure)

(def ^{:stratum 0} ClassifiedDependencyFailure
  "Malli schema for a classified failure with dependency attribution."
  taxonomy/ClassifiedDependencyFailure)

(def ^{:stratum 0} valid-failure-class?
  "Returns true if the keyword is a valid canonical failure class."
  taxonomy/valid-failure-class?)

(def ^{:stratum 0} valid-failure-source?
  "Returns true if the keyword is a valid canonical failure source."
  taxonomy/valid-failure-source?)

(def ^{:stratum 0} valid-dependency-vendor?
  "Returns true if the keyword is a known dependency vendor."
  taxonomy/valid-dependency-vendor?)

(def ^{:stratum 0} valid-dependency-class?
  "Returns true if the keyword is a valid canonical dependency class."
  taxonomy/valid-dependency-class?)

(def ^{:stratum 0} valid-dependency-retryability?
  "Returns true if the keyword is a valid dependency retryability state."
  taxonomy/valid-dependency-retryability?)

(def ^{:stratum 0} unknown-class?
  "Returns true if the failure class is :failure.class/unknown.
   Unknown failures MUST be treated as SLI incidents (N1 §5.3.3)."
  taxonomy/unknown-class?)

(def ^{:stratum 0} dependency-failure?
  "Returns true if the failure is dependency- or environment-driven."
  taxonomy/dependency-failure?)

(def ^{:stratum 0} retryable-dependency-failure?
  "Returns true if the dependency failure is safe to retry automatically."
  taxonomy/retryable-dependency-failure?)

(def ^{:stratum 0} operator-action-required?
  "Returns true if the dependency failure requires operator intervention."
  taxonomy/operator-action-required?)

(def ^{:stratum 0} make-dependency-attribution
  "Construct canonical dependency attribution."
  taxonomy/make-dependency-attribution)

(def ^{:stratum 0} make-classified-dependency-failure
  "Construct canonical classified dependency failure."
  taxonomy/make-classified-dependency-failure)

(def ^{:stratum 0} make-classified-failure
  "Construct canonical classified failure."
  taxonomy/make-classified-failure)

;; Classification
(def ^{:stratum 0} classify
  "Classify a failure into the canonical taxonomy.

   Attempts classification by:
   1. Anomaly category (most precise)
   2. Exception class name (JVM-level signal)
   3. Error message pattern matching (broadest)
   4. Falls back to :failure.class/unknown

   Arguments:
     failure-context - map with optional keys:
       :anomaly/category   - keyword from anomaly taxonomy
       :exception/class    - string, Java exception class name
       :error/message      - string, human-readable error
       :phase              - keyword, workflow phase
       :tool/id            - keyword, tool that failed

   Returns: keyword from the canonical failure class set.

   Example:
     (classify {:error/message \"Connection refused\"})
     ;; => :failure.class/external

     (classify {:anomaly/category :anomalies/timeout})
     ;; => :failure.class/timeout"
  classifier/classify-failure)

(def ^{:stratum 0} classify-exception
  "Classify a Throwable directly.

   Example:
     (classify-exception (java.net.SocketTimeoutException. \"timeout\"))
     ;; => :failure.class/timeout"
  classifier/classify-exception)

(def ^{:stratum 0} attribution
  "Return just the dependency taxonomy fields of a record, or nil for incomplete, invalid or internal facts."
  terminal/attribution)

(def ^{:stratum 0} event-options
  "Classify a failure context for a terminal event. Invalid dependency rules leave the class intact."
  terminal/event-options)

(def ^{:stratum 0} classify-record
  "Classify a failure into a canonical failure record.

   Returns either:
   - ClassifiedFailure
   - ClassifiedDependencyFailure

   Dependency attribution is added when the failure matches provider,
   platform, or user-environment patterns."
  classifier/classify-failure-record)

(def ^{:stratum 0} classify-exception-record
  "Classify a Throwable into a canonical failure record with optional
   dependency attribution."
  classifier/classify-exception-record)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (classify {:error/message "Connection refused to api.example.com"})
  ;; => :failure.class/external

  (classify {:anomaly/category :anomalies.gate/check-failed})
  ;; => :failure.class/policy

  (classify {:error/message "Something mysterious happened"})
  ;; => :failure.class/unknown

  (make-dependency-attribution
   {:failure/source :external-provider
    :failure/vendor :anthropic
    :dependency/class :rate-limit
    :dependency/retryability :retryable})
  ;; => {:failure/source :external-provider
  ;;     :failure/vendor :anthropic
  ;;     :dependency/class :rate-limit
  ;;     :dependency/retryability :retryable}

  :leave-this-here)
