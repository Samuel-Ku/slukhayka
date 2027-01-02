# Етап 3: повний прогін до злиття — Room native SDK 36

План: `docs/discovery/2027-01-01-ci-2x/README.md` (етап 3). База коду —
`origin/main` `b38e3abb5a666a3d7041085511d5c31e9f939a68`. Це пряме доручення
без номера issue; патч не змінює `.github/workflows/ci.yml`, GitHub variables,
runner providers, branch protection, платні послуги, підписання, review gate
чи `scripts/merge-pr.sh`. Нові віддалені прогони не запускалися, вердикти не
змінювалися. #2352/#2353 не дублюються; #2356 не включений.

## Що додано

- `scripts/ci_router_sdk36_comparison.py` — read-only `compare`: через `gh api`
  читає два наявні GitHub Actions прогони, відновлює base/head/merge SHA з
  job log штатного Pure JVM, перевіряє однаковість ревізій, першої спроби,
  групи й набору класів. Далі звіряє JUnit XML, worker identities, сумісність
  Kover, агрегований coverage report/thresholds і квитанцію пілота. Немає
  записів у GitHub і немає запуску тестів.
- `scripts/tests/test_ci_router_sdk36_comparison.py` — 27 тестів на
  підставному GitHub API: повна пара, стабільний fallback, невірний merge SHA,
  застаріла/підмінена/відсутня квитанція, неповні артефакти й XML, хибні
  worker identities, несумісний Kover, пороги/проби покриття, provenance
  артефактів, розбіжність JUnit/покриття, відсутність виграшу.
- `docs/discovery/2027-01-01-ci-2x/sdk36-evidence.json` — відтворюваний
  read-only знімок `compare` для пари `53172012010` / `53031571051`.

## Блокер: повної пари на однакових ревізіях немає

На доступних GitHub Actions доказах немає штатного повного прогону й пілота
на однакових `base`/`head`/`merge` SHA, одній першій спробі, групі й наборі
класів. Усі наявні публічні прогони з квитанціями SDK 36:

| run | роль / PR | base | head | merge | attempt | запуск, s | SDK 36, s | SDK 36 (2/2), s | Kover, s | черга до SDK 36, s |
|---:|---|---|---|---|---:|---:|---:|---:|---:|---:|
| 53172012010 | штатний повний / #2349 | `bc8d968048478765cab49c2730c6ad6ece243d26` | `25c13073b7cc5ddbf8ad4e95af9a791606fbb06b` | `d80bd6cb797a888aaab5dcdde23d44735308b988` | 1 | 1742 | 858 | 942 | 498 | 9 |
| 53020239243 | штатний повний / #2243 | `252a113d6082069d347b519abddfd5f85f30f399` | `f8bd68f138f8f7d65b71816e6a6169f272ac30ed` | `8ad6bc8e8e5329061d845779e521ff2497ed8117` | 1 | 1168 | 1020 | 837 | 92 | 34 |
| 53031571051 | пілот прийнято / #2281 | `80262afff59434686149b4da2efda3911e41011a` | `8b3df1fda92636bbaf619da4ced82e4d8d49840` | `96fafde43f96713d1785206d617bf163228bcf7b` | 1 | 1940 | 202 | 890 | 422 | 624 |
| 53028513587 | штатний fallback / #2281 | `23b7ac623a984bf47285ab2df731832d6483c6ff` | `9cdd8161ee35714992e3cf86f513ed6552cad59a` | `009f4b4c5479374a52c07c684ae437159867bc28` | 1 | 1183 | 844 | 962 | 82 | 136 |
| 53024652841 | штатний fallback / #2281 | `23b7ac623a984bf47285ab2df731832d6483c6ff` | `b8599038d2170106a4eb1186c196e5174b795ef5` | `08360fcc683b54c6b749454dfbb854b9133c698e` | 1 | 1511 | 866 | 891 | 80 | 552 |

Кожна пара з пілотом `53031571051` дає `blocked` (код 2) через різні
base/head/merge SHA; навіть fallback-прогони тієї самої PR #2281 мають іншу
базу (`23b7ac62` проти `80262aff`) і інший head. Штатний `53172012010` має
66 класів / 657 тестів, пілот — 65 / 563; `53020239243` — 65 / 608; fallback
`53028513587` і `53024652841` — 65 / 608. Тому не можна приписати пілоту
виграш або підтвердити збіжність на одних ревізіях: пілотний джоб SDK 36
тривав 202 с проти 844–1020 с у штатних прогонах, але це різні base/head/merge
і різний набір класів. Повний час пілота 1940 с гірший за штатний baseline
1742 с через чергу 624 с і Kover 422 с. Розширення на наступну групу
зупинено; наступна група не готувалася.

## Що підтверджено на доступних доказах

- **Квитанція й приймання.** Пілот `53031571051`: `Receive SDK 36 evidence` і
  `Preflight SDK 36 candidate with Kover` успішні, hosted `Run Room native SDK
  36` пропущений; owner status `router-v5/53031571051/1/room-native-sdk36` на
  merge `96fafde4…` створений до старту джоби (`20:24:42Z` проти `20:24:55Z`),
  публікатор `53032876118` з main, carrier `18357761731` (954223 байти,
  `sha256:7a471843…`), опис `sha256:27770c7b…` збігається з перерахованим із
  класів JUnit і трьох артефактів. Лог preflight: `Kover covered 445
  instructions in StoredMetadataScrub.scrubOnce.`
- **Штатний fallback.** `53028513587`: `Receive` завершився успішно, але лог
  каже `No verified SDK 36 shadow evidence. Hosted tests still run.`;
  `Preflight` пропущений, hosted `Run Room native SDK 36` виконався. У
  `53024652841` `Receive` пропущений, hosted-тести виконалися. У
  `53020239243` і `53172012010` preflight теж пропущений, hosted-тести
  виконалися. Штатний запуск зберігається за відсутньої, застарілої,
  неповної чи непридатної квитанції та при зміні merge SHA.
- **JUnit XML.** У всіх п'яти прогонах 0 failures/errors/skipped: пілот
  65 класів / 563 тести, штатні 66 / 657 (`53172012010`) і 65 / 608 (решта).
  Публічний санітизований carrier прибирає імена тестів (`test-1…`), тому
  контракт звіряє ідентичність класу й лічильники, а не окремі назви тестів;
  це названа межа.
- **Worker identities.** Кожен прогін має два рядки — `sdk=35;sqlite=framework`
  і `sdk=36;sqlite=framework` — з різними PID і мітками: пілот
  `3456`/`1541222`, `53172012010` — `3492`/`5161`, `53020239243` —
  `3484`/`6774`, `53028513587` — `3354`/`6589`, `53024652841` —
  `3454`/`6651`. Вимога coverage gate про два різні native-звіти виконана.
- **Kover і покриття.** Shard-zero `native-sdk36.ic` кожного прогону проходить
  `ci_router_coverage.sanitize_kover` (пілот 3 440 837 байтів, штатний
  `53172012010` — 3 515 736); shard-one артефакт присутній. Агрегований XML
  кожного прогону проходить `scripts/verify_partition_coverage.py
  --ci-thresholds` і всі три `PartitionCoverageProbe`; присутні 10/10
  partition coverage артефактів. Пороги й чинна total/debug-агрегація #2353 не
  змінювалися.

## Команди перевірки

```sh
python3 -B -m unittest scripts.tests.test_ci_router_sdk36_comparison -q
python3 -B -m unittest scripts.tests.test_ci_router_receipt \
  scripts.tests.test_ci_router_jvm_receiver scripts.tests.test_ci_router_evidence \
  scripts.tests.test_ci_router_kover_preflight scripts.tests.test_ci_router_publish \
  scripts.tests.test_ci_router_transfer scripts.tests.test_ci_android_timing \
  scripts.tests.test_verify_partition_coverage -q
python3 -B -m unittest scripts.tests.test_doc_numbers \
  scripts.tests.test_declared_fields scripts.tests.test_test_partitions \
  scripts.tests.test_ci_workflow_path_scope -q
python3 scripts/ci_router_sdk36_comparison.py compare \
  --standard-run 53172012010 --pilot-run 53031571051 \
  --output docs/discovery/2027-01-01-ci-2x/sdk36-evidence.json
python3 scripts/ci_router_sdk36_comparison.py compare \
  --standard-run 53020239243 --pilot-run 53031571051
python3 scripts/ci_router_sdk36_comparison.py compare \
  --standard-run 53028513587 --pilot-run 53031571051
python3 scripts/ci_router_sdk36_comparison.py compare \
  --standard-run 53024652841 --pilot-run 53031571051
```

- Новий модуль: **27 тестів**, `OK`.
- Суміжні router/timing/coverage: **69 тестів**, `OK`.
- Сторожі доків/полів/вибору/workflow: **112 тестів**, `OK`.
- Усі чотири compare-пари повертають код **2** (`blocked`, `stop`).

## Мутації

П'ять мутацій через `scripts/mutate.sh --python` на чистому дереві; усі
`killed`, патчі застосовано й відкочено з однаковим sha256
`2128504b…` (записи — у `.mutations/runs.jsonl`):

| мутація | ціль | вердикт | тестів / падінь |
|---|---|---|---|
| `sdk36-merge-sha-ignored` — вважати merge SHA завжди однаковим | `RevisionsAndReceiptTest` | killed | 6 / 1 |
| `sdk36-incomplete-evidence-ignored` — не рахувати проблеми прогону блокером | `IncompleteEvidenceTest` | killed | 10 / 10 |
| `sdk36-pilot-fallback-accepted` — приймати пілотний fallback як штатний шлях | `FallbackAndVerdictTest` | killed | 7 / 6 |
| `sdk36-kover-compat-bypassed` — не відхиляти несумісний Kover-бінарник | `IncompleteEvidenceTest` | killed | 10 / 1 |
| `sdk36-receipt-description-not-checked` — не звіряти опис квитанції з класами й carrier | `RevisionsAndReceiptTest` | killed | 6 / 1 |
