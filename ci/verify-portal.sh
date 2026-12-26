#!/usr/bin/env bash
# Build-only verification. Never install the stub Firebase app on a courier's device.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/app" "$work/portal-preview"
cp -R gradle gradlew gradle.properties settings.gradle.kts build.gradle.kts "$work/"
cp -R app/build.gradle.kts app/src "$work/app/"
cp -R portal-preview/build.gradle.kts portal-preview/src "$work/portal-preview/"
if [[ -f local.properties ]]; then
    sed -n '/^sdk\.dir=/p' local.properties > "$work/local.properties"
fi
cat > "$work/app/google-services.json" <<'JSON'
{"project_info":{"project_number":"123456789000","project_id":"kurierx-build-only"},"client":[{"client_info":{"mobilesdk_app_id":"1:123456789000:android:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","android_client_info":{"package_name":"cz.courierledger"}},"api_key":[{"current_key":"placeholder-not-for-runtime"}]}],"configuration_version":"1"}
JSON
(
    cd "$work"
    bash gradlew -PportalPreview --no-daemon --console=plain \
        :app:testDebugUnitTest :app:assembleDebug \
        :portal-preview:testDebugUnitTest :portal-preview:assembleDebug \
        :portal-preview:assembleDebugAndroidTest
    if [[ "${PORTAL_EMULATOR_TESTS:-0}" == 1 ]]; then
        bash gradlew -PportalPreview --no-daemon --console=plain :portal-preview:connectedDebugAndroidTest
    fi
)
# Export only the offline preview and test results. Never sign or deploy the main app.
mkdir -p build/portal-check/app build/portal-check/preview
cp "$work/portal-preview/build/outputs/apk/debug/portal-preview-debug.apk" build/portal-check/
cp -R "$work/app/build/test-results/testDebugUnitTest" build/portal-check/app/
cp -R "$work/portal-preview/build/test-results/testDebugUnitTest" build/portal-check/preview/
