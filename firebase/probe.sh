set -euo pipefail
test "$FIREBASE_AUTH_EMULATOR_HOST" = 127.0.0.1:9099
test "$FIRESTORE_EMULATOR_HOST" = 127.0.0.1:8080
node <<'JS'
const {initializeApp}=require('firebase-admin/app')
const {getAuth}=require('firebase-admin/auth')
const {getFirestore}=require('firebase-admin/firestore')
const crypto=require('node:crypto')
const app=initializeApp({projectId:'demo-kurierx'})
async function seed(){
 const uid=require('fs').readFileSync('firestore.rules','utf8').match(/request.auth.uid == "([A-Za-z0-9]+)"/)[1]
 await getAuth(app).createUser({uid,email:'test-owner@example.test',password:'local-only-test-pass'})
 await getFirestore(app).doc('activation_keys/'+crypto.createHash('sha256').update('KXABCDEFGHJKLM').digest('hex')).set({trainer:true,status:'UNUSED'})
}
seed().then(()=>process.exit(0)).catch(e=>{console.error(e);process.exit(1)})
JS
adb reverse tcp:9099 tcp:9099
adb reverse tcp:8080 tcp:8080
probe() {
  local stage="$1" result=""
  adb shell am force-stop cz.courierledger
  adb logcat -c
  adb shell am start -W -n cz.courierledger/.SessionProbe --es stage "$stage"
  for n in {1..100}; do
    result=$(adb exec-out run-as cz.courierledger cat "files/$stage.status" 2>/dev/null || true)
    if [[ "$result" == PASS ]]; then echo "KX passed $stage"; return 0; fi
    if [[ "$result" == FAIL* ]]; then echo "$result"; return 1; fi
    sleep 1
  done
  adb logcat -b crash -t 25
  exit 1
}
probe owner
probe ownerReturn
probe ownerLogin
# Only discard the synthetic test account inside this disposable emulator.
adb shell pm clear cz.courierledger
probe trainer
probe trainerReturn
