# Firebase integration

The Android applications use the existing Firebase project `rustgram-8ed6a`.
`TMessagesProj_App/google-services.json` is the canonical downloaded configuration;
do not edit client identifiers or copy a production client into another package.
No service-account credentials belong in the application or repository.

## Configuration and actual use

| Component | Source and use |
| --- | --- |
| Google Services plugin | Root `build.gradle`, version 4.5.0; applied by the four APK modules |
| Shared routing | `gradle/firebase.gradle` assigns the canonical JSON after each plugin task is registered; checks the project and requested application ID when that task executes |
| Android library | `TMessagesProj` consumes Firebase SDKs; it does not generate a second Firebase resource configuration |
| Firebase dependencies | `TMessagesProj/build.gradle`: BoM 35.1.0; Analytics, Crashlytics, Messaging and Phone Number Verification; App Indexing explicitly 20.0.0 |
| Crashlytics plugin | Root `build.gradle`, version 3.0.8 |
| Analytics | `FirebaseAnalyticsHelper` honors saved `CherrygramPrivacyConfig.googleAnalytics`; manifests default collection to false; production additionally retains its existing hard deactivation |
| Crashlytics | Existing `CherrygramFirebaseConfig` and crash helpers initialize collection and report application errors |
| Messaging | `PushListenerController.GooglePushListenerServiceProvider` obtains the token; `GcmPushListenerService` handles updates; `PushListenerController` registers it with Telegram |
| Phone Number Verification | `FirebasePhoneNumberVerificationHelper` retains the existing login/passkey integration |
| App Indexing | `LaunchActivity` uses `FirebaseUserActions` for assistant actions |
| Remote configuration | The existing helper uses local cached configuration with no configured network sources; no Firebase Remote Config SDK is added |

The five previous Google Services JSON files in the library and alternative APK
modules were removed. They referred to `rustgram-android` or `tmessages2` and could
select another Firebase identity. The canonical file remains a genuine download
for `rustgram-8ed6a`.

Production remains `me.s0nd3r.rustgram`; debug uses
`me.s0nd3r.rustgram.debug`; HockeyApp beta uses `me.s0nd3r.rustgram.beta`.
Namespaces, signing and existing package names are unchanged. The canonical JSON
currently registers production only. A missing debug or beta client fails that
variant's Google Services processing with registration instructions; it does not
prevent production configuration.

Production retains its existing Analytics deactivation flag and disabled
advertising-ID collection. Earlier versions could persist Firebase collection
enabled despite a saved application opt-out; a manifest default alone cannot
override that SDK state before providers initialize. Enabling production Analytics
therefore requires a separately verified consent migration. The helper now honors
the saved preference in variants where collection is permitted. No Console receipt
or delivery is established by this source change.

## External settings

For debug or beta builds, open the existing
[Firebase project settings](https://console.firebase.google.com/project/rustgram-8ed6a/settings/general),
add Android apps with the exact package names above, register the actual signing
fingerprints required by the relevant Google services, and download the updated
`google-services.json` containing the registered clients. Replace the canonical
file with that genuine download. A second Firebase project is unnecessary.

FCM delivery also requires the Telegram application backend to be authorized to
send through the new Firebase project. Review the application's push configuration
at [my.telegram.org/apps](https://my.telegram.org/apps), following
[Telegram's push configuration documentation](https://core.telegram.org/api/push-updates#configuring-the-application).
Token retrieval and `account.registerDevice` do not prove sender authorization.
The repository contains no backend service-account credential or proof of delivery.
Do not embed a service-account JSON in an APK to resolve a backend permission issue.

Detaching an old Google service account can revoke backend sending, administration
or CI access that used that account. It does not itself remove client SDKs or
change the new application's JSON. The backend permissions and real delivery must
be checked independently by the project owner.

The Huawei wrapper still has a separate legacy AG Connect configuration for
`uz.unnarsx.cherrygram`. A Huawei release needs a genuine AG Connect registration
for its application ID and signing certificate. Its Firebase JSON cannot replace
the HMS configuration. Huawei/beta wrappers also need their API23 minimum checked
against the shared library and Firebase SDKs requiring API24 before those variants
are released; the production build already uses the compatible minimum.

Google Maps keys are separate credentials. The login OAuth audience can be updated
by Telegram configuration. Neither is replaced with a Firebase API key or a new
Firebase OAuth client automatically. Legacy Java/Kotlin package names do not
identify the active Firebase project and remain unchanged.

## Verification

The production workflow builds `:TMessagesProj_App:assembleAfatRelease` and checks
generated Google Services resources against the canonical JSON, the merged
production manifest, private initialization provider, application ID and consent
defaults. It also checks that the debug processing task either uses a registered
client or rejects a missing registration with explicit instructions. It uploads a redacted
`RustGram-Firebase-Build-Evidence` report. Credentials are not printed in that
report. These are build checks; Console receipt, Telegram push delivery and
backend permissions require separate runtime evidence.
