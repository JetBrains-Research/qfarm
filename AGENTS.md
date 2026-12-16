# Instructions for agents

This file is for coding agents that work in this repository. Claude Code reads it through
`CLAUDE.md`.

## The project

QFARM is a research tool written in Kotlin. It finds ranges of feature values that explain when a
numeric target falls into a chosen range. It runs as a command-line JAR with four commands:
`check`, `search`, `validate` and `analyze`.

Agents MUST read [`README.md`](README.md) before they change the repository. It explains how to
build the JAR, each command and option, the output files, the tests and the layout of the sources.

## When the user only wants to run QFARM

Some users want to mine rules from their own data and do not plan to change this repository. For
them, agents SHOULD use the QFARM skill,
[`plugins/qfarm/skills/qfarm/SKILL.md`](plugins/qfarm/skills/qfarm/SKILL.md), and SHOULD NOT build
QFARM from source. The skill downloads a pinned and tested `qfarm.jar`. It also explains how to run
it, how to choose the parameters and how to read the results.

## Skills for work on the repository

Three skills in `.claude/skills/` apply to changes in this repository. Claude Code finds them by
itself. Other agents MUST read a skill's `SKILL.md` before the task that it covers.

| Skill | File | Use it for |
|---|---|---|
| `writing` | [`.claude/skills/writing/SKILL.md`](.claude/skills/writing/SKILL.md) | Every text that a person or an agent reads later: the README, a PR description, a commit message, an issue, a skill. It decides how the text is written. |
| `ponytail` | [`.claude/skills/ponytail/SKILL.md`](.claude/skills/ponytail/SKILL.md) | Every code change. It asks for the smallest change that fully solves the task, and a short reply. |
| `changelog` | [`.claude/skills/changelog/SKILL.md`](.claude/skills/changelog/SKILL.md) | Every commit with a change that a user or a contributor would want to know about, and every release. It decides what goes into `CHANGELOG.md`, how versions are numbered and when a version gets a git tag. |

Agents MUST NOT edit `writing` unless the user asks for it. Agents MUST NOT edit `ponytail`: it is a
copy of an external skill. [`.claude/skills/README.md`](.claude/skills/README.md) gives its source,
its version and how to update it.

## Changes to the QFARM skill

The QFARM skill is published as a Claude Code plugin from `plugins/qfarm/`. Agents MUST NOT keep a
second copy of it anywhere else. An agent that changes the skill MUST increase `version` in
`plugins/qfarm/.claude-plugin/plugin.json`, so that installed copies get the update.
