# Publishing Trackpad on Google Play

Everything the store needs is in this repo. Follow the steps in order.

## 0. What's ready
| Item | Where |
|---|---|
| Signed app bundle (`.aab`) | `./gradlew bundleRelease` → `app/build/outputs/bundle/release/app-release.aab` (also attached to each GitHub release) |
| Store listing text | `store/listing.md` |
| Icon + feature graphic | `store/graphics/` |
| Data safety + App content answers | `store/data-safety.md` |
| Privacy Policy | https://thrishankkuntimaddi.github.io/trackpad/privacy.html (`docs/privacy.html`) |
| Terms of Service | https://thrishankkuntimaddi.github.io/trackpad/terms.html (`docs/terms.html`) |
| In-app links to both | App → Settings → Privacy Policy / Terms of Service |

## 1. The upload key (keep it safe)
The release bundle is signed with an **upload key**, which is stored *outside* this repo:
```
../trackpad-signing/upload-keystore.jks      the key
../trackpad-signing/keystore.properties      its passwords
```
A copy of `keystore.properties` sits in the repo root so Gradle can find the key. It is git-ignored and never committed.

**Back up both files somewhere safe** (password manager, encrypted drive). With Play App Signing (the default),
Google holds the real app-signing key. If you lose the upload key, you can ask Google to reset it, but that takes days.

To build on another machine, copy both files there and fix the `storeFile=` path in `keystore.properties`.

## 2. Create the developer account
1. Go to https://play.google.com/console and sign up ($25 one-time fee). Choose a **Personal** account.
2. Verify your identity and contact details. Google asks for ID.
3. **New personal accounts must run a closed test first:** at least **12 testers** opted in for **14 days in a row**
   before you can apply for production. Plan for that (step 6).

## 3. Create the app
Play Console → **Create app**
- App name: `Trackpad: Mouse & Keyboard`
- Default language: English
- App or game: **App** · Free or paid: **Free**
- Accept the declarations.

## 4. Store listing
Copy the text from `store/listing.md`, upload `store/graphics/icon-512.png` and
`store/graphics/feature-graphic-1024x500.png`, and add screenshots:
- **Phone screenshots (required, 2–8):** on a phone, open the app and take screenshots (Power + Volume Down) of:
  the trackpad with fingers down, the keyboard open, the Settings screen and the pairing dialog.
- **Tablet screenshots (recommended):** do the same on the Pad 5. The app looks best on tablets.

## 5. App content
Fill in each section with the answers in `store/data-safety.md` (privacy policy, ads, app access, content rating,
target audience, data safety, and the **foreground service** declaration with a short video).

## 6. Testing, then production
1. **Testing → Closed testing → Create track**, upload `app-release.aab`, add release notes, and add testers by
   email list or a Google Group. Share the opt-in link with at least 12 people and keep them opted in for 14 days.
2. After 14 days: **Dashboard → Apply for production**, answer the questions about your test, then create a
   **Production** release with the same (or a newer) bundle.
3. Review usually takes from a few hours up to a few days.

## 7. Releasing updates
1. Bump `versionCode` (must always increase) and `versionName` in `app/build.gradle.kts`.
2. `./gradlew bundleRelease`
3. Upload the new `.aab` to a new release on your track.

## Notes
- `targetSdk` is 36, so the app meets Google Play's current target API requirement.
- The app needs the Bluetooth **HID Device** profile. Phones without it show a clear message. You can exclude
  unsupported devices later in **Release → Device catalog** if you get reports.
- To skip the store, people can also install the APK attached to each
  [GitHub release](https://github.com/thrishankkuntimaddi/trackpad/releases).
