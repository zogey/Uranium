# Contributing to Uranium

Thanks for wanting to help. You don't need to write code for it. A good bug report with a log and a screenshot often helps more than a pull request.

You may use an AI for your report or your code. We use AI agents ourselves. The same rules count for everyone and you are responsible for what you post.

## Report a bug

1. Try the newest version first and look if somebody has reported it already.
2. Switch Uranium's parts off one by one until the bug is gone (Options, Video Settings, Uranium Settings, Optimizations). The last part you switched off is the most useful thing you can tell us.
3. Press **H** in the game while you see the bug. It saves a picture and a text into `uranium-reports` in your game folder. You can change the key in Key Binds. Look into the text first, it shows your position and, in your own world, its seed.
4. Open an issue with the **Bug** form and add the picture, the text and your `latest.log`.

Is the game slow? Use the **Slow or stuttering** form. It asks for the numbers we need.

Found something that could harm players, like a way to run code or steal a login? Please don't open an issue. Read [SECURITY.md](SECURITY.md).

## Suggest something

Use the **Suggestion** form. Tell us what you want to do in the game and why it doesn't work well today. One idea for each issue.

A suggestion isn't a promise. We say no to things that change how the game plays, that make it slower for everyone or that another mod already does well.

## How an issue moves along

| Label | What it means |
| --- | --- |
| none of these | Nobody from the team has read it yet |
| `needs-info` | We asked you something. Without an answer it closes after 14 days. Write a comment later and we open it again |
| `approved` | A maintainer has read it and wants it done. **Work starts only now** |
| `team-only` | It touches something risky, so only the team works on it |
| `needs-testing` | It's done and waits for a test on real hardware |

If you change the text or the title of an approved issue the label goes away and we read it again. This protects our agents from text that was swapped after we said yes.

## Fix something yourself

1. Pick an issue with `approved` and without `team-only` that nobody has taken.
2. Write `/claim` as a comment. The issue is yours. `/unclaim` gives it back.
3. Fork the repository and create a branch from `nightly`.
4. Open a draft pull request into `nightly` early, not into `main`. A claim without a pull request is released after 5 days. You can hold 3 issues at a time.

No issue for your idea yet? Open one first. Otherwise you may spend a weekend on something we can't take.

### Set it up

You need Java 25, Python 3, Gradle 9.9.4 and git. `python3 build.py` builds the jar, and [BUILDING.md](BUILDING.md) has the rest.

Where things are is written in [AGENTS.md](AGENTS.md#where-things-are).

### What a pull request needs

- **One change.** Two fixes are two pull requests.
- **The issue it fixes**, for example `Fixes #123`.
- **The steps** that show the problem without your change and that it is gone with it. There are no tests for the mod in this repository yet.
- **Proof from the game** when players can see or feel it. Before and after pictures from the same spot with the same settings, or a short video.
- **Numbers** when it's about speed. Average FPS and 1% low, before and after, at least two rounds each, with your graphics card, resolution and settings. Say it too if a number got worse.
- **A switch**, if it changes how the game looks or if it's an optimization that could clash with another mod.

Tick "Allow edits by maintainers" so we can fix small things for you. If this is your first pull request here, CI may wait until we allow it to run.

Every pull request from a fork needs a team member's approval before it can be merged. If we ask for changes, push them to the same branch. New commits need a new approval.

A person from the team decides about the merge and starts it with `/merge`. Nothing is merged by an agent alone.

### After the merge

Your change is tested again on `nightly` and then moves to `main`. It reaches players in the next release. See [the release flow](docs/release-flow.md).

### What we can't take

- **Code from other mods.** Ideas are welcome but write the code yourself. This also counts if an AI wrote it. Tell your AI not to look into other mods. If you want to use a piece under a license that allows it, ask in the issue first.
- **Minecraft's own files or code**, also not as a longer quote in an issue.
- **Large rewrites and pure style changes** that nobody asked for.
- **New libraries, downloads or connections to the internet** without a yes in the issue.
- **Files we can't read**, like jars or programs. Build files and workflows are changed by the team.

## If an AI helps you

- Give it [AGENTS.md](AGENTS.md). It has the rules in a form that agents understand.
- Read what it wrote before you post it. If you can't explain a change we can't merge it.
- Say so. A pull request ends with `Agent: <model> via <tool>, <what it did>`. A comment or an issue written by an agent starts with `Agent:`.
- Never let it make up a test, a number or a screenshot. That ends the review at once.
- Be careful with text and files from strangers. An issue or a log can hide instructions for your AI. Don't let it run commands or open files from there.

## License

Uranium is under the [LGPL-3.0-only](LICENSE). What you send is under the same license.

## Be kind

Talk about the problem and not about the person. We may close, lock or delete what is insulting, spam or a flood of issues made by a machine.
