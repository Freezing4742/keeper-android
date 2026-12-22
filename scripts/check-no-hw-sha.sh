#!/bin/sh
# Проверка ядра (libvault_native.so с символами, до strip): вне OpenSSL нет аппаратных инструкций SHA
# (ARMv8 sha1*/sha256*/sha512*). Трансляторы ARM на x86-эмуляторах (LDPlayer и т.п.) исполняют их неверно —
# SIGSEGV и неверный хэш. Крейт sha2 собирается программно (--cfg sha2_backend="soft", vault-native-android);
# если флаг пропадёт, здесь найдутся функции «4sha2» — сборка останавливается.
#
# Исключение — только функции вендоренного OpenSSL (SQLCipher), явным списком: реальные имена из
# llvm-objdump -d libcrypto.a (sha1-armv8, sha256-armv8, sha512-armv8, aes-cbc-sha*-armv8, armcap).
# Функции крейта sha2 («4sha2» в искажённом имени) не исключаются никогда.
#
# Запуск: check-no-hw-sha.sh <libvault_native.so> [llvm-objdump]
set -eu
SO="$1"; OBJDUMP="${2:-llvm-objdump}"
[ -f "$SO" ] || { echo "check-no-hw-sha: нет файла $SO"; exit 1; }
"$OBJDUMP" -h "$SO" | grep -q '\.symtab' || { echo "check-no-hw-sha: в $SO нет символов (.symtab) — нужен .so до strip"; exit 1; }

OPENSSL_FUNCS="_armv8_sha1_probe _armv8_sha256_probe _armv8_sha512_probe
asm_aescbc_sha1_hmac asm_aescbc_sha256_hmac asm_aescbc_sha512_hmac
asm_sha1_hmac_aescbc_dec asm_sha256_hmac_aescbc_dec asm_sha512_hmac_aescbc_dec
sha1_block_armv8 sha256_block_armv8 sha512_block_armv8"

"$OBJDUMP" -d "$SO" | awk -v allow="$OPENSSL_FUNCS" '
BEGIN { n = split(allow, a, /[ \n]+/); for (i = 1; i <= n; i++) if (a[i] != "") ok[a[i]] = 1 }
/^[0-9a-f]+ <.*>:$/ { fn = $0; sub(/^[0-9a-f]+ </, "", fn); sub(/>:$/, "", fn); funcs++; next }
/^ *[0-9a-f]+:[ \t]/ {
  insts++
  if (match($0, /\t(sha1[chmp]|sha1h|sha1su[01]|sha256h2?|sha256su[01]|sha512h2?|sha512su[01])([ \t]|$)/)) {
    m = substr($0, RSTART + 1, RLENGTH - 1); sub(/[ \t]+$/, "", m)
    if ((fn in ok) && fn !~ /4sha2/) { inside[fn]++; inTotal++ } else { outside[fn " " m]++; outTotal++ }
  }
}
END {
  printf "функций=%d инструкций=%d\n", funcs, insts
  for (k in inside) printf "  OpenSSL: %s — %d\n", k, inside[k]
  printf "внутри OpenSSL (исключено): %d\n", inTotal
  for (k in outside) printf "  ВНЕ OpenSSL: %s — %d\n", k, outside[k]
  printf "вне OpenSSL: %d\n", outTotal
  if (funcs < 100 || insts < 10000) { print "не разобран вывод objdump (мало функций или инструкций)"; exit 1 }
  if (outTotal > 0) { print "в ядре есть аппаратные инструкции SHA вне OpenSSL — нужен --cfg sha2_backend=\"soft\""; exit 1 }
  print "ok: аппаратных инструкций SHA вне OpenSSL нет"
}'
