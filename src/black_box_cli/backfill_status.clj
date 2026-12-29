(ns black-box-cli.backfill-status
  "Views of one activity reply, shared by the CLI and MCP. Only the server checks outputs."
  (:require
   [black-box-cli.backfill-input :as input]
   [black-box-cli.flags :as flags]
   [black-box-cli.out :as out]
   [clojure.string :as str])
  (:import (java.time Duration Instant)))

(def ^:private columns
  {"active"   [:name :id :stage :phase :event :percent :elapsed_s :update_age_s :quiet :eta_s]
   "stages"   [:source :month :key :stage :total :done :skipped :empty_audio :resolved :remaining
               :conditional :awaiting_transcript :active :live]
   "attempts" [:name :id :at :state :left :recovered]
   "issues"   [:source :month :key :card :name :id :stage :state :reason :retry_after :left :at :exit_code]})

(def ^:private extra
  {"active" [:value :total :unit :speed :assigned_at :started_at :updated_at :at :steps :ready :size :duration_s]
   "stages" [:card :checked_at :finished_at]
   "issues" [:checked_at :finished_at]})

(defn- row [{:keys [view] :as opts} data]
  (let [fields (columns view)
        all (into fields (extra view))]
    (out/pick (apply array-map (mapcat (fn [k] [k (get data k)]) all)) fields opts)))

(defn validate!
  "Reject unsupported views and projected fields before calling the app, even on an empty queue."
  [spec {:keys [view] :as opts}]
  (when (and view (not (some #{view} input/status-views)))
    (flags/usage! spec (str "Choose --view from " (str/join ", " input/status-views))))
  ;; Queue rows are the original open-ended server objects, including version-specific fields.
  (when (columns view) (row opts {})))

(defn- records [xs]
  (when-not (or (nil? xs) (and (vector? xs) (every? map? xs)))
    (out/fail! "bad-reply" "Black Box returned invalid activity rows."))
  xs)

(defn- queue-view [{:keys [queue recent] :as response} opts]
  [(assoc (select-keys response [:installed :people :worker :profile :fileflows :checked_at])
          :recent (if (:full opts) recent (vec (take 5 recent)))
          :cards (count (set (map-indexed (fn [i entry] (or (:card entry) (:key entry) i)) queue)))
          :total (count queue)
          :queue (mapv #(out/pick (merge {:only [] :active_days nil :added_at nil :files nil :progress nil :card nil} %)
                                  [:month :only :steps :added_at :card :files :progress] opts) queue))
   ["Total counts monthly entries. One card can span several months."
    "Use --view active for file progress, stages for checked counts, attempts for recent outcomes or issues for retries and recoveries."
    "FileFlows handles arrivals separately. Use --full for more history."]])

(defn- current? [worker entry]
  (and (true? (:running worker)) (some? (:key worker)) (= (:key worker) (:key entry))))

(defn- current [{:keys [worker queue]}]
  (when (true? (:running worker))
    (let [{:keys [progress card]} (first (filter #(current? worker %) queue))
          {:keys [files left live]} progress
          checked? (and (true? live) (pos-int? files) (nat-int? left) (<= left files))]
      (array-map :month (:month worker) :key (:key worker) :card card :unit (:unit worker)
                 :attempted (:done_now worker) :pass_total (:todo worker)
                 :finished (when checked? (- files left)) :files (when checked? files) :left (when checked? left)))))

(defn- active-files [worker]
  (when (true? (:running worker)) (records (:active worker))))

(defn- stage [worker {:keys [event steps detail]}]
  ;; The assigned steps can span a whole pipeline. Only photo workers run a single named step.
  (or (case (:phase detail)
        "hash" "catalog"
        ("encode" "publish_proxy") "video_proxy"
        ("copy" "verify_copy") "audio_copy"
        ("extract_audio" "transcribe_local" "transcribe_request" "publish_transcript") "transcript"
        ("check_language" "prepare_speech" "detect_speech" "detect_language" "transcribe_language" "translate") "translation"
        nil)
      (cond
        (= "photo steps" (:unit worker)) (first steps)
        (and (string? event) (str/starts-with? event "backfill.step."))
        (let [id (subs event (count "backfill.step."))]
          (if (= id "proxy") (if (some #{"audio_copy"} steps) "audio_copy" "video_proxy") id))
        :else (case event
                "hash.start" "catalog"
                ("proxy.start" "proxy.audio_dropped") "video_proxy"
                "copy.start" "audio_copy"
                ("transcribe.start" "transcribe.retry") "transcript"
                ("translate.start" "translations.start" "languages.checked") "translation"
                nil))))

(defn- age [check at]
  (when (and (string? check) (string? at))
    (try (max 0 (.getSeconds (Duration/between (Instant/parse at) (Instant/parse check))))
         (catch Exception _ nil))))

(defn- active-row [{:keys [checked_at worker]} {:keys [detail assigned_at at] :as file}]
  (let [{:keys [unit value total speed updated_at started_at]} detail
        elapsed (age checked_at (or assigned_at started_at at))
        seconds (age checked_at (or updated_at at assigned_at))
        quiet (when seconds (>= seconds (if (number? value) 90 600)))
        measured? (and (#{"bytes" "seconds" "lines" "windows"} unit)
                       (number? value) (pos? value) (number? total) (< 0 total 1e18))
        percent (when measured? (if (>= value total) 100 (min 99 (long (/ (* 100.0 value) total)))))
        eta (when (and measured? (false? quiet) (= unit "seconds") (number? speed) (< 0 speed 10000))
              (let [s (/ (- total value) speed)]
                (when (and (>= s 1) (< s 604800)) (long s))))]
    (merge file detail {:stage (stage worker file) :percent percent :elapsed_s elapsed :update_age_s seconds
                        :quiet quiet :eta_s eta})))

(defn- active-view [{:keys [checked_at worker fileflows] :as response} opts]
  (let [files (active-files worker)]
    [(array-map :checked_at checked_at :running (:running worker) :current (current response)
                :fileflows (if (:full opts) fileflows (some-> fileflows (dissoc :active)))
                :total (count files) :active (mapv #(row opts (active-row response %)) files))
     ["Attempted counts this pass only. Finished counts files with all required steps checked on the current request."
      "Percent and ETA cover the current phase. Quiet means no recent update. A quiet task can still be working."
      "FileFlows handles incoming media separately. Use --full for measurements and incoming filenames."]]))

(defn- entries [{:keys [queue recent]} include-recent?]
  (concat (for [{:keys [progress] :as entry} queue]
            (assoc (select-keys entry [:month :key :card]) :source "queue" :checked_at (:checked_at progress)
                   :snapshot progress))
          (when include-recent?
            (for [entry recent :when (= "done" (:outcome entry))]
              (assoc (select-keys entry [:month :key :card :finished_at]) :source "recent" :snapshot entry)))))

(defn- stage-row [worker counts {:keys [source snapshot] :as entry} {:keys [id total done skipped] :as step}]
  (when-not (and (string? id) (every? nat-int? [total done skipped]) (<= (+ done skipped) total))
    (out/fail! "bad-reply" "Black Box returned invalid stage counts."))
  (let [resolved (+ done skipped)
        active (if (and (= "queue" source) (current? worker entry)) (get counts id 0) 0)]
    (merge entry step {:stage id :resolved resolved :remaining (- total resolved) :active active :live (:live snapshot)})))

(defn- stages-view [{:keys [worker queue checked_at] :as response} opts]
  (let [counts (frequencies (keep #(stage worker %) (active-files worker)))
        rows (vec (for [entry (entries response (:full opts))
                        step (records (get-in entry [:snapshot :stages]))]
                    (row opts (stage-row worker counts entry step))))
        unchecked (count (remove #(seq (get-in % [:progress :stages])) queue))]
    [(array-map :checked_at checked_at :without_stages unchecked :total (count rows) :stages rows)
     ["Resolved is done plus skipped. Empty audio is included in skipped. Remaining includes conditional work awaiting checks."
      "The without_stages count covers queue entries awaiting stage results. Use --full to include recent completed requests."]]))

(defn- attempts-view [{:keys [worker checked_at] :as response} opts]
  (let [attempts (records (:recent_attempts worker))]
    [(array-map :checked_at checked_at :current (current response) :failed_attempts (:failures worker)
                :total (count attempts) :attempts (mapv #(row opts %) attempts))
     ["Up to five recent file attempts from this worker. A finished file may have recovered after a failed attempt."
      "The failed_attempts count spans this run. Use --view issues for outstanding failures and recoveries."]]))

(defn- issue-summary [{:keys [snapshot] :as entry}]
  (when-let [{:keys [pending recovered items] :as issues} (:issues snapshot)]
    (when-not (and (nat-int? pending) (nat-int? recovered) (vector? items)
                   (<= (count (records items)) (+ pending recovered)))
      (out/fail! "bad-reply" "Black Box returned invalid issue counts."))
    (merge (dissoc entry :snapshot) issues)))

(defn- issues-view [{:keys [worker checked_at] :as response} opts]
  (let [summaries (keep issue-summary (entries response true))
        pending (reduce + 0 (map :pending summaries))
        recovered (reduce + 0 (map :recovered summaries))
        samples (vec (for [entry summaries item (:items entry)] (row opts (merge entry item))))]
    [(cond-> (array-map :checked_at checked_at :failed_attempts (:failures worker) :pending pending :recovered recovered
                        :total (+ pending recovered) :shown (count samples) :issues samples)
       (:full opts) (assoc :summaries (mapv #(dissoc % :items) summaries)))
     ["Pending and recovered count reported files or photo steps per request, including recent completions. Each request shows up to five examples."
      "Failed attempts include retries and recoveries. Older servers may omit issues. Check the queue before drawing conclusions."
      "For limited items, retry_after is the earliest eligible retry time. The worker rechecks automatically."]]))

(defn report
  "Return the selected activity rows and next steps. Missing optional telemetry stays unknown."
  [{:keys [queue recent] :as response} opts]
  (when-not (vector? queue) (out/fail! "bad-reply" "Black Box did not return a queue."))
  (records queue)
  (records recent)
  (case (:view opts)
    "active" (active-view response opts)
    "stages" (stages-view response opts)
    "attempts" (attempts-view response opts)
    "issues" (issues-view response opts)
    (queue-view response opts)))
