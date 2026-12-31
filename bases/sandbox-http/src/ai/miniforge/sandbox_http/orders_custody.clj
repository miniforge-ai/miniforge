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
(ns ai.miniforge.sandbox-http.orders-custody
  "Owner-only POSIX material for the private orders fixture."
  (:require
   [ai.miniforge.file-durability.interface :as disk]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-http.orders-shape :as shape])
  (:import
   (java.nio.charset StandardCharsets)
   (java.nio.file Files LinkOption OpenOption Path)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.security MessageDigest SecureRandom)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fresh []
  (let [material (byte-array 32)]
    (.nextBytes (SecureRandom.) material)
    (.formatHex (HexFormat/of) material)))

(defn ^{:stratum 0} verifier [^String proof]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes proof StandardCharsets/US_ASCII))))

(defn- ^{:stratum 0} owned? [path mode]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (and (= (signing/process-owner) (Files/getOwner path links))
         (= mode (PosixFilePermissions/toString (Files/getPosixFilePermissions path links))))))

(defn- ^{:stratum 0} read-proof [path ^String prefix]
  (let [size 64
        options (into-array OpenOption [LinkOption/NOFOLLOW_LINKS])]
    (with-open [input (Files/newInputStream path options)]
      (let [text (String. (.readNBytes input (+ (count prefix) size 1)) StandardCharsets/US_ASCII)]
        (when (.startsWith text prefix)
          (let [proof (subs text (count prefix))]
            (when (shape/digest? proof) proof)))))))

(defn- ^{:stratum 0} identity-of [^Path path]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        attrs (Files/readAttributes path "unix:dev,ino" links)]
    {:device (get attrs "dev") :inode (get attrs "ino")}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} location [^Path root scope]
  (when (and (instance? Path root) (.isAbsolute root)
             (= root (disk/resolve-protected-directory (.toFile root)))
             (owned? root "rwx------"))
    (.resolve root (str (:environment scope) ".orders"))))

(defn ^{:stratum 1} publish! [^Path path prefix proof]
  (let [mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
        file (.toFile path)]
    (Files/createFile path (into-array FileAttribute [mode]))
    (let [original (identity-of path)
          bytes (.getBytes (str prefix proof) StandardCharsets/US_ASCII)]
      (when (and (owned? path "rw-------") (= file (disk/write-temporary-bytes! file bytes)))
        original))))

(defn- ^{:stratum 1} snapshot [^Path path]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        root (.getParent path)]
    (when (and (= root (disk/resolve-protected-directory (.toFile root))) (owned? root "rwx------")
               (Files/isRegularFile path links) (owned? path "rw-------")
               (= 1 (Files/getAttribute path "unix:nlink" links)))
      (Files/readAttributes path "unix:dev,ino,ctime,size" links))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed! [^Path path prefix]
  (let [file (.toFile path)
        before (snapshot path)]
    (when (and before (= file (disk/confirm! file)) (= before (snapshot path)))
      (let [proof (read-proof path prefix)]
        (when (and proof (= before (snapshot path)))
          {:proof proof :device (get before "dev") :inode (get before "ino")
           :changed (str (get before "ctime"))})))))

(comment (location nil {}))
