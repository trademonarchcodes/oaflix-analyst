# OAFLIX Analyst

OAFLIX Analyst is the on-device video preparation companion for OAFLIX Studio.

## Product rules
- Preserve the approved OAFLIX Analyst visual design: cinematic black/deep navy surfaces, electric-blue accents, premium typography, rounded panels, dashboard, analysis workspace and results review.
- Use the exact launcher icon artwork and adaptive icon resources from OAFLIX Studio.
- Process one video at a time.
- Keep original source videos untouched. Automatically remove only temporary analysis artifacts after each run, and verify cleanup before allowing another run.
- Keep analysis local to the device. No paid AI APIs, cloud AI fallback, or automatic publication.
- Only send metadata/subtitles back to Studio when the creator explicitly accepts them.
- Do not modify the existing OAFLIX Supabase schema, RLS, Storage policies, or production edge functions without a separate architecture/security review and explicit approval.

## Project status
The first commit establishes the Android app shell and approved visual foundation. Video analysis engines, secure Studio handoff, model downloads, subtitle generation and Shorts detection are staged for later implementation and testing.

## Android project
- Module: `android/app`
- Package: `com.devlyon.oaflixanalyst`
- Minimum Android: 6.0 (API 23)
- Build: Gradle / Kotlin / Jetpack Compose
- Launcher artwork: copied from OAFLIX Studio resources without redesign.
