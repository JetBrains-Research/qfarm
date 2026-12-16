---
name: writing
description: >
  How to write a text that a person or an agent reads after you: a PR title and description, a
  commit message, an issue (YouTrack, GitHub), a spec, a procedure or runbook, a policy or agent
  instruction, a summary or status report, a chat status update (Slack), a handover. Use it before you write or rewrite any of these, in any repository.
  The repository's own rules (AGENTS.md, a PR template, a repo skill) decide what the text must
  contain; this skill decides how it is written.
---

# Writing

Write for one reader who does not have your session. They know the project, not this change.
They read from the top and stop when they have what they need.

**Clarity comes first, length second.** A short text that the reader must decode is worse than a
longer text that they understand in one read. Two different things control the two:

- **What goes in** decides the length. Leave out every fact the reader does not need (section 1).
- **How it is written** decides the clarity. Never cut the words that make a sentence clear
  (section 2).

The sentence rules make a text a little longer. That is fine only if the selection made it
shorter first. Do not add facts while you rewrite.

## 1. Before you write

Answer these four questions. Write the answers down if the text is longer than a commit message.

1. **Who reads it, and what do they do next?** A reviewer decides to approve. A user runs a
   command. The next agent continues the work.
2. **What kind of text is it?** Find it in the table in section 3.
3. **Which language, and what do the repository's rules require?** Write in the language that
   the place already uses: the channel's last messages, the repository's PRs. Then read the
   AGENTS.md (or CLAUDE.md) of the repository, its PR or issue template, and any repo skill for
   this kind of text. See section 4.
4. **Which facts does the reader need?** List the facts. Keep a fact only if the reader needs it
   for what they do next, or a repository rule requires it. Leave out:
   - what the diff or the code already shows, and nobody must decide on;
   - the history of the work and the alternatives you tried, unless the reader would ask for
     them;
   - detail behind detail: keep the fact, drop the explanation of how you found it.

   In a rewrite, list what you left out and give it to the user, so they can put it back.

## 2. Rules for every text

### Order

- Put the main point first: what changes, or what the reader must do. Then why. Then how.
- Write in the order of the reader's questions, not in the order you found things.
- Rejected alternatives and the history of the work go last, under their own heading, or not at
  all.

### Sentences

From ASD-STE100. These apply to every kind of text.

- One fact or one instruction per sentence.
- At most 25 words in a description, 20 in an instruction.
- Do not join clauses with commas into a chain. Make a new sentence.
- Use the active voice: "the proxy writes the file", not "the file is written".
- Write full sentences, with the verbs and the articles. Write "the session", not "session".
- Do not use symbols for words: no `→`, `/`, `+`, `×` or `~` in a sentence. The rule is for
  prose. Table cells, code blocks and text in backticks may use them.
- These rules also apply to each list item and each checklist item. They do not apply to a
  quotation.
- Put an aside in its own sentence, not between dashes or in parentheses.

### Words

- Use one term for one thing. Do not change to a synonym halfway.
- Explain a term the reader may not know in the sentence that first uses it. Do this also for a
  name that you made up during the session.
- Use a code name only when the reader will look for it in the code. Put it in backticks.
- Give a number with what it is compared to: "30 files took 5 s, the limit where Wire stops the
  observer", not "~5 s".

### Structure

- A paragraph has at most five sentences. More means it holds more than one point: split it, or
  make it a list.

- Say each fact once. Other sections refer to it.
- One list holds one kind of item. A list item that is a different kind of item goes elsewhere.
- Use a table for a comparison of more than two values, or for a set of cases.
- Write the conclusion. Do not let the reader infer it: "so this does not affect X".
- Give an example in time order for anything that depends on order or timing.
- Put long evidence (test lists, mutation tables, logs) in a table or a folded block
  (`<details>` on GitHub), after the text that a reviewer must read. Never fold something the
  reader must decide on.

## 3. Kinds of text

| Kind | Standard | Opening | Shape | Limit |
|---|---|---|---|---|
| PR description | ISO 24495-1 | what changes, for whom, in one or two sentences | why; before and after; what changes outside the code, as a list; what to check; evidence | the reader knows what changes after the first 60 words of the lead, not counting the lines the repository requires before it |
| Commit message | git conventions | subject: what the commit does, imperative, at most 72 characters | body: why, and what is not obvious from the diff | body at most 10 lines, unless the repo asks for more |
| Spec | ASD-STE100 | what the feature does, for whom | rules, one per item; inputs, outputs, errors; what is out of scope | none; every rule is testable |
| Procedure, runbook | ASD-STE100 | what the procedure does, and when to use it | numbered steps, one action per step; the expected result after a step that can fail | one action per step |
| Policy, agent instruction, skill rule | RFC 2119 and RFC 8174 | what the rule is for | MUST, SHOULD, MAY in capitals only for requirements; each MUST is checkable | none |
| Summary, status, report | ISO 24495-1 | the result or the decision needed | what was done; what is open; what was not checked | one screen |
| Issue: bug | ISO 24495-1, with ASD-STE100 for the steps | what is wrong, for whom, in one sentence | steps to reproduce; expected; actual; version and environment; evidence (log, screenshot) | the summary line says the symptom, not the guessed cause |
| Issue: task, feature | ISO 24495-1 | what must be true when it is done, and why | context; done when (a checkable list); out of scope; links | the summary line says the outcome |
| Chat status update (Slack) | ISO 24495-1 | the state in one line: done, on track, at risk, or blocked | what changed since the last update; what is next; what you need from whom, with an @-mention | at most five lines and no headings; link to the details |
| Handover | ISO 24495-1, with ASD-STE100 for the steps | the goal, and the next action | see "Handover" below | the next action is in the first 10 lines after the title |

### PR description

- The title says what changes as seen from outside the code.
- The changes outside the code (CLI, config, files, protocol, data, compatibility) are a list,
  one change per item, one sentence per item. This is the short list near the top. The reasons
  and the details of each change are in one place only, further down, and the list refers to
  them.
- Each item under "what to check" is a place and a question, and ends with a question mark.
  Ask only what the author really wants the reviewer to decide. With no such question, leave the
  section out. A fact the reviewer should know goes in the section it belongs to.
- Keep the footer lines that the harness or the repository requires (for example an attribution
  line).
- A PR of less than 50 changed lines needs the opening and the evidence only.

### Issue

- Write for the person who picks it up later, without you. Link the PR, the log, the thread.
- A bug says what you saw, not what you think the cause is. A guess goes in its own line,
  marked as a guess.
- A comment that changes the issue's scope or status says so in its first line.

### Chat status update

- The first line holds the whole message for someone who reads only that line.
- One update per message. An ask that the status leads to belongs in it. A question about
  something else goes in its own message.
- An ask names the person, the thing, and the date: "@name: review #1106 by Thursday?". If you
  do not know the date, leave a placeholder for the user to fill in. Do not invent one.

### Handover

The reader is the next session or person. They have only this file. Order:

1. **Status line**: done, in progress, or blocked, with the date. Keep it true. When the work is
   done, say so in the first line and say where the current state is.
2. **Goal**: one or two sentences.
3. **Next action**: the first step to take, as a command or an instruction.
4. **Do not**: the traps, each with its reason. For example, "Do not push before step 3: the
   remote has commits that the local branch does not have".
5. **Current state**: branches, heads, PRs, environments. Use a table.
6. **Steps**: numbered, each with its check.
7. **Decisions made**: each decision, who made it, and why. The next session must not reopen them.
   Leave out the "who" when the source does not record it for any decision.
   If the source does not record the reason, write "reason not recorded". Do not guess one.
8. **Reference data**: SHA maps, thread IDs, file checklists. Tables, no prose.
9. **History**: last, and short.

A trap that belongs to one step is written in "Do not", with a number. The step refers to it:
"(see Do not 2)".

## 4. The repository's own rules

"Repository" here also means the issue tracker's project (its fields, templates, conventions)
and the chat channel's conventions, when they are written down.

The repository's rules come first for **what** the text contains: the required sections, the
fields, the title format, the checklist. This skill applies to **how** each part is written.

**Never override a direct instruction of the repository.** When a repository rule and this skill
disagree, follow the repository rule. Then warn the user in your reply, not in the text:

> Conflict: `<file>`, "<section>" requires <what>. This skill asks for <what>. I followed the
> repository. Cost: <what the reader loses>.

Give one warning per rule, even if the rule applies many times.

- Keep every section and field that the repository requires, in the order it requires.
- Inside each required part, apply section 2.
- A required field that holds many facts is a list, not a paragraph, unless the rule says
  "paragraph". If it must be a paragraph, start each fact with a label ("CLI options: ...") and
  keep the details in the section where they belong.
- Do not repeat a fact in two required sections. Write it in the section that the rule assigns
  to it. Refer to it from the other.
- A checklist template (GitHub `pull_request_template.md`): tick what is true, delete the lines
  that do not apply, and leave out the template's instructions to the author.
- A repository rule that makes the text unclear (for example, one paragraph for ten facts) is a
  conflict. Follow the rule and give the warning above.
- If the repository already has writing rules (for example ASD-STE100 in its AGENTS.md), they
  apply. Where they are stricter than this skill, use the stricter rule.

## 5. Before you post

Read the text again as the reader. Check:

- [ ] After the first sentence, can the reader say what changes, or what to do, and for whom?
- [ ] Is every term and code name explained at its first use, or known to the reader?
- [ ] Is any sentence longer than 25 words? Split it.
- [ ] Is any fact written twice? Remove one.
- [ ] Is any paragraph longer than five sentences?
- [ ] Did the text get longer than the facts need? Check what you left out against section 1.
- [ ] Does each number have its baseline or limit?
- [ ] Is every conclusion written out?
- [ ] Does every required part of the repository's template still hold, and is it still true?
- [ ] Did you warn the user about each conflict with a repository rule?
