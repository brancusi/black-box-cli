# black-box-cli

`blackbox`: a footage archive from the command line, for agents first. Search what was said and what's in the
picture, see what happens in each shot, find who is heard or seen, read lines in context, and build rough cuts (over the proxies) and EDLs for
DaVinci Resolve. Babashka; stateless (everything comes from a synced `media_meta` folder, which it only reads);
[AXI](https://axi.md) output.

It reads the `media_meta` that the studio's pipeline (Black Box, a separate project) writes, and hands Black Box the
few things only it can do (picture-search queries, stills from the originals, Resolve projects, server backfills).
Use `blackbox backfill gaps` to find missing proxies from saved scans. For example,
`blackbox backfill gaps --month 2026-09 --state missing --group file --kinds video` lists confirmed video gaps.
Use `blackbox backfill calendar --compare` to check server coverage against local downloads.
Follow active files with `blackbox backfill status --view active`. Use `--view stages` for checked
counts, `--view attempts` for recent outcomes and `--view issues` for retry times and recoveries.
These [queue views](docs/CONTRACT.md#backfill-activity) use a single read-only request each.
After fixing a failed step, [review its retry limit](docs/CONTRACT.md#retry-limits) with
`blackbox backfill retries --month 2024-06 --reason deepgram-payment` before resuming.
`blackbox mcp` serves [local MCP tools](docs/CONTRACT.md#local-mcp-tools) over stdio, read-only by default.
Review filenames and charges before submitting work. On its own it's a
reference for an agent-first CLI in Babashka more than a tool you can use as is.

- What an editor can do with it: [docs/EDITORS.md](docs/EDITORS.md) (or ask your agent for the Black Box tutorial)
- How it's built: [docs/DESIGN.md](docs/DESIGN.md)
- What it reads and writes: [docs/CONTRACT.md](docs/CONTRACT.md)
- Working on it: [AGENTS.md](AGENTS.md)

```sh
mise install          # Babashka, clj-kondo, cljfmt, clojure-lsp
bb test               # the tests (an invented media_meta only)
bb -m black-box-cli.main --meta test/fixtures/media_meta --local /tmp/bbcli index
bb -m black-box-cli.main --meta test/fixtures/media_meta --local /tmp/bbcli search marble
bb dist               # target/blackbox-cli.jar, the release file (bb target/blackbox-cli.jar --version)
```

MIT licence ([LICENSE](LICENSE)).
