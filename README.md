# ReplyPilot AI

A Kotlin + Jetpack Compose notification-listener auto-reply application for WhatsApp, WhatsApp Business, Facebook Messenger, Telegram and TikTok.

## Build without Android Studio

Requirements: JDK 17, Android SDK platform 34, Android build-tools 34.0.0, `curl` (or `wget`) and `unzip`.

```bash
./gradlew assembleDebug
```

The `gradlew` launcher bootstraps the pinned Gradle 8.9 distribution directly. It intentionally does not require `gradle-wrapper.jar`. The resulting APK is `app/build/outputs/apk/debug/app-debug.apk`.

Push to GitHub to run `.github/workflows/build-apk.yml`, or trigger it from Actions > Build debug APK > Run workflow. Download the `replypilot-debug-apk` artifact from the workflow run.

## Setup

1. Install the debug APK.
2. Open ReplyPilot AI and grant Notification Access from the permission card.
3. Add an OpenAI-compatible chat-completions endpoint, API key and model.
4. Configure platform and group-chat switches, ignored contacts and reply delay.
5. Save settings, then enable Master automation.

## Important behavior and limitations

- The app only responds to notifications posted by the supported package names that expose a notification action containing `RemoteInput`. It cannot reply where an app does not publish an inline-reply action.
- Group detection uses Android's group-conversation extra and a title `Group: Sender` fallback. Notification formats vary by app and version; validate on each target app/device before relying on it.
- The group-chat controls are applied to WhatsApp and WhatsApp Business group notifications. Other platforms use their available notification metadata and do not have a platform-specific group toggle in this first release.
- A six-message in-memory conversation context is maintained per thread. It is cleared when the Android service process is killed.
- Activity logs are in-memory and are cleared when the process is recreated. The clear button clears the visible dashboard list only.
- The API key is stored in DataStore Preferences as requested. Preferences are app-private but are not encrypted by this implementation. Do not use a shared or compromised device; a production release should encrypt secrets with Android Keystore-backed encryption.
- Auto-replies are sent automatically. The configured system prompt should instruct the model not to make commitments, disclose sensitive data, or handle financial, legal, medical or other high-impact decisions without the account owner's review.
- Android may restrict background execution or notification actions. This implementation uses a `NotificationListenerService`, coroutine scope, bounded reply delay, deduplication and per-thread cooldown, but cannot guarantee delivery.

## Package details

- Application ID: `com.replypilot.ai`
- Min SDK: 26 (Android 8.0)
- Target / compile SDK: 34
- Java / Kotlin target: 17


## Contact-aware personalization

The dashboard includes a **Contacts & Personalization** section. Add a profile with the sender name as it appears in notifications, select **All platforms** or one platform, choose a tone, and enter contact-specific instructions. Profiles are stored in DataStore Preferences and included in the AI system context only when the notification sender matches. A platform-specific profile takes precedence over an all-platform profile. Saving another profile with the same name and platform replaces the previous one; profiles can be disabled or deleted.

For group notifications, the listener first tries the group-title format (`Group: Sender`) and then Android `MessagingStyle` sender metadata. If an app does not expose the sender's name in its notification, the app cannot reliably identify that person; use the exact sender label exposed by the notification. Contact matching is case-insensitive and ignores repeated whitespace, but does not infer identities from message content or phone contacts.

**Example profile**
- Contact name: `Glory`
- Platform: `WhatsApp` (or `All platforms`)
- Tone: `Romantic and affectionate`
- Instructions: `Speak warmly and affectionately. If she asks where to send a payment, provide only the account details I have explicitly entered here: [your verified account details]. Never claim that a payment was made or received unless I confirm it.`

The app does not automatically import address-book contacts. Notification titles and sender metadata vary by app and version, so validate the displayed sender name on the target device before enabling automatic replies.
