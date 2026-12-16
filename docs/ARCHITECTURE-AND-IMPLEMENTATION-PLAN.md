# OAFLIX Analyst — Architecture and implementation plan

## Decisions already approved
- Third native Android companion app, launched/distributed through OAFLIX Studio.
- On-device processing; zero-cost policy; no paid AI API and no cloud AI fallback.
- One video analysis at a time.
- Manual creator review; analysis never publishes or approves content.
- Reuse the existing OAFLIX account and submission model after secure handoff is implemented.
- Preserve the exact Studio/Viewer launcher icon artwork.
- The approved Analyst mockup is the visual source of truth. Do not redesign it.

## Security and data boundaries
1. Studio remains the owner of uploads, submissions, moderation and publishing.
2. Analyst must authenticate the existing OAFLIX user and verify Studio membership/role before accessing submission data.
3. Hiding the Analyst entry point in Studio is not an authorization boundary.
4. Never ship Supabase service-role keys, signing credentials, or other server secrets in the APK or repository.
5. Do not widen current Storage SELECT/INSERT policies to make Analyst work. Audit existing creator/admin/assigned-moderator access first.
6. Prefer a short-lived, narrowly scoped handoff for the selected submission. The original source object must remain in the existing private bucket and must never be deleted by Analyst.
7. No production database, RLS, Storage policy or edge-function changes are included in this foundation commit.

## Processing lifecycle
1. Receive a selected video through Studio handoff or Android's document picker during standalone development.
2. Inspect metadata and validate that full-length content is landscape; portrait content is reserved for Shorts.
3. Process one video only. Persist a recoverable job state and use a single-work lock.
4. Generate local intermediate audio/frame samples and run local model stages.
5. Keep unaccepted results locally until the creator accepts or exports them.
6. After completion, cancellation, or recoverable failure, remove only Analyst-owned temporary audio, frames, scratch files and transient cache.
7. Verify temporary workspace cleanup before enabling the next analysis.
8. Never delete the source video, the Studio submission, or accepted metadata/subtitle files.

## Results contract
Potential outputs include timestamped subtitles, synopsis, short/long descriptions, genres, keywords, suggested age suitability, timestamped content-warning candidates with confidence, and suggested Shorts intervals. These are recommendations, not guarantees; the creator must review them.

## Model and runtime strategy
- Evaluate offline speech recognition and timestamp alignment first.
- Evaluate lightweight vision/scene models and audio/visual classifiers on real target phones.
- Evaluate a small quantized text model for metadata suggestions only after measuring memory, storage, thermal and battery impact.
- Model files are downloaded on demand, reused, versioned and removable by the user.
- Benchmark on representative lower/mid-range Android devices before claiming a feature is supported. Show model/device requirements and allow pause, cancel and cleanup.
- If a model cannot run acceptably on a device, explain the limitation; do not silently send the video to a cloud service.

## Delivery phases
A. Android shell, theme, navigation, app identity and exact launcher icon.
B. Secure Studio launch contract and authenticated handoff; review existing policies before any backend changes.
C. Local video inspection, orientation checks, single-job manager and crash-safe temporary workspace cleanup.
D. Offline subtitles and SRT/VTT export.
E. Description and metadata suggestions.
F. Scene/content-warning analysis with timestamps and confidence.
G. Shorts candidate suggestions and Studio hand-back.
H. Integration, performance, security and regression testing.

## Acceptance gates
- The approved three-screen design remains visually consistent and responsive.
- Analyst never removes or modifies the original Studio upload.
- A second analysis is blocked until cleanup is confirmed.
- Cancellation, process death and app restart all lead to safe cleanup/recovery.
- No secrets are committed to this public repository.
- No feature is described as AI-complete until its model and real-device behavior have been tested.
