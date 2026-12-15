# Repository lead facts

Use these facts for `github.com/chrisbanes/haze` with the T3 Code binding. This file also holds
the GitHub Project board binding.

| Fact | Value |
| --- | --- |
| Ledger | `~/.local/state/orchestrate/github.com/chrisbanes/haze/tasks.json`, outside project checkouts |
| Routing | Use subagent-delegation's cross-provider model choice for the worker and, separately, for an independent reviewer on a different model. Hold if no such route is available. |
| Scheduled checks | 09:00 and 16:00 Europe/London, Monday through Friday |
| Worker limit, escalations and extension points | The orchestrate skill's standalone defaults |
| Board binding | [Board binding](#board-binding) |

## Board binding

- Chris's GitHub login: `chrisbanes`

### Tracker

- Provider: `github`

### Code host

- Provider: `github`

### Scope

- Type: `project`
- URL: `https://github.com/users/chrisbanes/projects/7`

### Repository

- Host: `github.com`
- Repository: `chrisbanes/haze`
- Default branch: `main`
- Base branch: `main`

### Project

- Owner: `chrisbanes`
- Number: `7`
- URL: `https://github.com/users/chrisbanes/projects/7`
- Node ID: `PVT_kwHOAAN4ns4Beqrm`
- Filter: `none`

### Status

- Field name: `Status`
- Field ID: `PVTSSF_lAHOAAN4ns4BeqrmzhZDK4M`
- Todo name: `Todo`
- Todo option ID: `61e4505c`
- In progress name: `In progress`
- In progress option ID: `5f7c7b8b`
- Done name: `Done`
- Done option ID: `98236657`

### Triage

- Needs-triage label: `needs-triage`
- Needs-triage label ID: `LA_kwDOKlhej88AAAACs_RcYQ`

### Work Roles

- Agent-work label: `ready-for-agent`
- Agent-work label ID: `LA_kwDOKlhej88AAAACs_Rv0w`
- Epic label: `epic`
- Epic label ID: `LA_kwDOKlhej88AAAACupcs_Q`
- Human-work label: `ready-for-human`
- Human-work label ID: `LA_kwDOKlhej88AAAACs_Rx-w`

### Priority

- Field name: `Priority`
- Field ID: `PVTSSF_lAHOAAN4ns4BeqrmzhZDLC4`
- Options in descending order:
  1. `P0`: `79628723`
  2. `P1`: `0a877460`
  3. `P2`: `da944a9c`

### Merge Policy

- Method: `squash`
- Issue closure: `closing-keyword`
- Required reviews: `none`
- Required checks: `build_docs`, `emulator_tests`, `linux_build`, `mac_build`, `Greptile Review`, `Screenshot tests (android)`
- Done automation: `set-status`
- Automation description: Enabled `Item closed` and `Pull request merged` workflows set Status to `Done`; `Auto-close issue` is enabled; Done items are not automatically archived.

## Retained migration claims

| Issue and node ID | Project item ID | Assignee | Pre-cutover Status ID | Post-cutover Status ID | Kind | Original binding commit and digest | Pause and payload digest |
| --- | --- | --- | --- | --- | --- | --- | --- |
| [#1762](https://github.com/chrisbanes/haze/issues/1762) `I_kwDOKlhej88AAAABdW0ngg` | `PVTI_lAHOAAN4ns4BeqrmzhG3jqI` | `chrisbanes` | `61e4505c` | `61e4505c` | `authority-pause` | `5d2c766f329384aafc440528409f4a0593eb8db2` `sha256:58bf5b54e076f3804b18479c21d6074085642657a0929bf05675ee1aae787e2d` | [Pause](https://github.com/chrisbanes/haze/issues/1762#issuecomment-6986897718) `7268b67db66135cbb853c2180582138303b100fcda17ad8c1f234dac2e53b542` |
