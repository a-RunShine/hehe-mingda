# Issue tracker: GitHub

Issues and specs for this repo live as GitHub issues; use the `gh` CLI (`gh issue view/create/edit/comment/close`).

- Run `gh` inside this clone so the repo comes from `git remote -v`; if remotes are ambiguous, verify the target with `gh repo view --json nameWithOwner` before the first `gh issue create` of a session.
- File issues only into this repo, never into external repos.
- **PRs as a request surface: no.** External PRs are not triaged as feature requests.
- Closing an issue: post the explanation with `gh issue comment <n> --body "..."`, then `gh issue close <n>`. On an already-closed issue, `gh issue close --comment` drops the comment and still exits 0.
- Blocking relationships use GitHub native issue dependencies; where unavailable, put `Blocked by: #<n>` at the top of the issue body.
