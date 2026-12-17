(ns black-box-cli.resolve
  "DaVinci Resolve on this Mac, for `online` (the owner's decision, 2026-11-23): a cut's clips with their pre-
  and post-roll, as a plan, and running resolve_build.py with Resolve's own Python to make a new timeline from the
  originals. Resolve opens the originals by path; the CLI never does (AGENTS.md rules 1 and 5)."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [black-box-cli.archive :as archive]
   [black-box-cli.cutlist :as cutlist]
   [black-box-cli.cuts :as cuts]
   [black-box-cli.db :as db]
   [black-box-cli.probe :as probe]
   [black-box-cli.sync :as sync]
   [black-box-cli.heard :as heard]
   [black-box-cli.tc :as tc]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]))

(def default-handle
  "Seconds of pre- and post-roll a clip gets when neither it nor --pre/--post says (the owner's choice)."
  2.0)

(def resolve-python
  "Resolve's own Python: it comes with Resolve, so an editor's Mac needs nothing else."
  "/Applications/DaVinci Resolve/DaVinci Resolve.app/Contents/Applications/ResolvePython")

(def intos
  "Where the timeline goes: auto (the project open in Resolve, whatever its name; a new one only when Resolve wasn't
  running or the open one is the empty Untitled Project it starts with), current (the open project) or new-project."
  #{"auto" "current" "new-project"})

(defn- seconds [v default]
  (if (some? v) (cutlist/parse-time v) default))

(defn with-handles
  "The segments with their pre- and post-roll added (a clip's own :pre/:post first, then `pre`/`post`), clamped to
  the file: [segments warnings]."
  [segments {:keys [pre post]}]
  (let [done (map-indexed
              (fn [i s]
                (let [want-pre (seconds (:pre s) pre)
                      want-post (seconds (:post s) post)
                      start (max 0.0 (- (:start s) want-pre))
                      end (cond-> (+ (:end s) want-post) (:duration s) (min (:duration s)))
                      short (cond-> []
                              (< (- (:start s) start) (- want-pre 1e-6))
                              (conj (str "pre-roll " (tc/round-to (- (:start s) start) 2) " s (the file starts)"))
                              (< (- end (:end s)) (- want-post 1e-6))
                              (conj (str "post-roll " (tc/round-to (- end (:end s)) 2) " s (the file ends)")))]
                  [(assoc s :start (tc/round-to start 3) :end (tc/round-to end 3)
                          :pre_s (tc/round-to (- (:start s) start) 3) :post_s (tc/round-to (- end (:end s)) 3))
                   (when (seq short) (str "clip " (inc i) " (" (:source_name s) "): " (str/join ", " short)))]))
              segments)]
    [(mapv first done) (vec (keep second done))]))

(def min-confidence
  "The sync map's confidence a recorder needs to be laid under a clip (Black Box's advice: below it, list it); the
  same a recorder's lines need to fill a camera's gaps."
  heard/min-confidence)

(defn- device
  "Which recorder a file is, for its track: its folder and the start of its name (LAV3_0007.wav in lavs/ is
  lavs/LAV3), so one lav keeps one track through an edit."
  [rel]
  (str (fs/file-name (fs/parent rel)) "/" (first (str/split (str (fs/file-name rel)) #"[_\-.]"))))

(declare original video?)

(def ^:private slack
  "Seconds a pair's overlap may fall short of a segment and still count as covering it: Black Box rounded overlaps to
  a hundredth (103.1 for a file of 103.103 s) until 2026-12."
  0.02)

(def ^:private least-part
  "Seconds of a segment a recorder must cover to be laid under it."
  0.5)

(defn- covered
  "The part [a b] of segment `s` (its file's times) that `pair`'s overlap covers, or nil when it covers none of it."
  [{:keys [start end]} {:keys [o0 o1]}]
  (let [a (if (<= o0 (+ start slack)) start (max start o0))
        b (if (>= o1 (- end slack)) end (min end o1))]
    (when (> b a) [a b])))

(defn- tc-seconds
  "Where a camera file starts, in seconds since midnight, by its timecode (frames over the exact rate), or nil."
  [{:keys [timecode rate]}]
  (when-let [r (some-> rate tc/parse-rate)]
    (some-> timecode (tc/tc->frames r) (/ (tc/rate-value r)))))

(defn- unpaired-by-timecode
  "Recorders whose timecode says they ran through segment `s` of a camera that has timecode, but that the sync map
  doesn't pair with it at all: their names, at most three (Black Box's matching misses them; it's told to ask).
  Timecode alone isn't enough to lay one in: two devices' clocks can be seconds apart."
  [index-path s paired]
  (when (probe/available? index-path)
    (let [db (probe/path index-path)
          cam (db/one db "SELECT timecode, rate FROM media WHERE rel = :rel;" {:rel (:rel s)})
          t0 (some-> cam tc-seconds)
          day (second (re-find #"^(.*?\d{4}/\d{2}/\d{2}/)" (str (:rel s))))]
      (when (and t0 day)
        (->> (db/query db (str "SELECT rel, name FROM media WHERE kind = 'audio' AND start_s IS NOT NULL "
                               "AND substr(rel, 1, length(:day)) = :day AND start_s <= :a AND start_s + duration >= :b "
                               "ORDER BY rel;")
                       {:day day :a (+ t0 (:start s)) :b (+ t0 (:end s))})
             (remove #(contains? paired (:rel %)))
             (map :name)
             (take 3)
             seq)))))

(defn synced-audio
  "The recorders heard with each segment (pre- and post-roll applied), by the sync map: [audio warnings]. Each is
  {:clip (1-based) :recorder :rel :source_path :start :end :record_s (where it starts on the timeline) :into (seconds
  into its clip) :track (the recorder's place, 1 up: Resolve's script gives each a block of tracks from A2 as wide as
  its channels) :method}, recorder time = camera time + offset_s + drift (Black Box's formula, per segment).
  A recorder is laid under the part of the segment its overlap covers (all of it, give or take `slack`; or the part
  before it stopped or after it started, from each of its files in turn). Every recorder left out is named in a
  warning: one not sure enough (sync/trusted?), one that heard too little of the clip, and one whose timecode says it
  ran then though the sync map doesn't pair it."
  [index-path segments originals]
  (let [starts (reductions + 0.0 (map #(- (:end %) (:start %)) segments))
        clip-of (fn [i s] (str "clip " (inc i) " (" (:source_name s) "): "))
        found (for [[i s record-s] (map vector (range) segments starts)
                    :when (and (:rel s) (:source_sha256 s))
                    p (sync/recorders-of index-path (:rel s) (:source_sha256 s))
                    :let [part (covered s p)]
                    :when part]
                {:i i :s s :record-s record-s :p p :part part})
        weak (remove (comp sync/trusted? :p) found)
        sure (filter (comp sync/trusted? :p) found)
        small (filter (fn [{[a b] :part :keys [s]}] (and (< (- b a) least-part) (< (- b a) (- (:end s) (:start s))))) sure)
        strong (remove (set small) sure)
        tracks (zipmap (sort (distinct (map #(device (:recorder_rel (:p %))) strong))) (iterate inc 1))
        audio (vec (for [{:keys [i s record-s p] [a b] :part} strong
                         :let [t (db/one index-path (str "SELECT rel, source_path, start_tc, rate FROM transcripts "
                                                         "WHERE rel = :rel AND source_sha256 = :sha LIMIT 1;")
                                         {:rel (:recorder_rel p) :sha (:recorder_sha256 p)})
                               in (sync/recorder-time p a)]]
                     (array-map :clip (inc i)
                                :recorder (str (fs/file-name (:recorder_rel p)))
                                :rel (:recorder_rel p)
                                :source_path (original {:rel (:recorder_rel p) :source_path (:source_path t)} originals)
                                :start (tc/round-to in 3)
                                :end (tc/round-to (+ in (- b a)) 3)
                                :record_s (tc/round-to (+ record-s (- a (:start s))) 3)
                                :into (tc/round-to (- a (:start s)) 3)
                                :part (or (> a (:start s)) (< b (:end s)))
                                :track (tracks (device (:recorder_rel p)))
                                :confidence (:confidence p)
                                :method (:method p)
                                :start_tc (:start_tc t)
                                :rate (:rate t))))
        ;; a device laid under only part of a clip, whichever of its files: say what's missing
        gaps (for [[[i dev] xs] (group-by (fn [{:keys [i p]}] [i (device (:recorder_rel p))]) strong)
                   :let [{:keys [s]} (first xs)
                         spans (sort (map :part xs))
                         have (reduce + 0.0 (map (fn [[a b]] (- b a)) spans))
                         want (- (:end s) (:start s))]
                   :when (> (- want have) slack)]
               (str (clip-of i s) "recorder " dev " is laid under " (tc/hms have) " of its " (tc/hms want)
                    " (" (str/join ", " (map (fn [[a b]] (str (tc/hms a) "-" (tc/hms b))) spans))
                    "): it wasn't recording for the rest"))
        paired (fn [s] (set (map :recorder_rel (sync/recorders-of index-path (:rel s) (:source_sha256 s)))))
        unpaired (keep-indexed (fn [i s]
                                 (when (and (:rel s) (video? s))
                                   (when-let [names (unpaired-by-timecode index-path s (paired s))]
                                     (str (clip-of i s) "by timecode, " (str/join ", " names) " may have been recording"
                                          " then, but the sync map doesn't pair " (if (next names) "them" "it")
                                          " with this clip: not laid in (ask Black Box to sync it)"))))
                               segments)
        warnings (vec (concat
                       (for [{:keys [i s p]} weak]
                         (str (clip-of i s) (fs/file-name (:recorder_rel p))
                              " left out, a weak sync match (confidence " (:confidence p) ")"))
                       (for [{:keys [i s p] [a b] :part} small]
                         (str (clip-of i s) (fs/file-name (:recorder_rel p)) " left out: it heard only "
                              (tc/round-to (- b a) 2) " s of the clip"))
                       gaps
                       unpaired))]
    [(vec (remove #(str/blank? (:source_path %)) audio)) warnings]))

(defn original
  "Where Resolve finds a segment's original: its source path, or under `root` when the NAS is mounted elsewhere on
  this Mac (the same rel below it)."
  [s root]
  (if (and root (:rel s))
    (str (fs/path root (:rel s)))
    (:source_path s)))

(defn fps-setting
  "A rate as Resolve's timelineFrameRate setting spells it."
  [rate]
  (let [v (tc/rate-value rate)
        near (fn [x] (< (abs (- v x)) 0.01))]
    (cond (near 23.976) "23.976" (near 29.97) "29.97" (near 47.952) "47.952" (near 59.94) "59.94"
          (near 119.88) "119.88" :else (str (long (Math/rint v))))))

(defn video?
  "Whether a segment's file has a picture."
  [s]
  (some #(str/ends-with? (str/lower-case (str (:rel s))) (str "." %)) archive/video-exts))

(defn- clip-frames
  "Each segment's [in out] frames (end exclusive, as AppendToTimeline counts), at its own rate."
  [segments rate]
  (mapv (fn [s] (let [fps (tc/rate-value (or (tc/parse-rate (:rate s)) rate))]
                  [(long (Math/rint (* (:start s) fps))) (long (Math/rint (* (:end s) fps)))]))
        segments))

(defn plan
  "What resolve_build.py does, as data: the timeline's place and name, and each clip's original, proxy and frames
  (end exclusive, as AppendToTimeline counts). Placed by frame, a clip starts at `record_frame`, where the frames
  before it end, and its recorders at their clip's (`clip_frame`); the subtitles are timed the same way."
  [segments {:keys [edl title id into db proxies stand-ins originals rate audio subtitles spoken relink]}]
  (let [frames (clip-frames segments rate)
        records (vec (reductions + 0 (map (fn [[a b]] (- b a)) frames)))]
    (array-map :into into
               :db db
               :project (str title " (" id ")")
               :timeline title
               :bin id
               :edl (str edl)
               :fps (fps-setting rate)
               :proxies (boolean (and proxies (not stand-ins)))
               :subtitles (some-> subtitles str)
               :subtitles_spoken (some-> spoken str) ; the words as said, a second track above, hidden
               ;; at the office: the Black Box bin's clips from `from` (partial originals) or no longer anywhere (an
               ;; older NAS) move to their original under `to` (/VideoSource) once it's there
               :relink (when (:to relink) (array-map :to (str (:to relink)) :from (some-> (:from relink) str)))
               :clips (mapv (fn [s [in out] record]
                              ;; `stand-ins`: each clip's proxy in its original's place (--proxies)
                              (array-map :source_path (or (when stand-ins (:play_path s)) (:original s) (original s originals))
                                         :proxy (when (and (video? s) (not stand-ins)) (:play_path s))
                                         :video (boolean (video? s))
                                         :in_frame in
                                         :out_frame out
                                         :record_frame record
                                         ;; where the file starts, for Resolve to find it by its path (the probe)
                                         :tc (:start_tc s)
                                         :tc_fps (tc/rate-value (or (tc/parse-rate (:rate s)) rate))))
                            segments frames records)
               :audio (let [fps (tc/rate-value rate)
                            f #(long (Math/rint (* % fps)))]
                        (mapv (fn [a]
                                (array-map :source_path (:source_path a)
                                           :in_s (:start a) :out_s (:end a)
                                           :in_frame (f (:start a))
                                           ;; as long as its clip in frames, so it ends where its clip ends; a part
                                           ;; (the recorder started or stopped within the clip), as long as itself
                                           :out_frame (+ (f (:start a))
                                                         (if-let [[ca cb] (when-not (:part a) (get frames (dec (:clip a))))]
                                                           (- cb ca)
                                                           (- (f (:end a)) (f (:start a)))))
                                           :record_frame (f (:record_s a))
                                           :clip_frame (if-let [r (get records (dec (:clip a)))]
                                                         (+ r (f (or (:into a) 0.0)))
                                                         (f (:record_s a)))
                                           :track (:track a)
                                           :tc (:start_tc a)
                                           :tc_fps (tc/rate-value (or (tc/parse-rate (:rate a)) rate))))
                              audio)))))

(def subtitle-languages
  "What `--subtitles-in` takes: the language the subtitles on a Resolve timeline are in. `en`: a line said in another
  language as its English (Black Box's translation), the others as said; `spoken`: every line as said. Other
  languages wait for translations into them (docs/DESIGN.md, decision 20)."
  #{"en" "spoken"})

(defn- spread
  "A line's `text` as words spread evenly over `start`..`end` (a translation has no times of its own): [[w s e]]."
  [text start end]
  (let [ws (str/split (str/trim (str text)) #"\s+")
        step (/ (- end start) (max 1 (count ws)))]
    (vec (map-indexed (fn [i w] [w (+ start (* i step)) (+ start (* (inc i) step))]) ws))))

(defn- words-in
  "Every word said in the file of segment `s` between its in and out, handles included, as fully as the archive
  knows (black-box-cli.heard: its synced recorders' lines, the camera's own where no recorder heard it): [[w start end]]. In `target` en, a
  line said in another language is its English, spread over the line."
  [idx version s target]
  (->> (:lines (heard/lines idx version (:rel s)))
       (filter #(and (> (:end %) (:start s)) (< (:start %) (:end s))))
       (remove :also) ; the camera's version of a moment the recorders heard otherwise: the page shows both, not Resolve
       (mapcat (fn [{:keys [en lang words script_mismatch] :as l}]
                 (cond
                   (and (= "en" target) (seq en) lang (not= "en" lang))
                   (spread en (:start l) (:end l))

                   script_mismatch
                   []

                   :else words)))
       (filter (fn [[_ ws]] (and (>= ws (:start s)) (< ws (:end s)))))
       (sort-by second) ; two recorders' lines at one moment (people talking over each other) interleave by time
       vec))

(defn subtitles
  "What's said in `segments`, as [start end text] in seconds on the timeline Resolve builds: every word of each
  clip's range (handles included), each clip starting where the frames before it end (the plan's frames, at each
  clip's own rate, counted at the timeline's `rate`), so the subtitles sit on the words however the frames round.
  In `target` (see `subtitle-languages`)."
  [idx version segments rate target]
  (let [tfps (tc/rate-value rate)
        offsets (map #(/ % tfps) (reductions + 0 (map (fn [[a b]] (- b a)) (clip-frames segments rate))))]
    ;; a clip's lines end where its frames end, never in the next clip
    (vec (mapcat (fn [s offset next-offset]
                   (keep (fn [[a b text]] (let [b (min b next-offset)] (when (> b a) [a b text])))
                         (cuts/srt-entries (assoc s :words (words-in idx version s target)) offset)))
                 segments offsets (rest offsets)))))

(defn- python
  "Resolve's Python, or `$BLACKBOX_RESOLVE_PYTHON` alone when it's set (tests set it, so they never reach a real
  Resolve); nil when it isn't there."
  [env]
  (let [py (get env "BLACKBOX_RESOLVE_PYTHON" resolve-python)]
    (when (and (fs/regular-file? py) (fs/executable? py)) py)))

(defn run-script!
  "Runs `script` (resolve_build.py, resolve_timeline.py) with Resolve's Python on the plan at `plan-path`: [its
  result, nil] or [nil {:code :message}]."
  [env script-name plan-path]
  (if-let [py (python env)]
    (let [script (fs/create-temp-file {:prefix "blackbox-resolve-" :suffix ".py"})]
      (try
        (spit (str script) (slurp (io/resource (str "black_box_cli/" script-name))))
        (let [{:keys [out err exit]} (process/sh py (str script) (str plan-path))
              doc (try (json/parse-string (last (str/split-lines (str out))) true) (catch Exception _ nil))]
          (cond
            (:error doc) [nil (select-keys (:error doc) [:code :message])]
            (and (zero? exit) (map? doc)) [doc nil]
            :else [nil {:code "resolve-failed"
                        :message (or (first (remove str/blank? (str/split-lines (str err out)))) "no answer")}]))
        (finally (fs/delete-if-exists script))))
    [nil {:code "no-resolve" :message "DaVinci Resolve isn't installed on this Mac (its Python wasn't found)"}]))

(defn build!
  "Runs resolve_build.py on the plan at `plan-path`: [its result, nil] or [nil {:code :message}]."
  [env plan-path]
  (run-script! env "resolve_build.py" plan-path))
