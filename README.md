# OAFLIX Analyst

OAFLIX Analyst is the on-device video preparation companion for OAFLIX Studio.

## Product rules
- Preserve the approved OAFLIX Analyst visual design: cinematic black/deep navy surfaces, electric-blue accents, premium typography, rounded panels, dashboard, analysis workspace and results review.
- Use the exact launcher icon artwork and adaptive icon resources from OAFLIX Studio.
- Process one video at a time.
- Keep original source videos untouched. Automatically remove only temporary analysis artifacts after each run, and verify cleanup before allowing another run.
- Keep analysis local to the device. No paid AI APIs, cloud AI fallback, or automatic publication.
- Model files are downloaded only after the user chooses a model; after download, inference is offline and on-device.
- Only send metadata/subtitles back to Studio when the creator explicitly accepts them.
- Do not modify the existing OAFLIX Supabase schema, RLS, Storage policies, or production edge functions without a separate architecture/security review and explicit approval.

## Implementation status
- Native Kotlin/Jetpack Compose Android application shell and approved visual foundation.
- Exact OAFLIX Studio launcher icon/adaptive icon resources copied without redesign.
- Read-only video selection and metadata inspection.
- App-private temporary analysis workspaces with ownership checks, crash recovery and safe cleanup.
- Audio-track remux extraction and a streaming MediaCodec decode/resample pipeline targeting 16 kHz mono PCM16 WAV.
- Pinned whisper.cpp native CPU integration and timestamped subtitle result types with SRT/WebVTT formatting.
- Native APK CI build verified for the Whisper integration. Audio conversion is newly added and awaits CI verification and device testing.
- Not yet complete: model download/verification UI, end-to-end transcription flow, subtitle export UI, scene/content analysis, Shorts suggestions, Studio handoff and physical-device validation.

## Privacy and storage
- Original video stays at its existing source URI and is never deleted by Analyst.
- Temporary audio/WAV/transcription processing files live only inside the active app-private job workspace and are cleaned after completion/cancellation or on crash recovery.
- Whisper model files are separate reusable app-private downloads, not bundled in the APK and not removed with per-video temporary files.
- No separate database is required for temporary analysis jobs.

## Android project
- Module: `android/app`
- Package: `com.devlyon.oaflixanalyst`
- Minimum Android: 6.0 (API 23)
- Build: Gradle / Kotlin / Jetpack Compose
- Native speech engine: pinned whisper.cpp submodule, CPU-only build
