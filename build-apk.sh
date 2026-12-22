#!/bin/bash
# Сборка APK «Хранитель» в Docker (Java, Android SDK, NDK и Rust — внутри образа build-env).
#   KEEPER_SECRETS — папка с ключом подписи keeper-release.jks + keeper-signing.properties (600, не в git)
#   KEEPER_OUT     — куда положить keeper.apk и version.json
# Если ключа нет — создаётся один раз. ВАЖНО: тот же ключ нужен для обновлений поверх установленного приложения.
set -euo pipefail
SRC="$(cd "$(dirname "$0")" && pwd)"
SECRETS="${KEEPER_SECRETS:?укажите KEEPER_SECRETS — папку ключа подписи}"
OUT="${KEEPER_OUT:?укажите KEEPER_OUT — папку для готового APK}"
IMAGE=local/keeper-build:1
KS="$SECRETS/keeper-release.jks"
PROPS="$SECRETS/keeper-signing.properties"
VERSION="$(cat "$SRC/VERSION")"
CODE="$(date +%y%m%d%H)"
PREV="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("code",0))' "$OUT/version.json" 2>/dev/null || echo 0)"
[ "$CODE" -gt "$PREV" ] || CODE=$((PREV + 1))

docker image inspect "$IMAGE" >/dev/null 2>&1 || docker build -t "$IMAGE" "$SRC/build-env"

umask 077
if [ ! -f "$KS" ]; then
  PASS="$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 32)"
  docker run --rm -e SP="$PASS" -v "$SECRETS:/out" "$IMAGE" keytool -genkeypair -keystore /out/keeper-release.jks \
    -storetype PKCS12 -alias keeper -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=PRIVATE Keeper" \
    -storepass:env SP -keypass:env SP >/dev/null 2>&1
  printf 'storeFile=/signing/keeper-release.jks\nstorePassword=%s\nkeyAlias=keeper\nkeyPassword=%s\n' "$PASS" "$PASS" > "$PROPS"
  chmod 600 "$KS" "$PROPS"
  echo "создан ключ подписи: $KS (пароль — в $PROPS)"
fi

# в контейнер — только исходники, кэши Gradle/Cargo и два файла подписи (не вся папка секретов)
docker run --rm --cpus 2 --memory 4600m -e CARGO_BUILD_JOBS=1 \
  -v "$SRC:/src" -v keeper-gradle:/root/.gradle -v keeper-cargo-reg:/opt/cargo/registry -v keeper-cargo-target:/tmp/librecrate-cargo-target \
  -v "$KS:/signing/keeper-release.jks:ro" -v "$PROPS:/signing/keeper-signing.properties:ro" \
  "$IMAGE" gradle --no-daemon -q -p /src --max-workers=1 "-Dorg.gradle.jvmargs=${GRADLE_JVM:--Xmx2048m -XX:ReservedCodeCacheSize=480m -Dfile.encoding=UTF-8}" :app:testDebugUnitTest :app:assembleRelease \
  -Psigning=/signing/keeper-signing.properties -PversionName="$VERSION" -PversionCode="$CODE"

APK="$SRC/app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "APK не собран (нет $APK) — подпись не настроена?"; exit 1; }
docker run --rm -v "$APK:/a.apk:ro" "$IMAGE" apksigner verify /a.apk

# Ядро без аппаратных инструкций SHA2: трансляторы ARM на x86-эмуляторах исполняют их неверно (SIGSEGV).
# Программную реализацию включает --cfg sha2_backend="soft" в vault-native-android/build.gradle.kts —
# если флаг пропадёт при правке, сборка остановится здесь. AES/PMULL пока только печатаются.
docker run --rm -v "$APK:/a.apk:ro" "$IMAGE" sh -c '
  set -e; cd "$(mktemp -d)"; unzip -q /a.apk lib/arm64-v8a/libvault_native.so
  "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump" -d lib/arm64-v8a/libvault_native.so > dis.txt
  # число разобранных инструкций (строки вида «  адрес:  байты  мнемоника»): пустой/непонятный вывод — не «чисто»
  total=$(grep -cE "^ *[0-9a-f]+:[[:space:]]" dis.txt || true); echo "инструкций=$total"
  [ "$total" -ge 10000 ] || { echo "не разобран вывод objdump (инструкций: $total)"; exit 1; }
  bad=0
  for i in sha256h sha256h2 sha256su0 sha256su1 sha512h; do n=$(grep -cw "$i" dis.txt || true); echo "$i=$n"; [ "$n" -eq 0 ] || bad=1; done
  for i in aese aesd pmull; do echo "$i=$(grep -cw "$i" dis.txt || true) (только для сведения)"; done
  [ "$bad" -eq 0 ] || { echo "в libvault_native.so есть инструкции SHA2 — нужен --cfg sha2_backend=\"soft\""; exit 1; }'
mkdir -p "$OUT"
install -m 644 "$APK" "$OUT/keeper.apk.new" && mv -f "$OUT/keeper.apk.new" "$OUT/keeper.apk"
printf '{"version": "%s", "code": %s, "sha256": "%s"}\n' "$VERSION" "$CODE" "$(sha256sum "$OUT/keeper.apk" | cut -d' ' -f1)" > "$OUT/version.json"
[ -n "${KEEPER_OUT_OWNER:-}" ] && chown -R "$KEEPER_OUT_OWNER" "$OUT"
echo "готово: $OUT/keeper.apk ($VERSION, $CODE, $(du -h "$OUT/keeper.apk" | cut -f1))"
