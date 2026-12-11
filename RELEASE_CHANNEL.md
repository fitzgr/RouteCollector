# Drive Buddy Android update channel

All approved, tested Android APK updates for Grant use the permanent GitHub release `latest-debug`. Do not create a new release tag for normal phone testing. Keep both stable asset names unchanged: `routecollector-debug.apk` and `update.json`. The latter must point at the former and describe the same APK version.

The integrated development branch is currently `feature/combined-drivebuddy-dec08`. Build and run unit tests, verify the established APK signing certificate, publish the APK first and the matching manifest second, then verify both links. Never publish an older or untested branch over this channel. Update the canonical branch workflow when the integrated branch changes. Other experiments may use CI artifacts without replacing the phone update channel.

Permanent release: https://github.com/fitzgr/RouteCollector/releases/tag/latest-debug
