#!/bin/bash
# Выпуск обновления: заменяет ветку release (version.json + keeper.apk) — приложение берёт обновление оттуда.
# Использование: KEEPER_OUT=<папка с keeper.apk и version.json после build-apk.sh> ./publish-release.sh
set -euo pipefail
OUT="${KEEPER_OUT:?укажите KEEPER_OUT — папку с готовым APK}"
REMOTE="$(git -C "$(dirname "$0")" remote get-url origin)"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
cp "$OUT/keeper.apk" "$T/"
python3 - "$OUT/version.json" "$T" <<'PY'
import json, hashlib, os, sys
v = json.load(open(sys.argv[1])); apk = os.path.join(sys.argv[2], "keeper.apk")
assert hashlib.sha256(open(apk, "rb").read()).hexdigest() == v["sha256"], "sha256 не совпадает"
v["size"] = os.path.getsize(apk); json.dump(v, open(os.path.join(sys.argv[2], "version.json"), "w"))
print("выпуск", v["version"], v["code"])
PY
printf '# Хранитель — выпуски\n\nВетка только для обновлений приложения: `version.json` + `keeper.apk` (последняя версия). Приложение проверяет её само. Исходный код — в ветке `main`.\n' > "$T/README.md"
cd "$T" && git init -q -b release && git add -A && git commit -q -m "Выпуск $(python3 -c 'import json;print(json.load(open("version.json"))["version"])')"
git push -q --force "$REMOTE" release
