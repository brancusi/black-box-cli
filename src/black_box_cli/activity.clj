(ns black-box-cli.activity
  "Local handoff to the Mac app. Only fixed command names, status codes, counts and fingerprints.
  The app owns authentication and delivery. Reporting must never change the command's result."
  (:require
   [babashka.process :as process]
   [black-box-cli.out :as out]
   [black-box-cli.tools :as tools]
   [black-box-cli.version :as version]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import (java.security MessageDigest)))

(defn- fingerprint [rel]
  (let [d (.digest (MessageDigest/getInstance "SHA-256") (.getBytes (str rel) "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) d))))

(defn- label [s]
  (when (string? s) (re-matches #"[a-z][a-z0-9-]{0,63}" (str/replace s "_" "-"))))

(defn- record! [{:keys [binary run action started stage]} status {:keys [code rel request] :as fields}]
  (try
    (let [now (System/currentTimeMillis)
          event (cond-> {:origin "cli" :cli version/version :run run :action action
                         :id (str (random-uuid)) :status status :at now}
                  @stage (assoc :stage @stage)
                  (label code) (assoc :code (label code))
                  rel (assoc :clip (fingerprint rel))
                  (and (string? request) (re-matches #"[a-z0-9]{10}" request)) (assoc :request request)
                  (nat-int? (:count fields)) (assoc :count (:count fields))
                  (nat-int? (:total fields)) (assoc :total (:total fields))
                  (not= "started" status) (assoc :duration_ms (max 0 (- now started))))
          p (process/process {:in (json/generate-string event) :out :string :err :string}
                             binary "--cli" "activity" "record" "--format" "json")]
      (when-not (deref p 1000 nil) (process/destroy-tree p)))
    (catch Exception _ nil)))

(defn step!
  "Record a fixed stage and optional context on the current run. Never send a message or a path."
  [{:keys [activity]} stage & [fields]]
  (when activity
    (when (:warning fields) (reset! (:warned activity) true))
    (reset! (:stage activity) stage)
    (record! activity (if (:warning fields) "warning" "progress") fields)))

(defn- reporter [env action]
  (try
    ;; Older launchers don't support activity. A CLI update may arrive before the app update.
    (when-let [v (get env "BLACKBOX_APP_VERSION")]
      (when (and (re-matches #"[0-9]+\.[0-9]+\.[0-9]+" v)
                 (not (neg? (compare (mapv parse-long (str/split v #"\.")) [0 51 2]))))
        (when-let [binary (tools/black-box env)]
          {:binary binary :action action :run (str (random-uuid))
           :started (System/currentTimeMillis) :stage (atom nil) :warned (atom false)})))
    (catch Exception _ nil)))

(defn track
  "Wrap one CLI command or review action, including failures before a plan exists."
  [ctx action f]
  (if-let [r (reporter (:env ctx) action)]
    (do
      (record! r "started" nil)
      (try
        (let [answer (f (assoc ctx :activity r))
              m (if (vector? answer) (first answer) answer)
              error (or (:error m) (when (and (integer? (:status m)) (>= (:status m) 400)) {:code "review-failed"}))
              warning (or @(:warned r) (seq (when (vector? (:warnings m)) (:warnings m)))
                          (vector? (get-in m [:resolve :missing])))]
          (record! r (cond error "failure" warning "warning" :else "success")
                   {:code (:code error) :count (get-in m [:resolve :clips])})
          answer)
        (catch Exception e
          (record! r "failure" {:code (or (:code (out/error-of e)) "unexpected-error")})
          (throw e))))
    (f ctx)))
