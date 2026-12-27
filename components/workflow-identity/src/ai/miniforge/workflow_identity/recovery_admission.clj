;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.recovery-admission
  "Derive a governed successor solely from protected terminal recovery records."
  (:require [ai.miniforge.workflow-identity.admission :as admission]
            [ai.miniforge.workflow-identity.generation :as generation]
            [ai.miniforge.workflow-identity.registration :as registration]
            [ai.miniforge.workflow-identity.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} fields
  {:authorization/id schema/text? :workflow/id uuid? :workflow/identity-digest schema/digest?
   :checkpoint/digest schema/digest? :destination/id uuid?})

(defn- ^{:stratum 0} source-run [controller permit]
  (let [{:keys [identity] :as source} (admission/load-admission controller (:workflow/id permit))]
    (when (and (= (:workflow/identity-digest permit) (:identity/digest identity))
               (= :governed (get-in identity [:identity/claims :execution/mode])))
      source)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} permit-for [{:keys [recovery-permit] :as controller} authorization actor]
  (when (and (some? actor) (schema/text? authorization) (registration/qualified? controller)
             (every? #(fn? (% controller)) [:recovery-permit :read-checkpoint! :safe-recovery?
                                            :consume-recovery! :authorize?]))
    (let [permit (recovery-permit authorization actor)]
      (when (and (schema/closed? fields permit)
                 (= authorization (:authorization/id permit))
                 (not= (:workflow/id permit) (:destination/id permit)))
        permit))))

(defn- ^{:stratum 1} approved [{:keys [read-checkpoint! safe-recovery? authorize?] :as controller} actor permit]
  (when-let [{:keys [identity] :as source} (source-run controller permit)]
    (let [claims (:identity/claims identity)
          current (generation/load-current controller (:workflow/id permit) read-checkpoint!)]
      (when (and (= (:checkpoint/digest permit) (get-in current [:selection :reference :checkpoint/digest]))
                 (true? (authorize? :recover claims permit actor))
                 (true? (safe-recovery? actor permit source current)))
        {:source identity :selection (:selection current)}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover! [{:keys [consume-recovery!] :as controller} authorization actor]
  (when-let [permit (permit-for controller authorization actor)]
    (when-let [{:keys [source selection] :as facts} (approved controller actor permit)]
      ;; The reservation is permanent even if approval expires before consumption.
      (let [consume! (fn []
                       (and (= permit (permit-for controller authorization actor))
                            (= facts (approved controller actor permit))
                            (true? (consume-recovery! actor permit selection))))
            signed (registration/register-recovery! controller source permit consume!)]
        (when (and signed (= signed (:identity (admission/load-admission controller (:destination/id permit)))))
          signed)))))

(comment ::admission-only)
