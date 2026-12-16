# Skills for agents that work on QFARM

This folder holds the skills that agents use when they work on this repository.
[`AGENTS.md`](../../AGENTS.md) says when to use each skill.

| Skill | Source | Version used | License |
|---|---|---|---|
| `writing` | Written for this repository. | | Same as the repository |
| `changelog` | Written for this repository, after [Keep a Changelog 2.0.0](https://keepachangelog.com/en/2.0.0/) and [Semantic Versioning 2.0.0](https://semver.org/spec/v2.0.0.html). | | Same as the repository |
| `ponytail` | [DietrichGebert/ponytail](https://github.com/DietrichGebert/ponytail), file [`skills/ponytail/SKILL.md`](https://github.com/DietrichGebert/ponytail/blob/v5.4.0/skills/ponytail/SKILL.md) | Release `v5.4.0`, commit `4b36f09`. The file is the same in releases `v5.3.0` to `v5.4.0`. Git blob `d64edd3`. | MIT, see [`ponytail/LICENSE`](ponytail/LICENSE) |

## Update ponytail

The copy of ponytail is not edited, so that it can be compared with its source.

1. Copy `skills/ponytail/SKILL.md` and `LICENSE` from the new release into `ponytail/`.
2. Run `git hash-object .claude/skills/ponytail/SKILL.md`. The result must be the blob of the file
   in the release. A different blob means that the copy is not the released file.
3. Update the version and the blob in the table above.
