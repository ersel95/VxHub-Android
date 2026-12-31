#!/bin/zsh
# From a crash to its line in VxHub: the proof app dies in every way, and sends the reports itself at its next start.
#   crash-proof/run.sh <adb serial> <server> <hub app id> [upload.sh of VxHubCrash-iOS]
# Then look at the groups of that app: each has the line marked `CRASH <kind>` in ProofActivity.kt.
# `early` has the line of `main` but is a group of its own: another function called it.
# `native` has no line (sent from outside the code), `anr` needs Android 11, `native` Android 12.
cd ${0:A:h}; serial=$1 server=$2 hub=$3 upload=${4:-../../VxHubCrash-iOS/tools/upload.sh} id=com.vxhub.crash.proof
[[ -n $hub ]] || { print 'run.sh <adb serial> <server> <hub app id>' >&2; exit 1 }
adb() { ~/Library/Android/sdk/platform-tools/adb -s $serial "$@" }
launch() { adb shell am start -W -n $id/.ProofActivity --es server $server --es hub $hub "$@" > /dev/null }
CRASH_SERVER=$server $upload build/outputs/mapping/release/mapping.txt --app $hub --version 1.2 || exit 1
adb uninstall $id > /dev/null 2>&1; adb install build/outputs/apk/release/crash-proof-release.apk > /dev/null || exit 1
# An ANR ends the app by itself, without the question to the user.
before=$(adb shell settings get global hide_error_dialogs | tr -d '\r'); adb shell settings put global hide_error_dialogs 1
for kind in main thread overflow memory native anr early; do
  launch --es crash $kind; sleep 2
  if [[ $kind == anr ]]; then for n in 1 2 3; do adb shell input tap 300 600 &; sleep 1; done; for n in {1..20}; do [[ -z $(adb shell pidof $id) ]] && break; sleep 1; done; fi
  adb shell am force-stop $id; sleep 1
done
[[ $before == null ]] && adb shell settings delete global hide_error_dialogs > /dev/null || adb shell settings put global hide_error_dialogs $before
launch --es crash error; sleep 3; adb shell am force-stop $id; launch; sleep 5; adb shell am force-stop $id
