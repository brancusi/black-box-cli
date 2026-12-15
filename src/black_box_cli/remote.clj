(ns black-box-cli.remote
  "An edit's clips from Black Box Source while away from the NAS (Black Box's remote online, its ask 15;
  docs/CONTRACT.md). When Black Box says /VideoSource is this Mac's remote folder, `online` asks it for the clips: the
  hub makes each a partial original (the original's size, only the bytes the edit needs) and Black Box fetches it
  to the original's own path in that folder, so Resolve opens it as the original. The CLI talks only to Black Box
  (`BlackBox --cli roots`, `remote request`, `remote status`); Black Box talks to the hub."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.app :as app]
   [black-box-cli.cuts :as cuts]
   [black-box-cli.out :as out]
   [black-box-cli.tc :as tc]
   [cheshire.core :as json]
   [clojure.string :as str]))

(def final-states
  "A request's states that don't change any more."
  #{"done" "partial" "failed" "cancelled"})

(defn- trimmed [p] (some-> p str (str/replace #"/+$" "")))

(defn- source-problem [{:keys [mode nas wants want state why]} video asset folder]
  (cond
    (and (not= mode "remote") (#{"not-configured" "blocked" "elsewhere"} nas))
    (case nas
      "not-configured" "Check Settings → NAS. Enter the SMB server and share in Server and any folder below it separately."
      "blocked" "Another volume occupies the NAS mount point. Check Settings → NAS."
      "elsewhere" "The share is mounted at a different path. Check Settings → NAS.")

    (and (= wants "office") (not (#{"ok" "switched"} state)))
    (or (not-empty why) "Black Box hasn't verified the office source links yet.")

    (and (= wants "office")
         (or (str/blank? video) (not= video asset) (= video folder) (and want (not= video (trimmed want)))))
    "The Resolve source links don't both point to the NAS archive."))

(defn where
  "Black Box's source links, mode and remote folder. A failed check is a :problem, distinct from a standalone
  installation without the roots command. The app can be waiting for Resolve to quit before switching links."
  [env]
  (let [[roots err] (app/ask env ["roots"])
        [st _] (when roots (app/ask env ["remote" "status"]))
        decision (:asset_source roots)
        vs (trimmed (get-in roots [:roots (keyword "/VideoSource")]))
        asset (trimmed (get-in roots [:roots (keyword "/AssetSource")]))
        folder (trimmed (:folder st))]
    (cond
      (#{"no-black-box" "black-box-too-old"} (:code err)) nil
      (or err (str/blank? (:wants decision)) (str/blank? folder))
      {:problem "Black Box couldn't confirm this Mac's source location. Open Black Box and check Status."}

      :else
      {:remote? (or (= vs folder) (= "remote" (:wants decision)))
       :switched? (= vs folder)
       :folder folder
       :video-source vs
       :asset-source asset
       :problem (source-problem decision vs asset folder)
       :connected (boolean (:connected st))
       :hub (:hub st)})))

(defn checked-where
  "Check before choosing proxies or originals. A broken link says nothing about which files are on the NAS."
  [env]
  (let [here (where env)]
    (when-let [problem (:problem here)]
      (out/fail! "source-links" problem
                 {:help ["In Black Box, choose Status → Check again and check Source links before retrying"]}))
    here))

(defn asset-path
  "A recorder's file `rel` at /AssetSource, which plays its whole sound on any Mac (media_meta's exact copy away
  from the NAS, the original at the office), when Black Box (`here`, from `where`) has /AssetSource set up; else nil."
  [here rel]
  (when (and (:asset-source here) rel) (str "/AssetSource/" rel)))

(defn clips
  "What to ask the hub for: each clip's and each synced recorder's file from its start to its end (seconds from the
  file's start, the pre- and post-roll already in), in order, each once."
  [segments audio]
  (->> (concat segments audio)
       (keep (fn [{:keys [rel start end]}]
               (when (and (not (str/blank? rel)) start end (< start end))
                 (array-map :rel rel :in (tc/round-to (double start) 3) :out (tc/round-to (double end) 3)))))
       distinct
       vec))

(defn- same-clips? [a b]
  (let [k (fn [cs] (mapv (fn [{:keys [rel in out]}] [rel (double in) (double out)]) cs))]
    (= (k a) (k b))))

(defn- earlier
  "The newest request for exactly these clips that `folder` records (online-<stamp>-remote.json), if any."
  [folder clips]
  (->> (fs/glob folder "online-*-remote.json")
       (sort-by str)
       reverse
       (keep #(try (json/parse-string (slurp (str %)) true) (catch Exception _ nil)))
       (filter #(and (:request %) (same-clips? clips (:clips %))))
       first))

(defn- mb [n] (str (Math/round (/ (double (or n 0)) 1e6)) " MB"))

(defn progress
  "A request's pieces in a few words: \"2 of 3 files, 120 of 415 MB\" (a piece that's done counts whole, though
  Black Box fetched only what the file didn't hold yet)."
  [pieces]
  (str (count (filter #(= "done" (:state %)) pieces)) " of " (count pieces) " file" (when (not= 1 (count pieces)) "s")
       ", " (str/replace (mb (reduce + 0 (map #(if (= "done" (:state %)) (:bytes % 0) (:fetched % 0)) pieces))) #" MB$" "")
       " of " (mb (reduce + 0 (keep :bytes pieces)))))

(defn notice!
  "Tells Black Box about work in progress (`BlackBox --cli notice`, Black Box 0.47 and later): its menu bar icon, a
  row in its panel, a toast, and a notification when it ends. `n` is {:id :title :state :step :detail :request :last
  :show}; nil values are left out. Best effort: an older Black Box, or none running, is ignored."
  [env n]
  (when n
    (app/ask env ["notice"] (json/generate-string (into {} (remove (comp nil? val)) n))))
  nil)

(defn size
  "Bytes in a few characters, as Black Box shows them: 384 MB, 1.7 GB."
  [n]
  (let [mb (/ (double (or n 0)) 1e6)]
    (if (< mb 1000) (str (Math/round mb) " MB") (format "%.1f GB" (/ mb 1000)))))

(defn fetch!
  "Asks Black Box for `clips` (a request recorded in the edit's `folder`, or the one it already recorded for the same
  clips, unless that failed or got only some of them) and waits until the request is over or `deadline` (ms since the epoch) passes, asking
  again every `poll-ms` and telling `say` how it's going, and `on-status` (fn [request status]) each time it asks.
  With `notice` ({:id :title :last}), Black Box shows it: asking (with a toast), then the request's progress.
  {:request :reused :state :pieces :over} or {:error}."
  [env folder title clips {:keys [poll-ms deadline say notice on-status]}]
  (let [prev (earlier folder clips)
        [prev-status _] (when prev (app/ask env ["remote" "status" (:request prev)]))
        ;; a request that ended with some parts failed (partial) is asked again: Black Box fetches only what's missing
        reuse? (and prev-status (not (#{"failed" "cancelled" "partial"} (:state prev-status))))
        files (count (distinct (map :rel clips)))
        _ (notice! env (when notice (assoc notice :step "asking" :show true
                                           :detail (str "Asking Black Box Source for " (count clips) " part" (when (not= 1 (count clips)) "s")
                                                        " of " files " file" (when (not= 1 files) "s")))))
        [made err] (when-not reuse?
                     (app/ask env ["remote" "request"]
                              (json/generate-string (array-map :title title :handles 0 :clips clips))))]
    (if err
      {:error err}
      (let [id (if reuse? (:request prev) (:request made))]
        (notice! env (when notice (assoc notice :step "waiting" :request id)))
        (when-not reuse?
          (cuts/write-new! (fs/path folder (str "online-" (cuts/stamp) "-remote.json"))
                           (json/generate-string (array-map :request id :title title :clips clips) {:pretty true})))
        (loop [st (if reuse? prev-status made) said nil]
          (let [line (str "Black Box Source: " (:state st) ", " (progress (:pieces st)))]
            (when (and say (not= line said)) (say line))
            (when on-status (on-status id st))
            (if (or (final-states (:state st)) (>= (+ (System/currentTimeMillis) poll-ms) deadline))
              {:request id :reused (boolean reuse?) :state (:state st) :pieces (vec (:pieces st))
               :over (boolean (final-states (:state st)))}
              (do (Thread/sleep poll-ms)
                  (let [[next-st e] (app/ask env ["remote" "status" id])]
                    (if e {:error e :request id} (recur next-st line)))))))))))

(defn help-for
  "What to do about Black Box's error `code` when asking for an edit's clips."
  [code]
  (case code
    "not_connected" ["Connect this Mac to Black Box Source: `BlackBox --cli remote connect --hub <its address>`, with your token from the hub on stdin"
                     "Or pass --no-fetch to build the timeline without the originals (Media Offline, or the proxies with proxy mode on)"]
    "forbidden" ["Ask the owner for a grant on Black Box Source that covers these clips"]
    "hub_unreachable" ["Check this Mac is online, then run it again"]
    ("no-black-box" "app_not_running" "black-box-too-old") (app/help-for code "remote online")
    ["Run it again; if it keeps failing, tell the owner (`BlackBox --cli remote status` shows the hub and this Mac's requests)"]))
