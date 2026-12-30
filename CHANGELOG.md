# Changelog

## 0.1.67 (2026-12-30)

- After a top-up, use `blackbox backfill retries` to review a month’s payment failures and
  `backfill reset-retries` to resume existing work. The server keeps the original attempts.
  MCP includes the review by default. Resetting requires `--allow-retry-reset` and the review
  digest. Requires Black Box 0.59.0 on both Macs.

## 0.1.66 (2026-12-29)

- Follow each active file with `blackbox backfill status --view active`. See measured progress and time
  left for the current phase, alongside separate FileFlows activity.
- Use `--view stages`, `--view attempts` and `--view issues` to distinguish finished work, skips,
  retry limits and recoveries. The read-only MCP status tool accepts the same views.
- The Black Box skill for Codex and Claude explains how to read these results and check uncertain
  submissions. Older servers can omit details.

## 0.1.65 (2026-12-28)

- Find missing work from saved server scans with `blackbox backfill gaps`. Filter by date, kind, step
  or reason and inspect filenames. Use `blackbox mcp` to give an agent read-only tools by default.
- Stage, edit and review independent cards with the running Black Box app. Only a separate confirmed
  submission sends work to the server. Requires Black Box 0.54.0 on both Macs.

## 0.1.64 (2026-12-28)

- Choose video proxies and audio copies separately. Preview affected files with `blackbox backfill files`
  and follow the server queue, FileFlows and recent results with `blackbox backfill status`.

## 0.1.63 (2026-12-28)

- Editors can check server coverage, review and queue missing work by date and media type through Black Box.
  The local index also counts video proxies, audio copies and photo JPEGs, including online-only files.

## 0.1.62 (2026-12-17)

- Companion transcripts (`media_meta/transcripts/<provider>/<setup>`, such as `deepgram/nova-3-hy` for Armenian and any
  future language outside Deepgram `multi`) are now indexed and replace the main transcript's lines inside `covers` in
  reviews, `transcript`, and Resolve subtitles, with each companion's own translation and language tag.
- Language flagging now prefers the translation's language over `multi`'s raw cue tag, and synced camera/recorder
  companion lines suppress overlapping garbled `multi` lines.
- The selects review page adds Armenian (`Noto Sans Armenian`, `Mshtakan`) and per-language local system font families
  and writing direction (`ltr`/`rtl`) for all major scripts, tags each line with its own language, and catches
  wrong-script source text (e.g. Arabic/Persian script on a line flagged Armenian) across every language so garbled
  script is never shown as spoken text or emitted to Resolve subtitles.
- CLI update toasts on the selects review page now fire both when an update lands while a page is open (with a Reload
  page action) and on the next visit after an update, reminding editors to say "reload skills" in open agent sessions;
  `blackbox update`, the skill-check hook and the agent skill include the same guidance.

## 0.1.61 (2026-12-15)

- On connected Macs, Black Box reports command and review activity to the Source admin log.
  Import reports each stage, outcome and a clip fingerprint. Search terms, file paths and footage stay out of these events.
- Import distinguishes a missing archive, a denied file and a missing original. Resolve can expand
  a source link without losing the clip or its subtitles. Stale archive paths no longer qualify for reuse.

- The photo tests now exercise selects and face lookup on machines without FFmpeg.

## 0.1.60 (2026-12-15)

- The selects page shows when Black Box can't verify the NAS archive or Resolve links. Import and
  `online` report the connection problem before trying to use an old path or suggesting a missing clip.

## 0.1.59 (2026-12-13)

- `online` (and the review page's Import) gives Resolve each original at `/VideoSource`, which Black Box points at
  the NAS on every Mac, at the office too. It used the path a transcript recorded, which for most clips is the
  previous NAS's, so imports failed with "none of the originals is on this Mac" after
  the move to the new NAS.
- At the office, a clip not on the NAS yet (a month still arriving from Dropbox) stops the import before Resolve,
  naming it (`not-on-nas`). The review page then offers **Get them from Black Box Source**: only the parts those
  clips need are fetched to this Mac, and Resolve is given them there. Or **Import without them**. On the command
  line: `--fetch-missing`, or `--no-fetch`.
- Once the NAS has such a file, the next import moves the Black Box bin's clips from the fetched copy to it, and a
  clip an earlier import took from the previous NAS's path to the new NAS's file. The review page says how many moved.
- At the office, a recorder not on the NAS yet is laid in from its exact copy in media_meta, with a warning.

## 0.1.58 (2026-12-04)

- The review page: Subtitles has Off beside English and As spoken, to import without a subtitle track.
- The review page's Import says what Resolve did besides the clips (clips placed one after another, subtitles left
  off, a clip it turned down) among the warnings to hover over.

## 0.1.57 (2026-12-04)

- `online` (and the review page's Import) no longer fails when Resolve turns down a clip with subtitles on ("Resolve
  placed 14 of 17 clips… run it again with --no-subtitles", which an editor importing from the review page couldn't
  do). The clips go down one after another instead, as without subtitles, and the subtitles are left for File →
  Import → Subtitle (the .srt is in the edit's folder).
- A clip ending a frame or two past the last frame Resolve counts in its file goes down ending there.
- A clip Resolve still turns down is named ("clip 5 (C0001.MP4)"), and the steps log beside the plan says its frames
  and the file's, to find out why.

## 0.1.56 (2026-12-02)

- Recorders are no longer dropped without a word when an edit is onlined (`online`, `online --proxies`, the review
  page's Import):
  - **A clip that runs to the end of its file keeps its recorder.** Black Box rounds the time a recorder covers to a
    hundredth of a second (103.1 for a file of 103.103), and a clip reaching past that lost its recorder.
  - **A recorder that started or stopped during a clip** is laid under the part it heard, at its place (one file
    after another when a recorder's files split the clip), and a warning says what it didn't cover. It was left out.
  - **Every recorder left out is named:** one too unsure, one that heard under half a second of the clip, and one
    whose timecode says it was recording then though Black Box's sync map doesn't pair it ("ask Black Box").
- Pairs Black Box matched by timecode (`timecode+waveform`, `timecode`; coming in Black Box's engine) are trusted at
  any confidence. `synced_audio` says how many came by timecode.
- A recorder's line becomes a camera's clip only through a pair sure enough for `online` to lay the recorder under it
  (it took any pair, and the online then left the recorder out).

## 0.1.55 (2026-12-02)

- `online --timeline` links as it goes: away from the NAS, each file's clips are linked in Resolve as soon as all its
  parts are on the Mac, while the rest still come (it waited for every part before). Clips still proxies turn
  Yellow in Resolve when it starts, and Green once they play the originals (only where the editor gave no colour).
- Black Box's panel says why a request has the parts it has: this timeline's clips, and what other timelines use of
  the same files; and how many clips play the originals already.

## 0.1.54 (2026-12-01)

- The review page: a span dragged on the timeline stands out over the in and out too: its sound and lines are drawn
  in ink, over a band of ink, between solid edges (it was a faint white wash, lost on the gold).

## 0.1.53 (2026-12-01)

- Recorders play whole in Resolve: away from the NAS, `online`, `online --proxies` (the review page's Import) and
  `online --timeline` give Resolve each recorder at /AssetSource (media_meta's exact copy of its whole WAV), never
  fetched in parts. An import no longer reuses an earlier online's partial original of the same WAV, which was
  silent outside the parts fetched for that online (the lav track came in empty). `online --timeline` moves a
  recorder left at /VideoSource there. A recorder reused from the project counts as placed.

## 0.1.52 (2026-12-01)

- Selects and cuts are pictures: in a cut list (`edl new`, `review new`, `online`), a recorder's clip becomes the
  clip of the camera heard with it at that moment (by the sync map, the speaker's face on screen first), with the
  same words; `online` and the review page's Import lay the recorder in synced under it, as for any camera. A
  moment no camera was heard with stays sound only, with a warning. `--audio-only` keeps recorder clips as sound.

## 0.1.51 (2026-12-01)

- `online` and `online --timeline` tell Black Box (0.47 and later) how they're going: the menu bar icon, the panel and
  a toast show the steps (asking Black Box Source, preparing, downloading, linking or importing into Resolve) and
  how it ended (`BlackBox --cli notice`). Best effort: an older Black Box is left alone.

## 0.1.50 (2026-12-01)

- `online --timeline`: the timeline open in Resolve, built from proxies, onlined in place. It finds the clips that
  are proxies from media_meta and the frames every timeline in the project uses of them; away from the NAS it asks
  Black Box Source for those parts (with roll) and waits; then it links each clip to its original at
  `/VideoSource/<path>` (Resolve's LinkFullResolutionMedia; a recorder's, whose copy is the whole WAV, by
  ReplaceClip). At the office it only links. `--dry-run` says what would come. Run again after adding clips: only
  those are fetched. A request that ended with some parts failed is asked again rather than waited for.

- The review page's bar lines up: its settings wrap as left-aligned rows, and Import, with Proxies or Originals away
  from the NAS beside it, stays at the bottom right. The button says what it imports ("Import proxies").

## 0.1.49 (2026-11-30)

- `online --proxies`: the timeline from the proxies, at once (seconds), nothing fetched: each original's proxy
  stands in for it (a recorder's, its whole WAV). For a rough cut away from the NAS; the originals come later.
  Resolve links a clip imported this way to its original in place once it's on the Mac (tried on 21.2).
- The review page away from the NAS: Import brings the proxies (as `online --proxies`) unless the editor picks
  Originals, which are fetched from Black Box Source first, with how it's going shown on the page. At the office
  nothing changes. Importing originals there failed at once with "NullPointerException" in 0.1.48 (`online`
  called without `--timeout`); it now waits up to 60 minutes.

## 0.1.48 (2026-11-30)

- `online` away from the NAS: when Black Box points `/VideoSource` at this Mac's remote folder, it first asks Black
  Box Source, through Black Box (0.46.1 or later), for the edit's clips and synced recorders with their roll, waits
  until they're here (partial originals: the original's own file, only the edit's part filled in), then builds
  the timeline with each original at `/VideoSource/<its path>`, where the same project finds the NAS back at the
  office. The request is kept in the edit's folder (`online-<time>-remote.json`), so running
  it again waits for the same one. `--no-fetch` skips it; `--timeout` (minutes, default 60) bounds the wait.
- Tests never reach the Black Box installed on the Mac running them (`BLACKBOX_APP` defaults to a missing one).

- A still's look is `filmic` unless named (`still new`, Pull still in a review): most footage is shot log and exposed
  over, and `neutral` came back too bright. `--look neutral` still gives the old one. With Black Box's
  filmic/2 and neutral/2, a log frame shot over is brought down to scene grey (at most 2.5 stops, never up), and
  `still show` says by how much (`exposure`, e.g. `-1.86 EV`).
- Two stills asked for in the same second (Pull still pressed twice) no longer fail: the second gets its own folder.
- `blackbox original <id…>` copies an original, with its .xmp, from the NAS (through `/VideoSource`, the same on every
  Mac) into a new temporary folder, and `--open` (`--app "Adobe Lightroom"`) opens the copy: an app that writes
  beside its files writes beside the copy, never on the NAS. `--to <folder>` keeps the copies somewhere.

## 0.1.47 (2026-11-27)

- The originals on the NAS are read-only, no longer off limits (AGENTS.md rule 1, the skill): an agent may read,
  copy off or open one the user asks for, through the paths Black Box sets up on every Mac (`/VideoSource`,
  `/AssetSource`), never a NAS mount, and never writes there. An app that writes beside its files (Lightroom's XMP)
  gets a copy on the Mac.
- `source` puts the best original first among the confirmed copies: a raw, then a TIFF, PSD or EXR (or a camera's
  video, its frames' own source), then a PNG, then a JPEG or HEIC, larger first, then the one with more matching
  points (of a burst's frames, the one holding all of the picture). The first is `match: source`, the others
  `version`s of it, and each shows its size.
- Photos in a selects review. A cut list takes a frame id (`k7f3q2ab.f12`, from `look` or `photos`): a photo goes in
  a review as itself, marked PHOTO, whole, with its camera, size, print score, description and who's in it, and opens
  in a viewer of its own; a video's frame is the 5 s around it. A rough cut and `online` leave photos out and say so.
  The page can show clips and photos together or one kind, and Import never sends a photo.
- Pull still, in a review: `p` (or the button) asks the mini for a photo full size from its original, or for the
  frame of a clip under the playhead (in the gallery, under the mouse): a poster frame without leaving the page. A
  list on the right says when each is back, with Open.
- A review whose cut list has clips before its first `group:` showed only the grouped ones; those clips are now in
  "Clips".
- Faces in photos (Black Box 0.45.4 publishes their prints and names): a person's `faces` in `people` count the photos
  they're in, `whose` and `like` take a photo's face (`like` shows it `at` `photo`), `frame` of a photo lists its faces,
  and `photos --person Mara` lists the photos someone is in (`--fields people`: who's in each). `footage --person`
  says how many photos they're in too.

## 0.1.46 (2026-11-27)

- The tutorial's What's new is the release notes: every release's lines from this file (the jar carries it), in
  `blackbox tutorial new` and the animated page's What's new tab. The animated, narrated parts are now the featured,
  made only when asked for, not for every release.
- Photos stand beside the footage. The picture index keeps each file's kind (`photo`: a photo camera's or a phone's,
  raw ARW and DNG, JPEG, HEIC, TIFF; or `video`), and `look` and `like` show it on every row; they search both, or
  only photos with `--photos`, only footage with `--video`. A photo has no time (`at` and `tc` empty).
- `blackbox photos [words…]`: every photo in scope, newest first, or those whose description has the words, with the
  camera, size, how well it would print (1 to 5) and the description; `--camera`, `--min-print`, `--day`, `--month`,
  `--path`, `--fields all`. The descriptions are Black Box's (`photos/`, blackbox.photos/1), read into the index;
  `photos` says how many in scope are described, and `look … --photos` searches every photo's picture.
- `frame` shows a photo (it said "no frame": ffmpeg seeking in a JPEG proxy writes nothing), with what Black Box
  says of it; it also takes a photo's file name. `still new` takes a photo: the mini develops it whole from its
  original at full size (a raw too, lens corrected), named by itself (`DSC01234.jpg`).
- Into Resolve with a colon in the edit's title: Resolve turns down a timeline, bin or project named with any of
  `: / \ ? * " < > |` (it answered nothing, and the import stopped with "Resolve couldn't create the timeline"). Each
  name now goes in with a colon as a dash and the rest as spaces (`Credits: Mara` → `Credits - Mara`).
- Into Resolve without the wrong clips flashing up: to find the originals already in the project, the import handed
  Resolve the edit's EDL, which names only each clip, so Resolve took the first clip with the name (a camera's C0001
  from another card, another month) and showed it until the real timeline replaced it. Resolve is now handed the
  originals' paths and start timecodes (an XML, written beside the plan as `-probe.xml`) with every bin, finds each at
  its path, and the editor's timeline is back on screen at once; it isn't asked at all when the Black Box bin already
  holds every original. The recorders are found this way too, in any bin. The timeline is then always built clip by
  clip at each one's frame, never by importing the EDL. Tried on Resolve 21.2 with two same-named clips.

## 0.1.45 (2026-11-25)

- Subclips in a review: `a` adds a clip's in and out to the import as a subclip, and again for every other part,
  from the same clip as often as wanted, overlapping too (never the very same in and out twice). Marks changed later
  never change one already added; only a subclip's × in the queue at the top takes it out, and Clear asks for a second
  click. `s` no longer selects or deselects: it says what changed. The open clip's timeline numbers its subclips; the
  chip by its name says whether these marks are added. A review's earlier selection comes back as one subclip each.
- The review server moves to the blackbox installed after it started. Run by Black Box's launcher, it looks at the
  launcher every minute and before every import: when that runs another version, it waits for any import to finish,
  stops, and starts the installed version's server on the same port. An open page goes on with the new server and
  says to reload it for its page. An import asked of an old server isn't run; it says to press Import again in a few
  seconds. On one editor's Mac, a server started before an update went on running the old import, which hung Resolve.

## 0.1.44 (2026-11-25)

- Into Resolve, local or network projects alike: the timeline goes in the Black Box bin at the top of the project
  (each cut's originals still in a bin of their own inside it). A bin Resolve won't make (in a shared project, while
  another editor has the bin it goes in open) is said plainly (`resolve-bin`), not as a Python error.
- Into a large project, a network one above all: the originals already in the project are found by Resolve itself,
  which matches the cut's EDL to clips in every bin in one call, and each clip it picks is checked by its path. The
  build no longer asks about every clip in the project, which on a network database meant a trip to the server for
  each one. Recorders are looked for only in the Black Box bin.
- Into Resolve with the words as spoken too: when the subtitles are in English and something in the cut was said in
  another language, the timeline gets a second subtitle track above them, "As spoken", hidden, and the words as they
  were said, each at its own time, wait in the Subtitles bin: drag them onto it at the timeline's start (Resolve's
  scripting fills only one subtitle track). Turn it on to cut a line where it's said. On by default, from `online`
  and a review's Import; `--no-spoken-subtitles` leaves it out.
- The index is rebuilt by the next command when it lacks a part media_meta publishes (built by an older CLI, as
  Black Box's own copy is): a Mac indexed that way had no English for Italian lines until someone ran `blackbox index`.

## 0.1.43 (2026-11-25)

- An open clip says whether it's in the selection, beside its name and around its picture: "✓ Selected" and a mustard
  frame; "Not selected"; or, when its in or out was set but it isn't selected, a marked warning and a dashed frame.
  Nothing is added by itself: `s`, or a click on the mark, adds it.
- `/` searches the open clip's transcript: every match highlighted, ↵ goes to the first from the playhead, `n` and `p`
  to the next and previous (the playhead follows), esc closes it. Find in the transcript's head does the same.
- A click in the transcript moves the playhead and leaves it playing or paused as it was (it used to always play).
- The transcript's head: its title and buttons on one line, what it's from on the line below.
- The recorders win: when lav recorders are synced with a camera clip (confidence 0.5 and up), the clip's transcript
  is theirs, moved onto its time, in the review page and the subtitles imported into Resolve. One moment heard on two
  recorders is kept once (the fullest); people talking over each other are all kept. The camera's own lines stay only
  where no recorder heard anything, or where they say something else than the recorders (compared word by word):
  marked CAM. Replaces 0.1.42's filling only the camera's gaps.
- `bb review-dev` (for working on the CLI): this checkout's review server beside the installed one, on this Mac's
  reviews; its pages say DEV, and it leaves the installed server in charge.

## 0.1.42 (2026-11-25)

- A camera's transcript is filled from its recorders: where its own transcript has nothing (a far mic loses
  voices), the lines the lav recorders synced with it heard (Black Box's sync map, confidence 0.5 and up) are put on
  the camera's time, on the review page (marked REC) and in the subtitles imported into Resolve.
- The review's transcript says who's talking: the name Black Box gave the voice, else its label, at each turn; its
  header says how many recorders were heard with the clip.
- An open clip keeps the header: it no longer scrolls away (the gallery showing through above the clip), and its top
  row says where you are: the review's title (click it to go back) and which clip of how many, in which group.

## 0.1.41 (2026-11-25)

- The import's toast is short ("Imported into Resolve", how many clips, warnings counted and read on hover) and every
  toast has a × to close it.

## 0.1.40 (2026-11-25)

- Importing no longer shifts the open clip's player: how it's going is said in the toast (warnings in it too), and
  the bar's own status line (the review server lost or back) floats above the bar instead of growing it.

## 0.1.39 (2026-11-25)

- Subtitles laid in Resolve (`online`, and a review's Import) are in English by default: a line said in Italian goes
  on as its English (Black Box's translation), spread over the line. `--subtitles-in spoken` lays them as said; the
  review page has the same choice beside Recorders (Subtitles: English, As spoken).
- Languages named apart (docs/DESIGN.md, decision 20): spoken (what a line was said in), `--read-in` (the editor's
  language, the review page's; `--language` is its old name and still works) and `--subtitles-in` (the subtitles in
  Resolve, the audience's). `review new` prints and keeps `read_in` and `subtitles_in`.

## 0.1.38 (2026-11-25)

- A card opens where the mouse was on it: the scrub point on its picture, or the word under it in its text, and plays
  on from there to its out.

## 0.1.37 (2026-11-25)

- Captions sit on a tight plate in the page's own dark, each line on its own, in the page's sans (Archivo where
  installed), balanced across lines; no drop shadow.

## 0.1.36 (2026-11-25)

- The right-click menu behaves as a system one: it opens just off the pointer and flips where it would leave the
  window; it closes on a click elsewhere, esc, the wheel or leaving the window, never because the page scrolled
  itself (a card's words following the mouse closed it); ↑ ↓ and ↵ pick from it.

## 0.1.35 (2026-11-25)

- A clip id (`k7f3q2ab`, the first part of its line ids) is taken for its file wherever a file is: `transcript`,
  `frame`, a cut list line.
- Review page: right-click a clip (a card, a shot in the strip, a closer look, the open clip) to copy its clip id,
  the id at the moment under the mouse or the playhead, the id with its in and out, or its path: what an editor pastes
  to an agent with a question.
- The open clip's heading is its place (day › folders) small, then its file name, smaller than before.
- The gallery behind an open clip no longer scrolls (its scrollbar showed, scrolling nothing); what's under a shot in
  the strip wraps instead of being cut off.

## 0.1.34 (2026-11-25)

- A closer look stays open wherever the mouse goes; space, a click outside it, or opening the shot closes it.

## 0.1.33 (2026-11-25)

- On a card's words, the mouse between two words lands on the nearer one, never back on the start of its line; on a
  line known only as a whole (its English), as far along it as the mouse is.

## 0.1.32 (2026-11-25)

- Dragging on the open clip's timeline marks a span (the picture follows the mouse); ↵ makes it the in and out, esc
  drops it, a click still just goes there. Dragged on the lines' lane, the span takes whole lines.

## 0.1.31 (2026-11-25)

- The timeline's bubble says only the line under the mouse (the time where nothing is said), and stays inside the
  timeline at either end.

## 0.1.30 (2026-11-25)

- The open clip's player is the page's own: a tall timeline of its sound's waveform with each line said marked above
  it (click one to go to it), the in and out shaded, drag anywhere to scrub with the time and line under the mouse;
  under it play, the time, the speed (in a fixed place: nothing shifts), captions, sound and full screen (`f`, or a
  double click). No browser controls: no focus rings, and ← → are always one frame. The waveform is made once per
  clip from its proxy by the review server (`/api/peaks`) and kept in this Mac's frames cache.
- The strip of shots around a clip scrolls on and on: it loads more as either end comes near, with a loader there,
  and what's on screen never moves; it slides to a shot only when that shot is opened. Its ends say First or Last
  shot. `/api/around` takes `before` and `after`.
- `s` over a shot in the strip (or in a closer look) selects that shot, and its ✓ shows at once.
- In the gallery, the mouse on a card's words puts the picture where they're said; on the picture it scrubs as before.

## 0.1.29 (2026-11-25)

- The open clip stands out in the strip: a yellow ring around it (it was drawn under the picture and lost), an OPEN
  tag, its time in bold, its in and out and the playhead moving inside it; the shots around it dimmer.

## 0.1.28 (2026-11-25)

- While a closer look is open, J K L, the arrows, Home and End drive it (backward with sound too, its speed on it);
  `o`, ↵ or a click opens the shot right there, playing on; space closes it.
- Captions: what's said, in the review's language (the English of a line said in Italian), over the open clip and
  over a closer look. `c` turns them off or on, remembered.
- A clip opened at a moment (a shot from the strip) plays on from there, instead of stopping at a review clip's out.

## 0.1.27 (2026-11-25)

- The keys sheet (`?`) is rebuilt: Gallery, Playback, Marks, Moving around and Anywhere, each key in a column of its
  own beside a short line, every row on one line; a Close button, and a click outside closes it.

## 0.1.26 (2026-11-25)

- The selection at the top shows as many clips as fit, then "+N more · View all": a panel of every selected clip in
  timeline order, each with its picture, number, length, file and note. Drag a clip (there or at the top) to move
  it, × or ⌥-click to drop it, click to open it; esc or a click outside closes the panel. Replaces 0.1.24's reel,
  which made short clips too thin to read.
- The closer look plays on, picture and sound, where the mouse rests; a click opens the clip where it has got to.

## 0.1.25 (2026-11-25)

- A closer look at a shot in the strip: space over it opens it a few times larger just above, scrubbed with sound
  (a moment of it wherever the mouse lands, finer across the larger view); a click opens it there, space or esc
  closes it. Find it small, look closer with sound, then open it.

## 0.1.24 (2026-11-25)

- In and out as in Resolve: an in marked past the out (or an out before the in) drops the other mark, instead of
  leaving a clip a tenth of a second long that stops as soon as it plays.

## 0.1.23 (2026-11-25)

- Clicking a shot in the strip opens it where it was scrubbed to, playing from there, its transcript at that line:
  the moment an editor was hunting for, not the shot's start.

## 0.1.22 (2026-11-25)

- An open clip in a review takes Resolve's keys: J K L shuttle (L again 2×, 4×, 8×, 16×; J backward, with its sound,
  cut a few seconds at a time from the proxy by the review server and reversed on the page; K held with J or L a
  frame, or slowly when held), ← → a frame (Shift: a second), ↑ ↓ the previous or next clip (Shift: the shot before
  or after, in the strip), Shift+I/O go to the in or out, ⌥I ⌥O ⌥X clear them, Home and End. A badge shows the speed.
- Import is ⌘↵ now, from either view: Shift+I is Resolve's go to in, and `i` in the gallery no longer imports.

## 0.1.21 (2026-11-25)

- The shots-around strip: every gap the same width with its length on the line (a new day by its date), Earlier
  and Later in its header, shots fading in as they load and sliding to their places when more come or another shot
  opens.
- An open clip's player sits centred over its column, not against its left edge.
- The page asks browsers not to translate it: Chrome's Translate turned 16:38 into 4:38 PM and ran keys into
  words. Keys keep their spacing either way.

## 0.1.20 (2026-11-25)

- A review's open clip has a strip under it: the shots its camera took before and after it, in the order it shot
  them (on any day), ghosted, with the time between them (a day apart, ten minutes, a quick retake) and what each
  holds (lines said or no words, slow motion, already in the review, no proxy). Hover one to scrub it, click it to
  open it with its transcript, Shift+← → to step through them; `s` adds it, trimmed with `i` and `o`, to an "Added by
  you" group that imports like the rest. From the proxies only.
- What an editor does on a review page (selected, in order; trimmed; added) survives a reload: the review server
  appends it to the review's `state.jsonl` (review.json stays as made), the browser keeps a copy, and the newer
  wins when the page opens.

## 0.1.19 (2026-11-25)

- Moving across a card scrubs its picture again, frame-exact: one player for the whole gallery moves into the card
  under the mouse (one decoder and one download however many cards; cards of one file share what it loaded), and
  the card shows its still until the player has its frame.
- The selection at the top no longer shifts: its count and length keep one width, and the chips scroll only to show
  the open clip's or one just added, never when moving between clips.
- A card's snippet fades at the top once scrolled, instead of cutting a line in half.

## 0.1.18 (2026-11-25)

- Selects reviews show a line said in Italian in English, with the Italian word for word under it: the English to
  read, the Italian lit word by word as it plays, to cut on. English, Both and As spoken at the top of the page (or
  `t`) switch between them, remembered on the Mac. Reviews made before get it too, when they're served.
- A review has a language: `review new --language <code>`, English unless said. A clip said in another is marked
  on its picture ("Italian"), its snippet says "Translated from Italian", the header counts them, and so does
  `in_another_language` in the output.
- The index reads Black Box's translations (`media_meta/translations`, `media-mgmt.translation/1`) into
  `translations.sqlite`; `index` and `status` count them. A line gets English only from a translation of the very
  transcript the index holds.
- Each card's words are one snippet to read, in English, with the Italian under it, quieter, instead of a list of
  fragments. Moving across the picture lights the line being said there (and the word, in the Italian), and the
  snippet scrolls to keep it in view.
- The review's transcript is easier to read: each line's words hang beside its time however they wrap, the speaker
  shows only where a turn starts, and the line being said is marked, not just the word.

## 0.1.17 (2026-11-24)

- Import into Resolve, "Open project": the project open in Resolve is always the one used, an untitled one too. A new
  project is made only when Resolve had to be started, or the open one is the empty Untitled Project it starts with.
- The subtitles' Media Pool item goes into `Black Box/Subtitles`, never into the cut's folder, and is no longer
  deleted after placing (0.1.15 deleted it, a step that may itself have crashed Resolve).
- Each import writes `online-<time>-steps.log` beside its EDL, a line per step as it starts. When Resolve quits
  mid-import, the error is `resolve-crashed` and says on which step ("Resolve quit while placing the subtitles"),
  where 0.1.16 said `TypeError: 'NoneType' object is not callable`.
- No new project is made when none of the originals is on this Mac (the NAS isn't mounted): it says so first.

## 0.1.16 (2026-11-24)

- Selects reviews stay open: one review server on this Mac (127.0.0.1:7387) serves every review at its own
  address, so editors can keep several in tabs, and opening another never closes one. `review open` and
  `review new --open` start it on its own when it isn't running and return at once (no background task to wait
  on or stop); its key is kept, so a review's address works across restarts, and a page whose server stopped says
  so and reconnects by itself. It stops after a day with no page calling. `blackbox review serve` runs it in the
  foreground, to see why it won't start. Reviews are kept in `~/Black Box/reviews` until someone deletes them.

## 0.1.15 (2026-11-24)

- A crash in Resolve after importing selects: the subtitles' .srt was left in the edit's bin as a subtitle item, and
  an editor dragging the bin's contents into a timeline dragged it too (Resolve crashes placing a subtitle clip
  that way). Once its lines are on the timeline, the import now removes that item, this run's own; the lines stay,
  and the .srt stays beside the EDL. Subtitles are placed only on Resolve 21 or later (tested on 21.1); before
  that, `subtitles_note` says to import the .srt by hand.

## 0.1.14 (2026-11-24)

- The camera facts give a clip nothing is said in its own start timecode (`video.timecode`) or a recorder's time of
  day (`audio.start_s`), so `cut.edl` and `online` place it by timecode like any other; only a file with neither is
  counted from 0:00, with a warning. Each original's facts come from the newest `probe/v<N>` that has it, so a
  version Black Box is still publishing never hides the rest.

## 0.1.13 (2026-11-24)

- Find footage by what shot it, from the files' own metadata (Black Box's `media_meta/probe`, ask 14; the newest
  `v<N>` folder is read): `--device fx3` (camera or recorder by name, model or make), `--slow-motion`, `--fps 120`
  (`50+`), `--res 4k` (`4k+`), `--codec`, `--bitrate 100+` on `footage`, `search`, `look`, `like` and `shots`.
  `footage` shows each file's device, resolution and frame rate (`slow_motion`: `5x`, or `conform` for high frame
  rate), and lists the files nothing is said in too. A cut list, a saved edit and a shot take a clip without a
  transcript (slow motion records no sound) by its facts; `cut.edl` counts it from 0:00 and `online` places such a
  cut by frame.

## 0.1.12 (2026-11-24)

- `online` (and a review's Import) puts what's said on the timeline's subtitle track, so editors can copy lines
  from it: every word in each clip's range, handles included, timed to the clips' frames (`subtitles_placed`;
  `--no-subtitles` leaves them out; the .srt is kept beside the EDL). With subtitles, the clips are placed by frame
  after them (Resolve only puts subtitles at a timeline's start when it's empty); recorders start on their clip's
  frame and are exactly its length. The review's toast says how many subtitles came.
- Releases are signed as they're published: `bb release` signs the manifest (Ed25519, the key only in the releasing
  Mac's keychain; `bb release-key` makes it once) and publishes `blackbox-cli.json.sig`. Black Box, with the public
  key `docs/release-key.pub` built in, installs only a signed release. Nothing is done by hand.
  `bb release X.Y.Z --sign` signs a release published before this.
- `bb release` builds and publishes from the releasing Mac and waits on nothing: GitHub's release workflow is gone
  (GitHub only re-runs the tests in the background on each push). `bb release X.Y.Z --check` checks a published
  release's download.

## 0.1.11 (2026-11-24)

- Releases reach every Mac within minutes, without waiting for a Black Box release (once Black Box has ask 13):
  each release carries a manifest, `blackbox-cli.json` (version, SHA-256, size and `min_black_box`, the oldest
  Black Box it works with), which Black Box checks every few minutes. Nothing is done by hand: GitHub's release workflow
  attests where the jar was built, and the Mac mini checks that and signs the release by itself (the key never on
  GitHub). `blackbox update` asks Black Box to check now (`unsigned`: the mini hasn't signed it yet).
  The home view says how this blackbox was installed (`installed`: bundled or updated, and Black Box's version).
- The selects review never shifts: selecting a clip (in the gallery or an open clip) moves nothing. The selected
  clips' strip keeps one height (the wheel scrolls it sideways), the open clip's video box takes the clip's own
  shape (no black bars as the space changes), and labels that change (Select/Selected, Follow/Following, the count)
  keep their width. In a narrow window the open clip's video is full width with the transcript below it.
- `bb release X.Y.Z` makes a release in one step; GitHub's release workflow builds and publishes it from the tag,
  with the CHANGELOG's notes.

## 0.1.10 (2026-11-24)

- The selects review's gallery scrubs: the mouse's place across a clip is its time from in to out (a playhead and
  the time follow it; one seek at a time, always to where the mouse is now). The open clip is unchanged.
- `online` (and a review's Import) uses originals already in the project wherever they are, the editor's own
  folders first: matched by path, or by the same path from media/ on (another mount of the NAS), never by file name
  alone. Only the rest are imported into "Black Box/<id>". The editor's clips are left as they are (no proxy linked
  to them); `originals_in_project` counts them.

## 0.1.9 (2026-11-24)

- The skill routes what editors say: a table from "teach me about Black Box", "build me selects of …", "cut me …",
  "online this", stills and sources to the command for each. Selects go to a selects review, not a rough cut. Its
  review section has the whole workflow (find, a grouped cut list, `review new - --open` in the background) and the
  page's keys as they are (`s` selects, `i` or Shift+I imports, `i`/`o` trim in an open clip); `online` says how
  recorders are reported. Its description names teaching, what's new, selects and stills.

## 0.1.8 (2026-11-24)

- `blackbox review new <selects|->` (`open`, `list`): a selects review. A cut list with `group:` sections becomes
  ~/Black Box/reviews/<id>/: a page of the clips playing their proxies, each with its words under it; a click opens
  the clip with its file's whole transcript (a word jumps there; i/o trim it). `review open` serves it on 127.0.0.1
  with a key (AGENTS.md rule 4, owner's decision 2026-11-24), and Import into Resolve sends the ticked clips to
  `online`. English under Italian lines waits for Black Box's translations (ask 12).
- `online` lays in the recorders synced with each clip, by the sync map: one block of tracks per recorder from A2,
  as wide as its channels; weak matches (confidence under 0.5) are named, not placed. `--no-audio` to skip.
- Cut lists take `group:` lines (and a JSON clip's "group").
- The tutorial has a review lesson.
- `blackbox tutorial --open` ("teach me about Black Box"): an animated tutorial in the browser, every lesson as a
  quick narrated scene (ElevenLabs voice, made by `bb narrate` and shipped as audio: the CLI never calls ElevenLabs),
  beside a panel of workflows, every command (from the flags table, so a new one shows the day it ships) and what's
  new. `blackbox tutorial new` says what's new in words; docs/EDITORS.md has it too. Tests fail when a command isn't
  taught, a release has no news, or a narration line has no audio.
- The review page and the tutorial take Walkabout's look: mono type, square corners, light and dark (auto, or chosen
  and remembered). The review's bar has labelled groups (handles as steppers, Into and Recorders as two-way
  switches), and an import's result shows as a toast over the gallery or an open clip.
- The sync map: a day whose newest file Dropbox hasn't brought down yet is read from its newest file that is here,
  not dropped; `online` (and a review's Import) brings the sync map up to date first, so recorders come synced with
  the mini's newest map.

## 0.1.7 (2026-11-24)

- A running agent session hears of a new skill: `setup agent` also installs `blackbox setup skill-check` on
  SessionStart and UserPromptSubmit (Claude Code and Codex). It notes which skill a session started with and, when
  a newer one has been installed since (Black Box runs `setup agent` when it updates), adds one line at the next
  prompt telling the agent to re-read it; otherwise it prints nothing. The installed skill carries the version that
  wrote it.
- The skill's description names onlining an edit and the tutorial, so "online that edit" or "give me the Black Box
  tutorial" loads it in a new session; "that edit" is the last one made or played (or confirmed from `edl list`).
  It also says the CLI may be newer than the skill (`blackbox --help`, `blackbox tutorial`).
- The home view shows the CLI's `version` and points to `blackbox tutorial`.

## 0.1.6 (2026-11-23)

- `blackbox tutorial [lesson|all]`: what an editor can do with Black Box, lesson by lesson (what to ask in plain
  words, the commands behind it, tips), for an agent to teach from when someone asks for a tutorial. The same
  lessons are docs/EDITORS.md, for people (`bb editors` writes it).
- Edits are kept in `~/Black Box/edits/<id>/` (the owner's choice), each with `edit.mp4`: the edit rendered from the
  proxies once, when it's made (`--no-render` to skip) or first played, and played from there after. Edits made
  before, in `~/Library/Application Support/black-box-cli/cuts/`, are still listed and found.
- `blackbox online <edit|cutlist|->`: an edit taken back to its source files as a new DaVinci Resolve timeline on
  this Mac, ready to grade. Each clip goes from its proxy to the camera original and gets pre- and post-roll
  (`--pre`/`--post`, default 2 s, or a clip's own `pre`/`post`; clamped to the file); the edit's folder gets
  `online-<time>.edl`. Resolve (started when it isn't running) imports the originals into "Black Box/<id>", reusing
  ones already there, links the proxies and imports the EDL as a new timeline; if the EDL doesn't link every clip,
  they're placed by frame. `--into auto|current|new-project`, `--db`, `--originals`, `--no-proxies`, `--dry-run`.
  AGENTS.md rule 5 changes with it (owner's decision, 2026-11-23).
- Cut lists take a proxy's path as the file (`{"proxy": …}` in JSON too), and a clip's own `pre`/`post`.

## 0.1.5 (2026-11-12)

- `blackbox source <picture…>`: the original of a screenshot, a thumbnail or a crop, photo or footage. Black Box
  (0.43.0 or later) picks look-alikes with its picture search and confirms each point by point and pixel by pixel;
  `matches` are the confirmed copies, best first, `similar` the look-alikes it couldn't confirm, each with the
  picture index's frame `id` (for `frame`, `like` and `still new`) and the original's path, shown, never opened.
  `--candidates` and `--max-diff` pass through. A picture on the NAS is refused; an older Black Box says
  `black-box-too-old`.
- `shots --file` on a clip with no shot log says so (`no shot log for <file> yet`) instead of `0 shots match`.
- `frame --help` says a recorder shows a camera heard with it; `search --help` says what `also` and `check` are.

## 0.1.4 (2026-11-04)

- `frame` on a recorder's line (or a recorder file with `--at`) shows the picture of a camera heard with it, chosen
  as the rough cut chooses it (the speaker's face on screen first); `picture` says which camera and when. With no
  camera heard then, it says so (`audio-only`) instead of failing in ffmpeg.
- `search` groups the same moment on two recorders through a camera both were heard with, also when the camera's
  line isn't among the hits, and a line that is one moment with lines in two groups joins them, so the grouping no
  longer depends on the order of the hits.
- `also` and `check` are always fields of `search`'s hits (empty when nothing is grouped), so `--fields also` never
  fails. Goldens 08, 09 and 17 changed.

## 0.1.3 (2026-11-04)

- The index keeps itself up to date: a command that reads it first builds it when it's missing, or reads what's new
  when it's over a minute old and media_meta has changed since (files Dropbox brought in after the last build).
  `BLACKBOX_REFRESH=never` turns that off. One build runs at a time on a Mac (a lock file beside the index; a
  command doesn't wait for another's build, `index` does).
- `blackbox status`: the index's health (`ok`, `stale`, `incomplete`, `broken`, `not built`, `no media_meta`), when
  it was last built and how long it took, and per source (transcripts, frames, people, prints, sync, shots) what it
  holds, the files `pending` and the files Dropbox keeps `offline`. The home view shows `indexed` and `health`.
- `blackbox index --progress`: JSON lines on stderr, each stage's start and end and every 250 files, for Black Box
  to show; stdout is still the one answer. Each build is recorded in `indexed.json` beside the index.
- Golden 04 (the home view) changed. The skill says commands keep the index up to date and what each health means.

## 0.1.2 (2026-11-04)

- Shot logs: `blackbox index` reads Black Box's shot logs (`media_meta/shots/gemini-3.1-pro/v1`, schema
  `blackbox.shots/1`) into `shots.sqlite`. `blackbox shots [words…]` finds shots by what happens in them (the
  action, why a moment is best, issues, the clip's summary and tags) and by `--camera`, `--framing`, `--clean`,
  `--file`, `--day`, `--month`, `--path`, at most `--per-clip` (2) from one clip. Shot ids are `<clip>.s<n>`.
- `line`, `frame` and `look`/`like` show the shot a moment is in; `frame <shot id>` is the middle of its best
  moment; a cut list takes a shot id (its best moment) or `<shot id> whole`, and JSON `{"shot": …, "whole": …}`.
- Goldens 02, 03 (`shots:` in `index`), 19, 20 (`shot:` and a help line in `line`) and 38 (the cut list message
  names shot ids) changed; the fixture has invented shot logs.

## 0.1.1 (2026-11-03)

- The index builds with a `sqlite3` that has `trusted_schema` off (macOS 15's), which refused the triggers that
  keep the full-text table in step. 0.1.0 was tagged but never released.

## 0.1.0 (2026-11-03)

The first public release.

- Search what was said: `index` (with `--rebuild`), the home view, `search` (with `--person`, and one hit per
  moment heard on several devices), `line`, `transcript`, `footage`, over an index built from `media_meta` with
  the system `sqlite3` and FTS5. Line ids are `<clip>.<cue>`, the same on every Mac.
- Find what's in the picture: `frame`, `look`, `like`, scored exactly over every frame, with Black Box making
  `look`'s query vector.
- Who: `people`, `whose`, `like` for voices and faces, read-only from Black Box's names and prints.
- Rough cuts: `edl new` (a cut list as text or JSON, `--dry-run`, `--play` rendered to one mp4), `edl list`,
  `edl show`; `cut.edl` for Resolve; `edl build` asks Black Box to have the mini build a Resolve project.
- Stills from the originals: `still new` (looks `neutral`, `filmic`, `rec709`, `log`, a white balance per still,
  `--tiff`, `--out`), `still show` (`--wait`), `still list`, through Black Box.
- `setup agent` installs the skill and a SessionStart hook for Claude Code and Codex, never over a hand-edited
  skill, with settings copied aside first. It takes Black Box's launcher (`# black-box: bundled-cli`) as this CLI.
- One release file: `bb dist` builds `blackbox-cli.jar` (skills inside), which Black Box bundles with `bb` and
  ffmpeg. Tools are found in `$BLACKBOX_TOOLS` first, then the PATH and Homebrew. The home folder is `$HOME`,
  then Java's `user.home`.
