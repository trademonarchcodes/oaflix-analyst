# Spotlight walkthrough integration contract

Draft only. The existing feature-local practice overlay is implemented separately. Do not enable automatic startup or a mandatory gate until every event in this contract is wired to real, tested controls. Each ID is stable across releases; completion is scoped to account and role. Only events from actual successful actions qualify. Never perform a moderation, upload, or publish operation on the user’s behalf.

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

The bundled nine-second synthetic sample includes two solid-color scenes and an original spoken practice sentence. The draft provides a manual sample selection control without touching a currently selected video; mandatory automatic walkthrough gating remains outstanding.
