# Источник

Каталог `fuzz/` (цели фаззинга и затравки `seeds/`) взят без изменений из LibreCrate:
https://github.com/DavidNeurieder/LibreCrate, коммит c80bc59d5c2be9342df03bf7c68014540ffa4659 (тот же, что в `UPSTREAM_COMMIT`).

Лицензия — GNU AGPL-3.0, как у всего проекта (`LICENSE`).

Затравки нужны тесту ядра `vault-native/core/tests/fuzz_seed_corpus.rs`: он прогоняет их через те же точки входа, что и фаззер.
