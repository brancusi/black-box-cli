(ns black-box-cli.flags
  "Each command's arguments and flags, and reading a command line against them the AXI way (§6, §10): an unknown
  flag, a missing value or a missing argument is a usage error (exit 2) that lists the command's valid flags;
  `--help` always passes. Returns data; only `out` prints."
  (:require
   [black-box-cli.cutlist :as cutlist]
   [black-box-cli.out :as out]
   [clojure.string :as str]))

(def formats
  "The output formats, as --format spells them."
  {"toon" :toon "json" :json "edn" :edn})

(defn- output-flags
  "--format, --fields (unless `fields?` is false) and --full."
  ([] (output-flags true))
  ([fields?]
   (cond-> [{:flag "--format" :value "toon|json|edn" :doc "output format (default toon)"}]
     fields? (conj {:flag "--fields" :value "a,b" :doc "comma-separated fields to show, or `all`"})
     true (conj {:flag "--full" :doc "every field, and long text uncut"}))))

(def ^:private version-flag
  {:flag "--transcripts" :value "version" :doc "transcript version (default deepgram-nova-3-multi)"})

(defn- scope-flags
  "The flags that narrow which files a command looks at."
  ([] (scope-flags true))
  ([video?]
   (cond-> [{:flag "--month" :value "YYYY-MM" :repeat true :doc "only this month (repeatable)"}
            {:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "only this day (repeatable)"}
            {:flag "--path" :value "text" :doc "only files whose path contains this, e.g. src/fx3"}]
     video? (conj {:flag "--video" :doc "only video files (not recorder audio)"})
     true (conj version-flag))))

(defn- limit-flag [n what]
  {:flag "--limit" :value "n" :parse :int :default n :doc (str what " shown (default " n ")")})

(def ^:private person-flag
  {:flag "--person" :value "name" :doc "only where this person is heard (search) or heard or seen (footage)"})

(def ^:private media-flags
  "The camera and technical filters (black-box-cli.probe): what made a file, how it was shot."
  [{:flag "--device" :value "name" :repeat true
    :doc "only files from this camera or recorder (its name, model or make: fx3, osmo, iphone, sony; repeatable)"}
   {:flag "--fps" :value "n" :doc "only files shot at this rate (120 finds 119.88; 50+ at least 50)"}
   {:flag "--slow-motion" :doc "only slow motion: shot faster than it plays (S&Q, a phone's slo-mo) or at 90 fps and up"}
   {:flag "--res" :value "4k" :repeat true :doc "only this resolution: 8k, 6k, 5k, 4k, 2.7k, 1080p, 720p, sd (4k+ at least; repeatable)"}
   {:flag "--codec" :value "name" :doc "only this codec or profile: h264, hevc, prores, 422…"}
   {:flag "--bitrate" :value "mbps" :doc "only this bitrate in Mb/s (100+ at least, 50- at most, 100 within 10%)"}])

(def ^:private picture-flags
  "look's and like's: how many, how many from one clip, the scope (no transcript version), the review page."
  (vec
   (concat
    [(limit-flag 20 "frames")
     {:flag "--per-clip" :value "n" :parse :int :default 1 :doc "at most n frames from one clip (default 1; 0: no limit)"}
     {:flag "--month" :value "YYYY-MM" :repeat true :doc "only this month (repeatable)"}
     {:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "only this day (repeatable)"}
     {:flag "--path" :value "text" :doc "only files whose path contains this, e.g. src/fx3"}
     {:flag "--video" :doc "only video (no photos)"}
     {:flag "--photos" :doc "only photos: a photo camera's or a phone's, raw or not (no video)"}]
    media-flags
    [{:flag "--html" :doc "also write a page of the frames (prints its path)"}
     {:flag "--open" :doc "write the page and open it in the browser"}])))

(def ^:private backfill-dates
  [{:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "select specific days, repeat or separate with commas"}
   {:flag "--week" :value "YYYY-MM-DD" :once true :doc "Monday through Sunday containing this date"}
   {:flag "--month" :value "YYYY-MM" :repeat true :doc "whole month, including undated files (repeatable)"}
   {:flag "--from" :value "YYYY-MM-DD" :once true :doc "first date of an inclusive range"}
   {:flag "--to" :value "YYYY-MM-DD" :once true :doc "last date of the range"}
   {:flag "--kinds" :value "video,audio,photo" :once true :doc "only these media types (default all)"}])

(def ^:private backfill-card
  (conj backfill-dates
        {:flag "--steps" :value "step,step" :once true :doc (str "catalog, video_proxy, audio_copy, metadata, transcript, translation, "
                                                                 "stills, embed, shots, voices, faces, photo_proxy, photo_embed, "
                                                                 "photo_describe, photo_faces. Missing prerequisites are included.")}))

(def ^:private backfill-work
  (conj backfill-dates (update (peek backfill-card) :doc str " The older proxy option includes both video and audio.")))

(def ^:private retry-scope
  [{:flag "--month" :value "YYYY-MM" :once true :doc "one queued month on the server"}
   {:flag "--reason" :value "cause" :once true :doc "deepgram-payment, storage-full, audio-mix or picture-index"}])

(def ^:private batch-input
  [{:flag "--staged" :once true :doc "use the cards in this Mac’s Staged tab, in order"}
   {:flag "--cards" :value "-" :once true :doc "read a JSON array of cards from stdin (never a path)"}])

(def ^:private offset-flag
  {:flag "--offset" :value "n" :parse :int :once true :doc "skip n rows in this report (default 0)"})

(def commands
  "Every command: its words, the phase that built it, a summary, arguments, flags and examples."
  [{:path ["index"] :phase 2
    :summary "build this Mac's index from media_meta: transcripts, frames, people, sync and shot logs"
    :flags (into [{:flag "--rebuild" :doc "build it from scratch instead of updating it"}
                  {:flag "--progress" :doc "progress as JSON lines on stderr, for an app to show"}
                  version-flag]
                 (output-flags false))
    :examples ["blackbox index" "blackbox index --rebuild" "blackbox index --format json"
               "blackbox index --progress --format json"]
    :about (str "Commands that read the index bring it up to date themselves when media_meta has changed (checked at\n"
                "most once a minute; BLACKBOX_REFRESH=never turns that off). `index` does it now, waiting for a build\n"
                "another command has started.\n")}
   {:path ["status"] :phase 13
    :summary "the index's health: when it was last built, what media_meta has that it hasn't read, what's online-only"
    :flags (into [version-flag] (output-flags false))
    :examples ["blackbox status" "blackbox status --format json"]
    :about (str "health: ok, stale (media_meta has new or changed files; the next command reads them), incomplete\n"
                "(Dropbox keeps some files online-only), broken (run `blackbox index --rebuild`), not built, or\n"
                "no media_meta. Each source (transcripts, frames, people, prints, sync, shots) has its own state.\n")}
   {:path ["backfill" "gaps"] :phase 17
    :summary "find gaps in the server catalog by date, processing step or file without a storage scan"
    :flags (into (conj backfill-dates
                       {:flag "--steps" :value "step,step|all" :once true
                        :doc "default video_proxy,audio_copy,photo_proxy. See backfill plan --help for all step names"}
                       {:flag "--group" :value "month|week|day|file" :once true :doc "one row per period or file and step (default month)"}
                       {:flag "--state" :value "state" :once true
                        :doc (str "gaps (default), all, ready, missing, verify, conditional, queued, blocked, away, excluded, "
                                  "unindexed, changed, unmatched, unchecked, catalog_only, path_only, offline, previous, "
                                  "visible_unverified, away_done")}
                       {:flag "--limit" :value "n" :parse :int :once true :doc "page size from 1 to 100 (default 40)"}
                       offset-flag
                       {:flag "--snapshot" :value "digest" :once true :doc "fail if the results changed since the first page"})
                 (output-flags))
    :examples ["blackbox backfill gaps" "blackbox backfill gaps --month 2026-09 --kinds video --state missing --group file"
               "blackbox backfill gaps --steps transcript,translation --group file --state excluded"
               "blackbox backfill gaps --group week --steps transcript,voices,faces --state verify"
               "blackbox backfill gaps --week 2026-09-16 --steps all --group day --format json"]
    :about (str "Gaps include missing, verify and conditional. Only missing is confirmed. A week starts Monday.\n"
                "Totals cover the selected dates, media and steps before filtering. Matched counts use --state.\n"
                "Read unscanned before claiming full coverage. Use --full for scan dates, flags and settings.\n")}
   {:path ["backfill" "months"] :phase 17
    :summary "show saved monthly totals, step estimates and server settings"
    :flags (into [{:flag "--month" :value "YYYY-MM" :repeat true :doc "whole month (repeatable, default all known months)"}]
                 (output-flags false))
    :examples ["blackbox backfill months" "blackbox backfill months --month 2026-09 --full"]}
   {:path ["backfill" "calendar"] :phase 16
    :summary "server proxy coverage by type, with confirmed gaps, unverified sources and files still arriving"
    :flags (into (conj backfill-dates {:flag "--compare" :doc "add this Mac’s available, online-only and empty files by date and type"})
                 (output-flags))
    :examples ["blackbox backfill calendar" "blackbox backfill calendar --week 2026-09-16 --compare --full"
               "blackbox backfill calendar --from 2026-09-29 --to 2026-10-03 --kinds audio"]
    :about "With no dates, totals by month. Select dates for daily rows, or use --full for detailed coverage.\n"}
   {:path ["backfill" "inventory"] :phase 16
    :summary "count this Mac’s synced and online-only proxies by day and type, without opening them"
    :flags (into backfill-dates (output-flags))
    :examples ["blackbox backfill inventory --month 2026-09" "blackbox backfill inventory --kinds video,audio"]}
   {:path ["backfill" "scan"] :phase 16
    :summary "ask the server to refresh a month’s file listing without reading media contents"
    :flags (into [{:flag "--month" :value "YYYY-MM" :once true :doc "one month on the server"}] (output-flags false))
    :examples ["blackbox backfill scan --month 2026-09"]}
   {:path ["backfill" "files"] :phase 16
    :summary "preview affected filenames, steps, holds and overlaps on the server without queueing"
    :flags (into (conj (into backfill-work batch-input) offset-flag)
                 (output-flags))
    :examples ["blackbox backfill files --month 2026-09 --steps video_proxy,audio_copy"
               "blackbox backfill files --week 2026-09-16 --steps translation --offset 40"
               "blackbox backfill files --staged --offset 40"]
    :about "Choose one date selection and steps, or a batch. For a batch, preview the last card with earlier overlaps.\n"}
   {:path ["backfill" "staged"] :phase 17
    :summary "list unsent cards on this Mac, in order"
    :flags (output-flags false)
    :examples ["blackbox backfill staged --format json"]}
   {:path ["backfill" "stage"] :phase 17
    :summary "preview and save one card in Staged on this Mac without starting processing"
    :flags (into (conj backfill-card {:flag "--id" :value "uuid" :once true :doc "stable card ID for retries (default new UUID)"})
                 (output-flags false))
    :examples ["blackbox backfill stage --month 2026-09 --steps video_proxy,audio_copy"
               "blackbox backfill stage --week 2026-09-16 --steps translation,faces"]}
   {:path ["backfill" "edit"] :phase 17
    :summary "move, replace or remove one unsent card on this Mac"
    :flags (into (conj backfill-card {:flag "--id" :value "uuid" :once true :doc "exact ID from backfill staged"}
                       {:flag "--operation" :value "earlier|later|remove|replace" :once true
                        :doc "replace requires new dates and steps and returns a new ID"})
                 (output-flags false))
    :examples ["blackbox backfill edit --id <uuid> --operation earlier"
               "blackbox backfill edit --id <uuid> --operation replace --week 2026-09-16 --steps transcript"]}
   {:path ["backfill" "review"] :phase 17
    :summary "preview overlapping cards, affected files and charges, without submitting"
    :flags (into batch-input (output-flags false))
    :examples ["blackbox backfill review --staged" "blackbox backfill review --cards - --format json"]
    :about (str "Choose one input. Each card has selection, kinds, steps and an optional UUID id.\n"
                "For example [{\"selection\":[{\"month\":\"2026-09\",\"days\":[\"16\"]}],\"kinds\":[\"video\"],\"steps\":[\"video_proxy\"]}]\n"
                "Keep the returned cards including IDs and their order for submit.\n")}
   {:path ["backfill" "submit"] :phase 17
    :summary "send a reviewed batch to the server. Processing can start immediately"
    :flags (into (conj batch-input {:flag "--confirm" :value "digest" :once true :doc "confirm value from the exact reviewed batch"})
                 (output-flags false))
    :examples ["blackbox backfill submit --staged --confirm <digest>" "blackbox backfill submit --cards - --confirm <digest>"]}
   {:path ["backfill" "plan"] :phase 16
    :summary "review missing work, provider settings, queued steps and cost for explicit dates"
    :flags (into backfill-work (output-flags))
    :examples ["blackbox backfill plan --week 2026-09-16 --steps video_proxy,transcript,translation,voices,faces,embed"
               "blackbox backfill plan --day 2026-09-16 --steps audio_copy"]}
   {:path ["backfill" "queue"] :phase 16
    :summary "submit a reviewed plan to the server using identical dates, kinds and steps"
    :flags (into (conj backfill-work {:flag "--confirm" :value "digest" :once true :doc "confirm value from the reviewed plan"})
                 (output-flags))
    :examples ["blackbox backfill queue --month 2026-09 --steps video_proxy,photo_proxy --confirm <digest>"]}
   {:path ["backfill" "retries"] :phase 17
    :summary "review retry limits for one month and cause on existing requests without starting work"
    :flags (into retry-scope (output-flags false))
    :examples ["blackbox backfill retries --month 2024-06 --reason deepgram-payment"]}
   {:path ["backfill" "reset-retries"] :phase 17
    :summary "release only the reviewed failed attempts and let existing work resume, including paid steps"
    :flags (into (conj retry-scope {:flag "--confirm" :value "digest" :once true :doc "exact digest from backfill retries"})
                 (output-flags false))
    :examples ["blackbox backfill reset-retries --month 2024-06 --reason deepgram-payment --confirm <digest>"]
    :about "Check the cause first. Attempt history, completed results and the usual retry limit are kept.\n"}
   {:path ["backfill" "status"] :phase 16
    :summary "show server queue progress, FileFlows activity and recent results"
    :flags (into [{:flag "--view" :value "queue|active|stages|attempts|issues" :once true
                   :doc "queue (default), active files, stage counts, recent attempts or reported issues"}]
                 (output-flags))
    :examples ["blackbox backfill status" "blackbox backfill status --view active --fields name,phase,percent,eta_s"
               "blackbox backfill status --view stages" "blackbox backfill status --view issues --format json"
               "blackbox backfill status --view attempts"]
    :about "Each view reads one server snapshot. Percent and ETA describe the current phase. Failed attempts can recover.\nUse --view issues for pending work and retry times. Older servers can omit these details.\n"}
   {:path ["mcp"] :phase 17
    :summary "serve Black Box backfill tools over local MCP stdio, read-only by default"
    :flags [{:flag "--allow-stage" :once true :doc "also allow saving a draft on this Mac"}
            {:flag "--allow-edit" :once true :doc "also allow changing or removing existing unsent cards on this Mac"}
            {:flag "--allow-queue" :once true :doc "also allow reviewed work to be submitted to the server"}
            {:flag "--allow-retry-reset" :once true :doc "also allow confirmed retry resets on existing work, including paid steps"}
            {:flag "--allow-scan" :once true :doc "also allow a new server storage listing for one month"}]
    :examples ["blackbox mcp" "blackbox mcp --allow-stage"]
    :about "Use as a local MCP server command. JSON-RPC only on stdin and stdout. Each permission is independent.\n"}
   {:path ["search"] :phase 2
    :summary "find what was said (full text, accents and case ignored); any word matches unless --all"
    :args [{:arg "terms" :many true :doc "words, or a quoted phrase"}]
    :flags (-> [{:flag "--all" :doc "every word must match"}
                (limit-flag 20 "lines")
                person-flag
                {:flag "--every-device" :doc "a line heard on several devices once per device (default: once, with `also`)"}]
               (into (scope-flags)) (into media-flags)
               (into (output-flags)))
    :examples ["blackbox search marble"
               "blackbox search \"hammer drill\" --month 2026-09"
               "blackbox search marble sculpture --all --fields id,file,at,text"
               "blackbox search marble --person <name>"]
    :about (str "One moment is often heard on several devices: a camera and the recorders on people's collars. Once\n"
                "Black Box has synced them, a hit is shown once, with the same line on the other devices in `also`\n"
                "(--every-device lists each). `check` is set when the devices' transcripts name different speakers\n"
                "for it: read the line on each before putting the words in someone's mouth.\n")}
   {:path ["line"] :phase 2
    :summary "one line in context: its file, timecode and proxy"
    :args [{:arg "id" :doc "a line id from search"}]
    :flags (into [{:flag "--context" :value "n" :parse :int :default 3 :doc "lines either side (default 3)"}]
                 (output-flags))
    :examples ["blackbox line <id>" "blackbox line <id> --context 1"]}
   {:path ["transcript"] :phase 2
    :summary "a file's transcript, line by line"
    :args [{:arg "file" :doc "file name, part of its path, or clip id"}]
    :flags (-> [(limit-flag 40 "lines")] (into (scope-flags false)) (into (output-flags false)))
    :examples ["blackbox transcript C5274.MP4" "blackbox transcript C5274.MP4 --full"]}
   {:path ["footage"] :phase 2
    :summary "the files in scope: day, length, lines, and the camera, resolution and frame rate"
    :flags (-> [(limit-flag 50 "files") person-flag] (into (scope-flags)) (into media-flags) (into (output-flags)))
    :examples ["blackbox footage --month 2026-09" "blackbox footage --video --fields all"
               "blackbox footage --device fx3 --slow-motion" "blackbox footage --res 4k+ --fps 50+ --month 2026-11"
               "blackbox footage --person <name> --fields file,day,heard,seen,heard_at,seen_at"]
    :about (str "Black Box reads each original's own metadata on the mini (media_meta/probe): the camera or recorder,\n"
                "the rate it was shot at, slow motion, resolution, codec, bitrate. fps is the shooting rate; slow_motion\n"
                "is 5x for S&Q that plays slow as it is, conform for a high-frame-rate file to conform. Files nothing is\n"
                "said in (slow motion records no sound) are listed too, with 0 lines; a cut list takes them by name.\n")}
   {:path ["edl" "new"] :phase 3
    :summary "a cut list → a rough cut for mpv (proxies only) and cut.edl for Resolve"
    :args [{:arg "cutlist" :doc "a cut list file, or - for stdin"}]
    :flags (-> [{:flag "--title" :value "text" :doc "the cut's title (or `title:` in the cut list)"}
                {:flag "--dry-run" :doc "check and show the cut; write nothing"}
                {:flag "--play" :doc "render it (edit.mp4 in its folder) and open it"}
                {:flag "--no-render" :doc "don't render edit.mp4 now (--play or `edl show --play` render it later)"}
                {:flag "--audio-only" :doc "keep a recorder's clips as sound alone (by default each becomes the clip of a camera heard with it, the recorder synced under it)"}
                version-flag]
               (into (output-flags false)))
    :examples ["blackbox edl new cut.txt --dry-run" "blackbox edl new - --play < cut.txt"]
    :about cutlist/help}
   {:path ["edl" "list"] :phase 3
    :summary "EDLs made on this Mac, newest first"
    :flags (into [(limit-flag 20 "EDLs")] (output-flags))
    :examples ["blackbox edl list" "blackbox edl list --fields all"]}
   {:path ["edl" "show"] :phase 3
    :summary "one EDL's clips and files"
    :args [{:arg "id" :doc "its id, or part of it, from `blackbox edl list`"}]
    :flags (into [{:flag "--play" :doc "open the cut in mpv"}] (output-flags false))
    :examples ["blackbox edl show <id>" "blackbox edl show <id> --play"]}
   {:path ["edl" "build"] :phase 11
    :summary "have the mini build the cut as a new Resolve project: originals, recorders' audio synced, proxies linked"
    :args [{:arg "id" :doc "its id, or part of it, from `blackbox edl list`"}]
    :flags (output-flags false)
    :examples ["blackbox edl build <id>" "blackbox edl show <id>   (how the build is going)"]
    :about (str "Black Box on this Mac carries the request to the mini, which builds the project in Resolve's\n"
                "\"Black Box cuts\" folder, named \"<title> (<id>)\". Each cut is built once; `edl show` gives its state.\n")}
   {:path ["online"] :phase 15
    :summary "an edit → a new DaVinci Resolve timeline on this Mac, from the source files, with pre- and post-roll"
    :args [{:arg "edit" :optional true :doc "an edit's id (or part of it) from `blackbox edl list`, or a cut list file, or - for stdin (or --timeline)"}]
    :flags (-> [{:flag "--pre" :value "s" :default "2" :doc "seconds before each clip's in (default 2; a clip's own `pre` first)"}
                {:flag "--post" :value "s" :default "2" :doc "seconds after each clip's out (default 2; a clip's own `post` first)"}
                {:flag "--into" :value "auto|current|new-project" :default "auto"
                 :doc "auto (default): the open project (an untitled one too), or a new one when Resolve wasn't running; current; new-project"}
                {:flag "--db" :value "name" :doc "the Resolve database to use (`local` for this Mac's); default the current one"}
                {:flag "--originals" :value "folder" :doc "where the NAS's media/ folder is mounted, if not where the index says"}
                {:flag "--timeline" :doc "instead of an edit: online the timeline open in Resolve, built from proxies, in place (away from the NAS its parts come from Black Box Source first; then each proxy clip is linked to its original)"}
                {:flag "--proxies" :doc "build the timeline from the proxies, at once: nothing fetched (away from the NAS, for a rough cut; its originals come later)"}
                {:flag "--no-fetch" :doc "away from the NAS: don't ask Black Box Source for the clips (only those already on this Mac are used)"}
                {:flag "--fetch-missing" :doc "at the office: clips not on the NAS yet come from Black Box Source (only the parts the edit needs, kept on this Mac; a later online moves them to the NAS's file once it's there)"}
                {:flag "--timeout" :value "minutes" :parse :int :default 60 :doc "away from the NAS: how long to wait for the clips (default 60)"}
                {:flag "--no-proxies" :doc "don't link the proxies to the originals"}
                {:flag "--no-audio" :doc "don't lay in the recorders synced with each clip (A2 up)"}
                {:flag "--subtitles-in" :value "en|spoken" :default "en"
                 :doc "the subtitles' language: en (default; a line said in another language as its English) or spoken (as said)"}
                {:flag "--no-subtitles" :doc "don't put what's said on the timeline's subtitle track"}
                {:flag "--no-spoken-subtitles" :doc "no second subtitle track with the words as they were said (it's laid above, hidden, when the first is in another language)"}
                {:flag "--title" :value "text" :doc "for a cut list: the edit's title (or `title:` in the cut list)"}
                {:flag "--no-render" :doc "for a cut list: don't render the new edit's edit.mp4"}
                {:flag "--audio-only" :doc "for a cut list: keep a recorder's clips as sound alone (by default each becomes the clip of a camera heard with it, the recorder synced under it)"}
                {:flag "--dry-run" :doc "check and show the clips with their pre- and post-roll; write nothing, don't open Resolve"}
                version-flag]
               (into (output-flags false)))
    :examples ["blackbox online <edit id>" "blackbox online <edit id> --pre 1 --post 3 --into new-project"
               "blackbox online cut.txt --dry-run" "blackbox online - < cut.json" "blackbox online <edit id> --db local"]
    :about (str "Each clip goes back from its proxy to the camera original (the same timecode) and gets its pre- and\n"
                "post-roll, clamped to the file. The edit's folder gets an EDL for it (online-<time>.edl), and Resolve\n"
                "on this Mac (started if it isn't running) imports the originals into a Media Pool folder\n"
                "\"Black Box/<id>\", links their proxies and places each clip on a new timeline, ready to grade. If the\n"
                "EDL doesn't link every clip to its original, the clips are placed by frame instead. Nothing in Resolve\n"
                "is changed or deleted; a name already taken gets a number. A cut list is saved as an edit first, as\n"
                "`edl new` saves it. Resolve must allow scripts: Preferences → System → General → External scripting\n"
                "using → Local.\n\n"
                "Away from the NAS (Black Box points /VideoSource at this Mac's remote folder), it first asks Black Box\n"
                "Source, through Black Box, for each clip and synced recorder with its roll: each comes as a partial\n"
                "original, the original's own file at its own path with only the edit's part filled in, so the\n"
                "timeline is the same one the NAS gives. It waits until they're here (minutes: run it in the\n"
                "background), then builds the timeline; run again, it waits for the same request instead of asking\n"
                "again. Back at the office the same project plays from the NAS, nothing to relink.\n")}
   {:path ["frame"] :phase 4
    :summary "a frame as a JPEG, pulled from the proxy into this Mac's cache; prints its path"
    :args [{:arg "what" :doc "a frame id, a shot id (its best moment), a line id (its start), or a file (name, part of its path, or clip id)"}]
    :flags (-> [{:flag "--at" :value "time" :doc "for a file: the moment (s, m:ss or h:mm:ss; default 0)"}
                {:flag "--width" :value "px" :parse :int :default 960 :doc "pixels wide (default 960; 0: the proxy's)"}
                {:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "for a file: only this day (repeatable)"}
                {:flag "--path" :value "text" :doc "for a file: only paths containing this"}]
               (into (output-flags false)))
    :examples ["blackbox frame <frame id>" "blackbox frame <shot id>" "blackbox frame <line id>" "blackbox frame C5274.MP4 --at 0:21.5"
               "blackbox frame <line id> --width 0"]
    :about (str "A recorder (sound only) has no picture: a recorder's line or file shows the picture of a camera heard\n"
                "with it at that moment (the sync map), the speaker's face on screen first; `picture` says which camera\n"
                "and when. With no camera heard with it, it's error.code audio-only.\n")}
   {:path ["still" "new"] :phase 12
    :summary "stills from the originals, native size, in a look: the mini renders them (minutes); still show has the paths"
    :args [{:arg "what" :many true :doc "a frame id, a line id, or file@time (as `frame` takes them); add =name to name the file, ~white=x,y or ~gains=r,g,b to balance it"}]
    :flags (-> [{:flag "--look" :value "filmic|neutral|rec709|log" :default "filmic"
                 :doc "filmic: a film curve, split toning and grain (default); neutral: gentle and slightly warm; rec709: the camera's conversion only; log: ungraded"}
                {:flag "--tiff" :doc "a 16-bit TIFF beside each JPEG"}
                {:flag "--out" :value "folder" :doc "also copy each still here when it's done (never over a file)"}]
               (into (output-flags false)))
    :examples ["blackbox still new <frame id>" "blackbox still new C5274.MP4@40=unloading <line id>=quote --look rec709"
               "blackbox still new <frame id>=hero --out ~/site/media-inbox"
               "blackbox still new C5274.MP4@40=unloading~white=0.6,0.56 --look filmic"
               "blackbox still show <id>"]
    :about (str "Find the moment first with search, look and frame (proxies, on this Mac). Black Box carries the request\n"
                "to the Mac mini, which renders each frame from the original camera file at its own resolution, in the\n"
                "look's fixed grade, and brings the files back to this Mac. Nothing on this Mac reads an original.\n"
                "\n"
                "A look never guesses a white balance: a warm or cool shot is how the camera was set. To correct one,\n"
                "add ~white=x,y (a point that is white or grey in the scene, as fractions of the frame's width and\n"
                "height, 0,0 top left: the mini makes it neutral) or ~gains=r,g,b (0.25 to 4). Brightness is kept.\n"
                "`still show` reports the gains used (balance), to reuse as ~gains for other frames of the shot.\n")}
   {:path ["still" "show"] :phase 12
    :summary "a stills request: its state and the paths of the files that have come back (--wait until they have)"
    :args [{:arg "id" :doc "its id, or part of it, from `blackbox still list`"}]
    :flags (into [{:flag "--wait" :doc "ask again every few seconds until every still is done or failed"}
                  {:flag "--timeout" :value "minutes" :parse :int :default 60 :doc "how long --wait waits (default 60)"}]
                 (output-flags false))
    :examples ["blackbox still show <id>" "blackbox still show <id> --wait   (run it in the background)"]}
   {:path ["still" "list"] :phase 12
    :summary "stills requests made on this Mac, newest first"
    :flags (into [(limit-flag 20 "requests")] (output-flags false))
    :examples ["blackbox still list"]}
   {:path ["look"] :phase 5
    :summary "frames by what's in the picture, best first (every frame scored; Black Box reads the words)"
    :args [{:arg "words" :many true :doc "what to look for, e.g. two people at a table"}]
    :flags (-> picture-flags (into (output-flags)))
    :examples ["blackbox look boat on the lagoon" "blackbox look hands carving stone --month 2026-09 --per-clip 2"
               "blackbox look sunset --html"]}
   {:path ["like"] :phase 5
    :summary "frames, voices or faces like one, from other clips, best first"
    :args [{:arg "id" :doc "a frame id (frames), a line id (its voice) or a face id (faces)"}]
    :flags (-> picture-flags (into (output-flags)))
    :examples ["blackbox like <frame id>" "blackbox like <frame id> --day 2026-09-16 --open" "blackbox like <line id>"
               "blackbox like <face id> --per-clip 0"]}
   {:path ["source"] :phase 14
    :summary "the original of a screenshot, thumbnail or crop: Black Box finds and confirms it (photos and footage)"
    :args [{:arg "picture" :many true :doc "the copy, a file on this Mac (JPEG, PNG, HEIC, TIFF …); several at once"}]
    :flags (-> [{:flag "--candidates" :value "n" :parse :int :default 60 :doc "look-alikes to check (default 60)"}
                {:flag "--max-diff" :value "x" :default "0.1" :doc "share of pixels that may differ (default 0.1)"}]
               (into (output-flags)))
    :examples ["blackbox source ~/Desktop/screenshot.png" "blackbox source a.jpg b.png --fields all"
               "blackbox source crop.png --candidates 200"]
    :about (str "Black Box (0.43.0 or later) does the work on this Mac: its picture search picks look-alikes from the\n"
                "index of every frame and photo, then checks each against the copy point by point and pixel by pixel.\n"
                "matches are confirmed copies, best first (best; near-identical: within 0.01 of the best, a burst or\n"
                "a tripod; same picture). similar are look-alikes it couldn't confirm. id is the picture index's frame\n"
                "(for `frame`, `like`, `still new`); original is the file's path on the NAS, shown, never opened.\n"
                "It finds copies, not ideas: for pictures like a reference, use `look` or `like`.\n")}
   {:path ["original"] :phase 14
    :summary "a copy of an original on this Mac, with its .xmp, to open and edit safely (the original is only read)"
    :args [{:arg "what" :many true :doc "a frame or photo id, a line id or a file name; several at once"}]
    :flags (-> [{:flag "--open" :doc "open the copies (in each file's default app, or --app)"}
                {:flag "--app" :value "name" :doc "the app to open them in, e.g. \"Adobe Lightroom\""}
                {:flag "--to" :value "folder" :doc "copy into a new folder here (default: this Mac's temporary folder)"}]
               (into (output-flags false)))
    :examples ["blackbox original <photo id> --open --app \"Adobe Lightroom\"" "blackbox original P0001.ARW --to ~/Desktop"
               "blackbox original <frame id> <line id>"]
    :about (str "Reads each original from the NAS through /VideoSource (Black Box keeps it the same on every Mac) and\n"
                "copies it, with the sidecars beside it (a raw's .xmp), into a new folder: nothing is ever written on\n"
                "the NAS, and an app that writes beside its files (Lightroom's XMP) writes beside the copies. A clip's\n"
                "original can be gigabytes; for a picture from it, `still new` is quicker.\n")}
   {:path ["photos"] :phase 14
    :summary "photos (a photo camera's or a phone's, raw or not): every one in scope, newest first, or by what's in them"
    :args [{:arg "words" :many true :optional true :doc "what's in them, e.g. sculpture on the beach at dusk"}]
    :flags (-> [{:flag "--all" :doc "every word must match"}
                {:flag "--camera" :value "text" :doc "only photos from this camera or lens (make, model or lens: a7c, iphone, 35mm)"}
                {:flag "--min-print" :value "n" :parse :int :doc "only photos Black Box says would print at least this well (1 to 5)"}
                (limit-flag 20 "photos")
                {:flag "--month" :value "YYYY-MM" :repeat true :doc "only this month (repeatable)"}
                {:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "only this day (repeatable)"}
                {:flag "--path" :value "text" :doc "only photos whose path contains this, e.g. images/camb"}
                {:flag "--person" :value "name" :doc "only photos this person is in (by face, as Black Box names them)"}]
               (into (output-flags)))
    :examples ["blackbox photos --month 2026-11" "blackbox photos sculpture beach dusk --min-print 4"
               "blackbox photos portrait --camera iphone --fields all" "blackbox photos --person Mara --min-print 4"]
    :about (str "Every photo is in the picture index (`look --photos` and `like --photos` search them by the picture);
"
                "Black Box also describes them on the mini (Gemini: what's in it, subjects, setting, framing, tags, the
"
                "picture's quality and how well it would print, 1 to 5), which words here search. Each id is the photo's
"
                "frame (k7f3q2ab.f1): `frame` shows it, `still new` has the mini develop the original full size (raw too).
")}
   {:path ["shots"] :phase 13
    :summary "shots by what happens in them (the shot logs): framing, the camera's move, the action, the best moment, issues"
    :args [{:arg "words" :many true :optional true :doc "what happens, e.g. hands carving stone (optional with a filter)"}]
    :flags (-> [{:flag "--all" :doc "every word must match"}
                {:flag "--camera" :value "move" :doc "only this camera move: static, handheld, pan, tilt, follow, tracking, zoom…"}
                {:flag "--framing" :value "wide|medium|close" :repeat true :doc "only this framing (repeatable)"}
                {:flag "--clean" :doc "only shots with no issues logged"}
                {:flag "--file" :value "file" :doc "only this file's shots (name or part of its path)"}
                (limit-flag 20 "shots")
                {:flag "--per-clip" :value "n" :parse :int :default 2 :doc "at most n shots from one clip (default 2; 0: no limit; --file: all)"}
                {:flag "--month" :value "YYYY-MM" :repeat true :doc "only this month (repeatable)"}
                {:flag "--day" :value "YYYY-MM-DD" :repeat true :doc "only this day (repeatable)"}
                {:flag "--path" :value "text" :doc "only files whose path contains this, e.g. src/fx3"}]
               (into media-flags)
               (into (output-flags)))
    :examples ["blackbox shots hands carving stone" "blackbox shots boat lagoon --camera pan --framing wide"
               "blackbox shots --file C5274.MP4 --day 2026-09-16" "blackbox shots workshop --clean --fields all"]
    :about (str "Black Box logs every clip's shots on the mini (Gemini, from the proxy with its sound): where each shot\n"
                "starts and ends, its framing and camera move, what happens, its best few seconds and why, and issues\n"
                "(shake, focus, flat log look…). Words match the action, the reason, the issues and the clip's summary\n"
                "and tags. A shot id (k7f3q2ab.s3) in a cut list plays its best moment; `k7f3q2ab.s3 whole`, all of it.\n")}
   {:path ["people"] :phase 8
    :summary "the names Black Box publishes: who is heard and seen in how many clips"
    :flags (output-flags)
    :examples ["blackbox people" "blackbox people --fields all"]}
   {:path ["whose"] :phase 8
    :summary "who a voice or a face may be: the names file's answer, and everyone scored by print"
    :args [{:arg "id" :doc "a line id (its speaker's voice) or a face id (from frame or like)"}]
    :flags (into [(limit-flag 5 "people")] (output-flags false))
    :examples ["blackbox whose <line id>" "blackbox whose <face id>"]}
   {:path ["review" "new"] :phase 18
    :summary "a selects review: a page of the clips on their proxies, each with its words, and Import into Resolve"
    :args [{:arg "selects" :doc "a cut list (file or - for stdin); `group: B-roll` lines make its sections"}]
    :flags (-> [{:flag "--title" :value "text" :doc "the review's title (or `title:` in the cut list)"}
                {:flag "--open" :doc "open it in the browser now, from the review server (returns at once)"}
                {:flag "--read-in" :value "code" :default "en"
                 :doc "the editor's language (en, it…): the page reads in it; clips said in another are marked, with their English when it's en"}
                {:flag "--subtitles-in" :value "en|spoken" :default "en"
                 :doc "the subtitles Import puts in Resolve: en (default; a line said in another language as its English) or spoken (as said)"}
                {:flag "--language" :value "code" :doc "the old name of --read-in"}
                {:flag "--dry-run" :doc "check the selects and show them; write nothing"}
                {:flag "--audio-only" :doc "keep a recorder's clips as sound alone (by default each becomes the clip of a camera heard with it, the recorder synced under it)"}
                version-flag]
               (into (output-flags false)))
    :examples ["blackbox review new selects.txt --dry-run" "blackbox review new - --open < selects.txt"]
    :about (str "The review is kept in ~/Black Box/reviews/<id>/: review.html, review.json and a thumbnail per clip.\n"
                "Each clip plays its proxy with its words under it (a line said in Italian as its English, with the\n"
                "Italian word for word under it); a click opens the clip with its file's whole transcript, a word\n"
                "jumps there, and i/o trim it. Selected clips (s) go to Resolve with Import (i): `online`, from the originals,\n"
                "with pre- and post-roll and the recorders synced. Importing needs the page served (--open, or\n"
                "`review open`), on 127.0.0.1 only; review.html from Finder plays and reads but can't import.\n"
                "Reviews are never deleted by blackbox: delete a folder in Finder to free its space.\n")}
   {:path ["review" "open"] :phase 18
    :summary "open a review in the browser, with Import into Resolve; returns at once"
    :args [{:arg "id" :doc "a review's id (or part of it) from `blackbox review list`"}]
    :flags (output-flags false)
    :examples ["blackbox review open <id>"]
    :about (str "One review server on this Mac (127.0.0.1, port 7387) serves every review, each at its own address,\n"
                "so several can be open in tabs at once. `review open` starts it when it isn't running, apart from\n"
                "the command, and returns; a running one is kept, so pages already open keep working (one made by an\n"
                "older blackbox is replaced on the same port and its pages reconnect). It stops itself after 24 hours\n"
                "with no page calling. Never stop it to open another review.\n")}
   {:path ["review" "serve"] :phase 18
    :summary "the review server itself, in this process (`review open` starts it on its own; this shows why it won't)"
    :flags (into [{:flag "--port" :value "n" :parse :int :default 7387 :doc "the port (default 7387; a free one when it's taken)"}]
                 (output-flags false))
    :examples ["blackbox review serve"]}
   {:path ["review" "list"] :phase 18
    :summary "the selects reviews, newest first"
    :flags (into [(limit-flag 20 "reviews")] (output-flags))
    :examples ["blackbox review list"]}
   {:path ["tutorial"] :phase 16
    :summary "what an editor can do with Black Box, lesson by lesson: what to ask, the commands behind it, tips"
    :args [{:arg "lesson" :optional true :doc "a lesson's id (start, said, people, picture, shots, cut, review, online, project, source, stills), all, or new (what's new, by version)"}]
    :flags (into [{:flag "--open" :doc "the animated tutorial, opened in the browser (every lesson, every command, what's new)"}
                  {:flag "--html" :doc "write the animated tutorial's page and print its path; don't open it"}]
                 (output-flags false))
    :examples ["blackbox tutorial --open" "blackbox tutorial" "blackbox tutorial online" "blackbox tutorial new"]}
   {:path ["update"] :phase 18
    :summary "have Black Box install the newest blackbox now (it also checks every few minutes by itself)"
    :flags (output-flags false)
    :examples ["blackbox update"]
    :about (str "Black Box downloads the newest release, checks it, and switches this Mac to it, with the agent skill.\n"
                "A release that needs a newer Black Box waits until Black Box is updated.\n")}
   {:path ["setup" "skill-check"] :phase 17
    :summary "for the hook `setup agent` installs: tells a running session when a newer skill was installed"
    :flags [{:flag "--agent" :value "claude|codex" :default "claude" :doc "whose skill to check (default claude)"}]
    :examples ["blackbox setup skill-check --agent claude < hook.json"]
    :about "Reads the hook's JSON on stdin; prints nothing, or one line telling the agent to re-read the skill.\n"}
   {:path ["setup" "agent"] :phase 6
    :summary "install the Agent Skill and the session hook"
    :flags (output-flags false)
    :examples ["blackbox setup agent"]}])

(defn find-command
  "The command `words` start with, and the words left after it: [spec rest], or nil."
  [words]
  (some (fn [{:keys [path] :as spec}]
          (when (= path (take (count path) words))
            [spec (vec (drop (count path) words))]))
        commands))

(defn group-of
  "The commands under `word` when it names a group (edl, setup) rather than a command, else nil."
  [word]
  (seq (filter #(and (= word (first (:path %))) (< 1 (count (:path %)))) commands)))

(defn command-name
  "`blackbox edl new`, as help and errors spell it."
  [spec]
  (str "blackbox " (str/join " " (:path spec))))

(defn- flag-usage [{:keys [flag value]}]
  (if value (str flag " <" value ">") flag))

(defn- arg-usage [{:keys [arg many optional]}]
  (if optional (str "[" arg (when many "…") "]") (str "<" arg (when many "…") ">")))

(defn- usage-help
  "Next steps for a usage error on `spec`: its valid flags inline, so the agent corrects in one turn."
  [spec]
  [(str "Valid flags for `" (command-name spec) "`: " (str/join ", " (map flag-usage (:flags spec)))
        " (--help always allowed)")
   (str "Run `" (command-name spec) " --help` for the options")])

(defn usage!
  "Stops with a usage error (exit 2) about `spec`."
  [spec message]
  (out/fail! "usage" message {:help (usage-help spec)}))

(defn help-text
  "The concise reference for one command: arguments, flags with defaults, examples."
  [{:keys [summary args flags examples about] :as spec}]
  (let [rows (concat (map (juxt arg-usage :doc) args) (map (juxt flag-usage :doc) flags))
        width (+ 2 (apply max 0 (map (comp count first) rows)))]
    (str (command-name spec) (apply str (map #(str " " (arg-usage %)) args)) ": " summary "\n\n"
         (apply str (map (fn [[k doc]] (str "  " k (apply str (repeat (- width (count k)) " ")) doc "\n")) rows))
         "  --help" (apply str (repeat (- width 6) " ")) "this help\n"
         "\nExamples:\n"
         (apply str (map #(str "  " % "\n") examples))
         (when about (str "\n" about)))))

(defn- flag-key [flag] (keyword (subs flag 2)))

(defn- defaults [spec]
  (into {} (keep (fn [{:keys [flag default]}] (when (some? default) [(flag-key flag) default]))) (:flags spec)))

(defn- value-of
  "A flag's value read as its spec says, or a usage error."
  [spec {:keys [flag parse]} v]
  (case parse
    :int (or (parse-long v) (usage! spec (str flag " needs a whole number, not '" v "'")))
    v))

(defn- flag-token? [t]
  (and (str/starts-with? t "-") (not= t "-")))

(defn- read-tokens
  "Splits `tokens` into flags (by key) and arguments; collects unknown flags rather than stopping at the first."
  [spec tokens]
  (let [known (into {} (map (juxt :flag identity)) (:flags spec))]
    (loop [opts (defaults spec) args [] unknown [] [t & more :as ts] tokens]
      (cond
        (empty? ts) {:opts opts :args args :unknown unknown}
        (= t "--") (recur opts (into args more) unknown nil)
        (flag-token? t)
        (let [[flag inline] (str/split t #"=" 2)
              {:keys [value repeat] :as f} (known flag)
              k (when f (flag-key flag))]
          (cond
            (nil? f) (recur opts args (conj unknown flag) more)
            (and (:once f) (contains? opts k)) (usage! spec (str "Use " flag " only once."))
            (not value) (if inline
                          (usage! spec (str flag " takes no value"))
                          (recur (assoc opts k true) args unknown more))
            :else
            (let [v (or inline (when-not (some-> (first more) flag-token?) (first more)))
                  more (if inline more (rest more))]
              (when (nil? v) (usage! spec (str flag " needs a value: <" value ">")))
              (let [v (value-of spec f v)]
                (recur (if repeat (update opts k (fnil conj []) v) (assoc opts k v)) args unknown more)))))
        :else (recur opts (conj args t) unknown more)))))

(defn- bind-args
  "The arguments by name, or a usage error when one is missing or one too many."
  [spec args]
  (let [specs (:args spec)
        {:keys [arg many]} (last specs)
        fixed (if many (butlast specs) specs)
        required (remove :optional specs)]
    (when (< (count args) (count required))
      (usage! spec (str "`" (command-name spec) "` needs " (str/join " " (map arg-usage (drop (count args) required))))))
    (when (and (not many) (> (count args) (count specs)))
      (usage! spec (str "unexpected argument '" (nth args (count specs)) "' for `" (command-name spec) "`")))
    (cond-> (zipmap (map (comp keyword :arg) fixed) args)
      many (assoc (keyword arg) (vec (drop (count fixed) args))))))

(defn parse
  "Reads `tokens` (what follows the command's words) against `spec`: {:opts :args}, or {:help true} when --help or
  -h is anywhere. Throws a usage error otherwise wrong."
  [spec tokens]
  (if (some #{"--help" "-h"} tokens)
    {:help true}
    (let [{:keys [opts args unknown]} (read-tokens spec tokens)]
      (when (seq unknown)
        (usage! spec (str "unknown flag" (when (next unknown) "s") " " (str/join ", " unknown)
                          " for `" (command-name spec) "`")))
      (when-let [f (:format opts)]
        (when-not (formats f)
          (usage! spec (str "--format " f ": use toon, json or edn"))))
      {:opts opts :args (bind-args spec args)})))
