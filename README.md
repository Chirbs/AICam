# SmartFrame — AI composition-coach camera for Android

Built for the **Huawei P60 Pro (Snapdragon 8+ Gen 1, Android 12 / EMUI 14.2, no root)**.
Kotlin · Jetpack Compose · CameraX + Camera2 interop · **ML Kit models bundled in the APK** (no Google Play Services needed).

## 1. Build an APK with one click (GitHub Actions)

1. Create an empty GitHub repository and upload the contents of this folder (keep the `.github` folder).
2. Open **Actions → "Build & Release SmartFrame" → Run workflow**, enter a version (e.g. `1.0.0`), keep *Publish a GitHub Release* ticked, press **Run workflow**.
3. After ~5–8 minutes the APK is under **Releases** (and under the run's *Artifacts*). Pushing a tag such as `v1.0.1` does the same.
4. Copy the APK to the phone and install it (allow "install unknown apps" for your file manager/browser).

**Optional – stable signing key (one click):** use a **private** repo, then run **Actions → "Generate signing keys" → Run workflow**.
It creates the keystore with random passwords and puts `SECRETS.txt` (all four values: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) and `release.jks` into the artifact **signing-keys-KEEP-PRIVATE** (kept 1 day). Add each line as a repository secret (Settings → Secrets and variables → Actions) and back the files up – losing them means future updates can't install over old ones.
Fully automatic variant: first add a repository secret `ADMIN_TOKEN` (fine-grained personal access token for this repo with *Secrets: Read and write*); the workflow then creates the four secrets itself. It refuses to overwrite existing keys unless you tick *force*.
Without secrets the APK is signed with an auto-generated debug key (works, but updates may not install over older builds).

Local build: open in Android Studio (Koala+, JDK 17) and run, or `gradle :app:assembleRelease` with Gradle 8.9.

## 2. How the app works

Every camera frame (~15–25 fps on this SoC) is analysed on-device:

| Layer | What it uses |
|---|---|
| Person / pose | ML Kit Pose (bundled), 33 landmarks → eyes, ears, shoulders, elbows, wrists, hands, hips, knees, ankles |
| Faces | ML Kit Face (eyes open, smile, head yaw, box) |
| Objects / scene | ML Kit Object Detection + Image Labeling (bundled) |
| Classical vision | luma + chroma grid, Sobel gradients, Hough-lite diagonal lines, symmetry test, horizon finder, clipping, sharpness, glare/catchlight pixel test |
| Sensors | gravity (roll/pitch), gyro (shake) |

**Styles:** Auto, Portrait, Full body, Person + scene, Landscape, Object, Macro, Pets & animals.
**Auto** picks the style (with ~1 s hysteresis) and applies lens/zoom/AF presets; Portrait → 3.5× (≈80 mm eq.), Landscape → 1×, Macro → macro AF, Pets → flash off + burst when moving.

**On screen:** thirds grid, level line, target silhouette + ghost pose you must fit into, live skeleton coloured by error (green/amber/red), horizon target, symmetry axis, power points, convergence of leading lines, focus aim, big direction arrow. The banner always shows **which rule** the advice comes from; tap it to see every rule currently checked. 12 poses (6 portrait, 6 full-body) with "Match me" (nearest pose) or suggested list ◀ ▶.
**Calm UI:** one instruction at a time (stays ≥ 2 s, needs ~0.5 s of persistence before it appears, no number flicker), with the rule name above it; tap the banner for the next 2–3 steps. A **yellow frame** marks what to aim at (tap anything to choose your own subject; tap its frame again to clear), a **dashed green frame** shows where it should end up. The **💡 Photo idea** thumbnail (tap to enlarge) is a schematic of the target photo. Secondary controls are under **⚙ More**.
**Smart shutter** fires when no blocking rule is violated for ~0.9 s. Timer 3/10 s, burst, HDR scene mode, flash, EV, tap-to-focus.

## 3. Rules implemented (rule name = tag shown in the banner)

**Geometry** – Rule of thirds / Golden ratio (nearest of 8 intersections) · Horizon tilt 0° ±0.5° (Dutch angle >15° respected) · Leading lines (Hough diagonals + convergence point) · Lead room 15–30 % (gaze from nose-vs-shoulders; movement for pets) · Frame-edge cleanliness (subject and secondary objects) · Background intersections (vertical line growing out of head) · Natural frame (dark surround) · Symmetry axis within 2 %.
**Portrait** – Forbidden crop lines (ankles, knees, hips, waist, elbows, wrists, neck) · Headroom 5–15 % · Eyes on upper third · Perspective distortion (face >15 % of frame at <35 mm eq. → switch to tele) · 50–135 mm eq. portrait range · Camera pitch 0–10° above eye level · Nose-tip / three-quarter rule (head yaw) · Hands cut / pointing at lens · Group: overlap, depth plane, blinks · Chin/neck low-angle · Glasses glare · Catchlights · Limb-over-torso.
**Landscape / architecture** – Horizon placement (never 50/50 unless a reflection is detected; lower third for rich sky, upper third otherwise) · Depth layers (fg/mid/bg) · Verticals / keystone (pitch + vertical-line share) · Scale reference.
**Light & colour** – Clipping (white/black %) · Facial lighting pattern (side/Rembrandt, butterfly, flat, raccoon eyes, forehead specular) · Backlight → HDR / fill flash / meter on face · Colour harmony (complementary / analogous / too busy) · Skin colour cast · Figure-ground separation (light, colour, sharpness).
**Pets** – Eye-level · Focus on head/eyes (auto-aimed) · Lead room · Ears/tail/paw clipping · Motion vs freeze (auto burst) · Flash startle (flash auto-disabled).
**Extra** – Rule of odds · Diagonals vs horizontals · Declutter background · Macro focal plane (focus locked on the most detailed spot, f/2.8–4).

## 4. Honest limits (please read)

* **I could not compile or run this on a device in my sandbox.** The first Actions run may expose a small typo or API mismatch; paste the log and it is a quick fix.
* **Huawei restrictions.** EMUI usually exposes only the logical main camera to third-party apps. The 3.5× periscope is then reached through the zoom ratio (the system chooses the lens). The ⓘ button lists every camera id, aperture list and maximum JPEG size the system really exposes. If the variable aperture (f/1.4–f/4.0) is *not* listed there, the f/ chip is disabled and Huawei's pipeline keeps control. When available, fixing f-number switches auto-exposure off; a small luma-based controller keeps exposure (shutter + ISO) – good, but not as clever as Huawei's own AE.
* **Resolution.** Capture requests the highest 4:3 JPEG the system offers to apps; 50 MP "high-res" modes are often hidden from third-party apps (ⓘ shows what exists). Many Huawei devices give ≈12 MP binned output.
* **Heuristics, not magic.** Catchlight/glare, keystone, leading lines, symmetry, natural frame, colour harmony and facial-light classification are classical-vision heuristics tuned for typical scenes. Fists/clenched hands are not detected; animal boxes come from ML Kit's coarse object detector (labels via Image Labeling); the nose-tip rule uses head yaw rather than a face contour.
* Portrait lock only; rear cameras only (front camera not implemented in v1).
* ML Kit "bundled" models work offline; the pose-detection artifact is a beta.

## 5. Project layout
`app/src/main/java/com/smartframe/camera` → `ai/` (Model, FrameAnalyzer, LumaAnalyzer, CompositionCoach, PoseLibrary, StyleResolver), `camera/` (CameraController, LensCatalog, ApertureController, LevelSensor), `ui/` (CameraScreen, Overlay), `SmartFrameEngine.kt`, `MainActivity.kt`.
