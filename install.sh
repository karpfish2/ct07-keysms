#!/bin/bash
# Установка на CT07: WRITE_SECURE_SETTINGS + права на SMS/контакты/телефон, вычеркнуть из «режима мыши»,
# назначить приложением SMS по умолчанию (только оно получает входящие SMS_DELIVER), запустить.
# Откат: adb shell settings put secure sms_default_application com.android.mms
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
PKG=io.github.keysms
if [ -z "${ANDROID_SERIAL:-}" ]; then
    ANDROID_SERIAL=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
    export ANDROID_SERIAL
fi
"$DIR/scripts/ct07-install.sh" "$DIR/build/app.apk" .SmsActivity
for p in READ_SMS SEND_SMS RECEIVE_SMS RECEIVE_MMS RECEIVE_WAP_PUSH READ_CONTACTS READ_PHONE_STATE CALL_PHONE; do
    adb shell pm grant $PKG android.permission.$p
done
CUR=$(adb shell settings get secure sms_default_application | tr -d '\r')
if [ "$CUR" != "$PKG" ]; then
    echo "• SMS по умолчанию было: ${CUR:-<нет>}"
    adb shell settings put secure sms_default_application $PKG
fi
# Система сама выдаёт WRITE_SMS приложению по умолчанию при первом SMS; выдаём сразу, чтобы писать в провайдер.
adb shell appops set $PKG WRITE_SMS allow
echo "• SMS по умолчанию: $(adb shell settings get secure sms_default_application | tr -d '\r')"
adb shell am force-stop $PKG
adb shell am start -n $PKG/.SmsActivity >/dev/null
echo "• права выданы, перезапущено"
