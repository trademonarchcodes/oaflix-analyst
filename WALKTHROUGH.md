# Spotlight walkthrough integration contract

Draft pull request. The multi-step coordinator now starts after authentication and connects to native app controls. Feature-local contextual help remains available. Do not merge or ship until the on-device checklist below is verified; a build or unit test is not an end-to-end walkthrough test. Each ID is stable across releases; completion is scoped to account and role. Only events from actual successful actions qualify. Never perform a moderation, upload, or publish operation on the user’s behalf.

## Analyst (8 actions; mandatory)

| Stable ID | Feature | Required completion events |
|---|---|---|
| analyst.dashboard | Open analysis workspace | workspace-opened |
| analyst.sample | Load bundled sample video | sample-ready |
| analyst.prepare | Review validated media | validation-reviewed |
| analyst.analyze | Start actual analysis | analysis-started |
| analyst.progress | Monitor analysis until success | analysis-completed |
| analyst.review | Review synopsis and video results | review-opened |
| analyst.shorts-scenes | Review scenes and export a short | scenes-opened, short-exported |
| analyst.subtitles-export | Edit subtitles and export | subtitle-edited, result-exported |

## Required release checks

- Actual control remains clickable through a dimmed screen; all other controls are blocked while the overlay is active.
- Continue only enables after successful action; cancel/failure cannot advance. Resume after app restart; invalidate ephemeral evidence if its sample/workspace is missing.
- Navigate to next actual page and scroll to the target without invoking its action automatically.
- Updates only queue new stable step IDs. Help can explicitly replay them. Never infer completion from an opened help card.
- Analyst uses an isolated bundled sample video, survives model availability and permission errors, and must never lock users before a reliable sample flow exists.
- Studio uses a safe training draft or an authorized deliberate operation. Role-limited moderator accounts must not see administrator-only steps.

The bundled nine-second synthetic sample is isolated from user media. The sample path uses actual local frame analysis and manual caption editing without requiring a speech-model download. Speech-recognition and semantic synopsis are not simulated. If the temporary sample is lost, the user must restore it before proceeding; existing user media is never silently replaced.

Progress is saved on Continue per account and role, using stable step identifiers. A skipped optional walkthrough is remembered; Help explicitly replays it. Interrupted partial evidence is discarded rather than crediting an unfinished operation. No walkthrough invokes a moderation, publication, or submission operation automatically.

### Recovery hardening

The saved current step determines navigation. A completed scan stays on the progress step until Continue. Later steps return to Analysis when the practice results are missing and let the user restore the bundled sample and rerun the real scan without erasing completed IDs. The practice clip and subtitle controls use the native export paths and credit success only after the output is written. Switching away from an existing real project requires an explicit confirmation; export any unsaved results first. The sample does not contact the backend or require a speech model.
