---
name: changes
description: Log notable changes in CHANGELOG.md, following Keep a Changelog 2.0.0. Use in every commit that makes a change a user or a contributor would want to know about, and when a version is released.
---

Log every notable change in [CHANGELOG.md](../../../CHANGELOG.md), in the same commit as the change. The format is
[Keep a Changelog 2.0.0](https://keepachangelog.com/en/2.0.0/).

What to log: a change a user or a contributor would want to know about: a new feature or command, a change in what the
app prints or shows, a fixed bug they could have met, a new or changed automation or skill, a change to the setup or the
commands. Always log deprecations, removals and breaking changes.

What not to log: quick fixes, typos, small refactorings, test-only changes, formatting, internal housekeeping, dependency
bumps that change nothing visible. Never paste a git log or commit messages.

The file (create it like this if it is missing):

```markdown
# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/2.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- The report page keeps its results for 24 hours, so a reload does not run the analysis again ([#12]).

### Changed

- **Breaking:** `analyze` prints JSON by default; pass `--text` for the old output.

## [1.0] - 2026-11-30

### Fixed

- `analyze` no longer stops at the first input file with an empty row.

[Unreleased]: https://github.com/<owner>/<repo>/compare/v1.0...HEAD
[1.0]: https://github.com/<owner>/<repo>/releases/tag/v1.0
[#12]: https://github.com/<owner>/<repo>/pull/12
```

How to log:
* Put the entry under `## [Unreleased]`, in the section of its type. Use only these six types, in this order, and add
  the section if it is missing:
  * `Added`: a new feature.
  * `Changed`: something that worked as intended now works differently.
  * `Deprecated`: something that will be removed soon.
  * `Removed`: something that is gone.
  * `Fixed`: a bug is fixed. If the old behavior was intended, it is `Changed`, not `Fixed`.
  * `Security`: a vulnerability is fixed. Start the entry with its CVE id, if it has one.
* One entry per change: what changed and why it matters to the reader, in plain words.
* A breaking change: start the entry with `**Breaking:**`, say what breaks and how to upgrade in a few words, and keep
  it in its type section, usually `Changed` or `Removed`. Link a longer upgrade guide instead of writing it out.
* Link the issue or Pull Request when it helps the reader, as a reference link (`[#12]`) defined at the bottom of the
  file.
* When a later commit in the same Pull Request changes the entry, edit the entry instead of adding another.

Version numbers follow [Semantic Versioning 2.0.0](https://semver.org/spec/v2.0.0.html):
* A version is `MAJOR.MINOR.PATCH`, three non-negative integers without leading zeros. Each part only grows.
* Increase MAJOR for a breaking change of the public interface, MINOR for a new feature or a deprecation that keeps
  the interface compatible, PATCH for a compatible bug fix. Increasing a part resets the parts to its right to 0.
* The public interface is what users and scripts rely on: the commands and their options, the output files and their
  formats (for example the `tree.jsonl` schema), the exit codes, and the documented defaults.
* `0.y.z` is initial development: the interface is not stable yet. During `0.y.z`, a breaking change or a new
  feature increases MINOR. Version `1.0.0` declares the interface stable.
* A released version is never changed: a fix is a new version.
* A pre-release appends `-` and dot-separated identifiers (`1.0.0-rc.1`); it ranks below the release. Build metadata
  appends `+` (`1.0.0+20261216`); it does not affect the order.
* In this project, MAJOR.MINOR is set in `build.gradle.kts` (`version = "0.2"`), and PATCH is the TeamCity build
  number, added by the build (`0.2.35`). So the change that needs a new MAJOR or MINOR also changes
  `build.gradle.kts`, in the same Pull Request. The changelog lists versions as MAJOR.MINOR.

Release a version (only when asked to release or tag one):
* Rename `## [Unreleased]` to `## [<version>] - <YYYY-MM-DD>`, and point its link at
  `compare/v<previous>...v<version>`; the first version points at `releases/tag/v<version>`.
* Add a new, empty `## [Unreleased]` above it, with its link at `compare/v<version>...HEAD`.
* Every new MAJOR or MINOR version gets an annotated git tag `v<MAJOR>.<MINOR>` (`v0.2`, `v1.2`) on the commit of
  `main` where the version starts, pushed to GitHub: `git tag -a v0.2 -m "QFARM 0.2" <commit>`, then
  `git push origin v0.2`. PATCH versions (TeamCity builds) get no tag.
* A withdrawn release is not deleted: add ` [YANKED]` to the end of its heading.

A project without version numbers (no release tags):
* In the preamble, end the Keep a Changelog sentence after its link, and in place of the Semantic Versioning part write
  "This project has no version numbers; changes are listed by date under Unreleased." Leave out the reference links of
  versions.
* Under `## [Unreleased]`, group the entries by day, newest first, under `### <YYYY-MM-DD>`, with the types as `####`
  headings below it.
