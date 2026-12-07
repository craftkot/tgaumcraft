# Направление: алхимия / feature/alchemy

**Статус:** 🟡 активно — M04.1 (зеркала эссенции). Следующий блок M05 только после приёмки M04.
**Начало ветки:** общий main с правилами параллельной работы (18.10.2026).
**Основной план:** [ROADMAP_RU.md](../../ROADMAP_RU.md).
**Связанные файлы:** `analysis/HANDOFF_2026_10_17_ALCHEMY_GAMEPLAY_VERIFIED_RU.md`, `src/neoforge/java/dev/ehtid/thaumcraft/blockentity/EssentiaMirrorBlockEntity.java`, `tools/client_smoke.sh`.

## Уже подтверждено
- #174 real Minecraft SUCCESS: удалённая банка → локальная банка через реальную связанную пару.
- #181 real Minecraft SUCCESS: добыча зеркала, сохранение адреса в предмете, разрыв связи.
- #206 full NeoForge SUCCESS: код после исправления обратного потока успешно компилируется.
- #209 real Minecraft **FAILURE**: обратное направление **не принято**. Точная ошибка ещё требует артефактов/диагностики.

## Очередь задач
1. **🟡 M04.1** — причина #209 подтверждена: fixture пыталась ставить блоки в ещё не загруженные чанки. Исправлен тест: телепорт рядом с парой, `/forceload` + обязательный `/execute if loaded` по обеим точкам и серверная проверка блоков до debit. **Нужен новый успешный реальный Minecraft run**, прежде чем закрывать M04.1.
2. 🔴 M04.2 — доказать перенос локальная банка → удалённая; исключить дюпы/несоответствие аспектов.
3. 🔴 M04.3 — проверить совместимость с трубами/буферами и нестабильность.
4. 🔴 M04.4 — загрузка/выгрузка чанков, restart/re-link, NBT.
5. 🔴 M04.5 — оригинальный survival-рецепт/внешний вид/сигналы.
6. 🔴 M04.6 — full build + настоящий Minecraft smoke; PR на main.

## Журнал
- 18.10.2026: **ветка только подготовлена для изоляции**, код механик в рамках организации GitHub не менялся.
- При каждом новом коммите **в эту ветку** добавлять SHA, тест, выполненный пункт и точную следующую задачу.

## 18.10.2026 — реальный лог #209 получен
- Файл `build_209_step_103_container_0.txt`, реальные строки: `CLIENT_WINDOW=YES after 99 seconds`, `REAL_MINECRAFT_WORLD_ALLOW_COMMANDS=ON`, `INTEGRATED_WORLD_START_LOG=YES`; кадр `50-linked-essentia-mirrors-world` показывает лес, а не установленные зеркала.
- После команд в далёких координатах Minecraft шесть раз ответил `That position is not loaded` (22:23:29–22:24:00). Команда телепорта выполнилась только 22:24:13, уже после прежней попытки построить fixture. Поэтому `REAL_GAMEPLAY_MILESTONE_MISSING=MIRROR_REMOTE_DEBIT` НЕ свидетельствует об ошибке транспорта: подтверждена проблема порядка подготовки мира.
- Новый `tools/client_smoke.sh`: игрок заранее телепортируется к обеим парам, `wait_for_mirror_chunk` опрашивает настоящую загруженность на сервере (а не наличие введённой команды) и fail-fast при невозможности построить fixture; `assert_mirror_placed` подтверждает настоящие зеркальные блоки в мире до оценивания транспорта. Прямая и обратная линии защищены одинаково.
- **Состояние:** M04.1 🟡 (исправление требует подтверждения game CI); M04.2 🔴. Сохранять границы `feature/alchemy`; не пушить в `main`.

- Исправлена тонкость Bash `set -o pipefail`: ранее `grep ... | grep -q` мог вернуть SIGPIPE первого процесса даже при найденном маркере. Пробы загрузки и размещения теперь используют **один** `grep -E -q` по строке `[CHAT]` из клиента. Наличие исключительно введённой команды без ответа сервера не считается успехом.
- Тест игрового клиента запущен для предыдущего коммита `ba452e7`: CircleCI [#220](https://circleci.com/gh/craftkot/tgaumcraft/220), при записи PENDING. Усовершенствование `grep` внесено ПОСЛЕ запуска этого job и будет проверено следующей дешёвой CI; при провале #220 не считать её код полностью протестированным.

## 18.10.2026 — усилена игровая проверка переноса (после #220)
- [#220](https://circleci.com/gh/craftkot/tgaumcraft/220): **FAILURE**. Текст job log недоступен через GitHub commit status. **Нельзя заявлять**, что причиной были чанки или механизм до разбора конкретного лога #220.
- В `LegacyEssentiaMirrorLogic` добавлена чистая контрольная проверка `conservedOneUnit(sourceBefore, sourceAfter, sinkBefore, sinkAfter)`; 8 core-тестов на корректный дебет/кредит и отрицательные случаи (нет дебета, двойной кредит, уменьшение на две единицы, отрицательные состояния).
- В реальном `EssentiaMirrorBlockEntity` после успешной транзакции снимаются фактические значения реальных BlockEntity (источник и получатель) **без изменения механики**; только тогда отправляются smoke-маркеры `MIRROR_REVERSE_UNIT_CONSERVED` и `MIRROR_REVERSE_FIRST_UNIT_12_11_0_1`. Для прямого дебета — `MIRROR_SOURCE_FIRST_UNIT_12_TO_11`.
- Тест клиента теперь **обязателен** к этим событиям: иначе прежние `/execute ... run say` были лишь выведены, но не проверены. Старые заверения о независимой NBT-проверке преувеличивали факт: команды NBT оставлены лишь как визуальная диагностика.
- **Следующее:** нужeн новый реальный Minecraft smoke для этого SHA; текущий M04.1/M04.2 остаётся 🟡/🔴 до настоящего успеха, без преждевременного отметки зелёным.

## Прогон 18.10 — повторный full NeoForge + Minecraft после новых инвариантов
- `01c215f` — Core logic + 8 проверок + авторитетные маркеры первой транзакции в `EssentiaMirrorBlockEntity` и обязательные клиентские assert; быстрый [CI #237 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/237).
- `6dd35de` — **одноразовая** активизация `run_compile=true`, `run_minecraft=true`, `THAUMCRAFT_MIRROR_SMOKE=1` в feature/alchemy. Проверки: [full NeoForge #240](https://circleci.com/gh/craftkot/tgaumcraft/240), [real Minecraft #241](https://circleci.com/gh/craftkot/tgaumcraft/241). **На момент записи оба PENDING**. Не объявлять их успешными без live commit status.
- `3170739` — возврат `.circleci/config.yml` к `run_compile=false`, `run_minecraft=false`, обычному alchemy smoke. Все эти изменения остались только в `feature/alchemy`; `main`, `feature/research`, `feature/infusion` не изменялись.
- Не угадывать причину [#220 FAILURE](https://circleci.com/gh/craftkot/tgaumcraft/220): нужна полная `client.log` / CircleCI job output, если #241 тоже не пройдёт. Важный следующий пункт — исследование реального лога и отрицательные случаи M04.2. Никаких merge в `main`.

## 18.10.2026 — отрицательные игровые проверки M04.2
- [#240](https://circleci.com/gh/craftkot/tgaumcraft/240) — **SUCCESS**, полная NeoForge-сборка предыдущего изменения. [#241](https://circleci.com/gh/craftkot/tgaumcraft/241) — **PENDING** при подготовке, она запущена до добавления новых отрицательных тестов.
- После живого подтверждения обратной 12→11/0→1 транзакции `tools/client_smoke.sh` выполняет в **реальном мире** четыре отрицательных прогона на тех же блоках: не тот аспект, полная банка 64/64, пустой источник, невзаимная связь. Данные мирного NBT проверяются через `/execute if data block ... run say`, обязательный ответ сервера в [CHAT]. Скриншоты 60–63. Ошибка проверки останавливает тест, а не порождает ложный PASS.
- К `LegacyEssentiaMirrorLogicTest` добавлено **шесть** отрицательных Core-проверок по тем же условиям. Игрового подтверждения новых случаев пока **НЕТ**.
- M04 остаётся 🟡, M04.2 требует отдельного реального Minecraft прогона на SHA с этими проверками. Ни одна чужая ветка не изменена.

- **Исправление Core #256 FAILURE:** в первом наборе отрицательных тестов ошибочно принимал 64 за ёмкость банки. По реальному `LegacyEssentiaJarLogic.CAPACITY` исходный Thaumcraft 6 имеет **250**. Исправлены: full jar fixture `Amount:250s`, live NBT ожидание `250s`, Java тест `new State(..., CAPACITY)`. Это ошибка тестовой фикстуры, не доказанная ошибка транспорта. Нужен повторный CI; приёмка M04 по-прежнему 🟡.

- После исправления capacity быстрый [CircleCI #259 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/259). Дополнительно в реальную smoke-трассу M04.2 добавлена граница `source=12 Aer, sink=249 Aer`: через живые серверные NBT утверждения необходимо увидеть `source=11` и `sink=250`, повторить проверку после ожидания и убедиться, что не было второго дебета. Этот сценарий пока **написан, но не проверен в игре**. 

## 18.10.2026 — получен полный CircleCI #241, исправлена подготовка мира
- Пользователь предоставил `build_241_step_103_container_0.txt`. **Серверная сборка была успешна (#240)**; настоящий клиент стартовал (`CLIENT_WINDOW=YES after 96 seconds`), сохранение мира подтвердило `REAL_MINECRAFT_WORLD_ALLOW_COMMANDS=ON`, Creative/Peaceful; `INTEGRATED_WORLD_START_LOG=YES`.
- **Точная остановка #241:** `MIRROR_SETUP_FAILED=CHUNK_NOT_LOADED label=SOURCE pos=248,150,248`. В хвосте игровых логов сервер подтвердил только `Marked chunk [17, 15] ... force loaded` (координаты второго зеркала), а для первого `[15,15]` подтверждения не было. Команды переноса НЕ выполнялись: **это непрошедшая fixture, не доказательство отказа зеркального механизма**.
- Исправление: `wait_for_mirror_chunk()` теперь на КАЖДОЙ попытке повторяет настоящую `/forceload add x z`, затем проверяет `/execute if loaded x y z run say ...` с реальным серверным `[CHAT]`-маркером, журналирует попытки и помогает классифицировать ошибки. Первый телепорт перенесён ПОСЛЕ подтверждения обоих чанков; то же для обратного сценария. Удалены одноразовые уязвимые `/forceload add`.
- **Состояние:** M04.1 🟡 до нового реального игрового прогона; M04.2 🔴 пока не прошли новые negative/249→250. Никаких изменений чужих веток или `main`.

### CI после исправления fixture #241
- Игровой rerun инициирован одноразовым коммитом `188e034`: CircleCI [#273 real-minecraft-client](https://circleci.com/gh/craftkot/tgaumcraft/273), на момент записи **PENDING**. Это действительно запускаемый клиент, а не имитационный Core PASS.
- `2eea560` немедленно вернул `run_minecraft.default=false` и стандартный `THAUMCRAFT_ALCHEMY_SMOKE=1`; другие feature-ветки и `main` не изменены.
- Следующий шаг: проверить #273. Если повторится `CHUNK_NOT_LOADED`, различить потерю GUI-команды и незавершённую загрузку по `MIRROR_CHUNK_ATTEMPT`, `Marked chunk [15,15]`, `TC_FIXTURE_CHUNK_READY_SOURCE`. Не переписывать механику до доказанной ошибки транспорта.

## 18.10.2026 — M04.3: транспорт по границам чанков
- CI [#273](https://circleci.com/gh/craftkot/tgaumcraft/273) — **FAILURE**. Подробный игровой лог этого прогона недоступен в GitHub status; причина **не установлена**, нельзя автоматически считать повторением #241. Требуется артефакт #273 до дальнейших изменений Minecraft fixture.
- Найдена конкретная потенциально опасная точка в `EssentiaTubeBlockEntity`: `neighbours()`, исходный финальный дебет `serverTick()` и взаимодействие `toggleSide()` вызывали `getBlockEntity` / `updateConnections` у соседей без проверки `hasChunkAt`. Теперь все эти ветви проверяют загрузку соседнего чанка, прежде чем его читать/изменять. **Нет форс-загрузки, нет синтетического источника**, если соседний чанк не загружен.
- Важное различие: это безопасная правка M04.3, а не доказанное исправление ошибки CI #273. Нужна NeoForge-компиляция новой версии, позднее игровой тест на границе чанков.

### Компиляция защиты трубы — проверка ветки
- `163509c` исправляет только `EssentiaTubeBlockEntity.java` (и собственный журнал): перед соседними `getBlockEntity` и `updateConnections` проверяется `hasChunkAt` на реальном локальном сервере.
- Одноразовый `036e611` активировал `run_compile=true`: [NeoForge #287](https://circleci.com/gh/craftkot/tgaumcraft/287), при фиксации **PENDING**. `e69ad0d` вернул `run_compile=false`; [verify #288](https://circleci.com/gh/craftkot/tgaumcraft/288) — SUCCESS.
- Ни M04.1, ни M04.2 не приняты в игровом мире. Для #273 нужен пользовательский `build_273_step_103_container_0.txt` или эквивалентный CircleCI artifact: сам GitHub status показывает только FAILURE, но не точную причину.

## 18.10.2026 — M04.4: NBT/re-link cache integrity
- Full NeoForge [#287 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/287) на прежнем `163509c`: защита труб по соседним чанкам компилируется. Это не доказательство самостоятельного игрового теста на границе чанка.
- Выявлен узкий реальный риск: `EssentiaMirrorBlockEntity.loadAdditional()` обновлял ссылку из NBT, но не сбрасывал `cachedSource/sourceScanTick`. При изменении адреса партнёра устаревшая найденная BlockEntity могла оставаться «живой» в этом тике. Теперь после NBT-load всегда сбрасываются кэш/таймер проверки, а быстрый путь `remoteSource` повторно требует, чтобы старый кандидат находился в той же ServerLevel и исходной области поиска **нынешнего** партнёра.
- Добавлен `LegacyEssentiaMirrorLogic.inPartnerSearchBox(dx,dy,dz)`, повторяет границы `nullFacing(range=8)`: X/Z `[-8,+8]`, Y `[-8,+7]`, кроме origin. Новые Core-проверки включают все шесть границ, асимметрию Y и исключение центра. **Геймплейная защита после NBT/re-link требует отдельного реального запуска**.
- Следующий шаг: Core CI + full NeoForge компиляция этого изменения. #273 FAILURE без пользовательского лога не трактовать как поломку mirror-transport. Только `feature/alchemy`, без merge.

- После первичных граничных проверок добавлено exhaustive Core-сравнение оптимизации `inPartnerSearchBox` с реально используемым `LegacyEssentiaSourceOrder.nullFacing(8)` во всех 19×18×19 позициях. Это защищает от ошибки смещения диапазона (-8..+7 по Y) и непреднамеренного исключения реальных BETA26 источников. Minecraft-тест этим не заменяется.

### Подтверждения CI для M04.4 и остаток
- [#298](https://circleci.com/gh/craftkot/tgaumcraft/298) — **SUCCESS** на `e056bb7` (Core; reset cache + геометрия).
- [#302](https://circleci.com/gh/craftkot/tgaumcraft/302) — **SUCCESS** полная NeoForge-компиляция на `5396678` (тот же код M04.4); `27aa060` возвращает `run_compile=false`.
- [#311](https://circleci.com/gh/craftkot/tgaumcraft/311) — **SUCCESS** Core на `ccff459`; exhaustively сверены 19×18×19 координат с `LegacyEssentiaSourceOrder.nullFacing(8)`.
- **M04.4 остаётся незакрытым:** игровая reload/relink/chunk-unload проба ещё не пройдена. **M04.1/M04.2** также ожидают настоящий успешный клиент. Не путать результат compile и клиентского smoke.
- **Следующее точное действие:** разобрать полный log неудавшегося [client #273](https://circleci.com/gh/craftkot/tgaumcraft/273) (пользовательский `build_273_step_103_container_0.txt`), не угадывать причину, починить fixture либо механику по факту и выполнить real Minecraft тест на `feature/alchemy`. Чужие ветки и `main` не трогать.

## 18.10.2026 — M04.3: банка не читает отсутствующий соседний чанк
- Полная NeoForge [#302](https://circleci.com/gh/craftkot/tgaumcraft/302) — SUCCESS для исправленного `EssentiaMirrorBlockEntity` и проверок кэша M04.4; exhaustive Core [#311](https://circleci.com/gh/craftkot/tgaumcraft/311) — SUCCESS.
- Выявлена смежная дыра в уже существующем `EssentiaJarBlockEntity.serverTick`: каждые 5 серверных тиков банка без `hasChunkAt` читала `level.getBlockEntity(pos.above())` для всасывания, в отличие от уже исправленной трубы. Теперь перед `getBlockEntity` проверяет `level.hasChunkAt(sourcePos)` и не пытается загружать соседний чанк. Никаких изменений состава эссенции или правил давлений, клиентская проверка ещё нужна.
- Нужно повторить полный NeoForge compile и сопоставить результат. Это работа только направления алхимии. Не делать merge.

### M04.2 — реальный отрицательный сценарий недостаточного всасывания
- Добавлена отдельная проверка **только в mirror client smoke**: после пустого источника удалённая банка без фильтра имеет всасывание 32, локальный источник с Aer-этикеткой — 64. По оригинальному `mayRelayCredit` нельзя отнимать источник, если `remoteSuction<=sourceSuction`. На реальных BlockEntity через 10 сек тест требует сохранения 12 Aer в источнике и 0 Aer в удалённой банке; скрин `62a-reverse-reject-remote-lower-suction`.
- После этого источник опустошается, удалённая банка снова получает метку `aer`, и только потом выполняется сценарий разорванной связи — избегаем случайной законной перекачки в процессе подготовки.
- Добавлен Core-тест против давления 64→32 на константах оригинальной банки. Это **написанный сценарий**, пока не подтверждён реальным клиентом (предыдущий Minecraft #273 FAILURE, нужен его log). Текущий статус M04.2 — 🔴 ожидает реальные игровые PASS.

### Результаты подхода — Core и сборка
- `473e8b0` — defensive `hasChunkAt(pos.above())` для 5-тикового всасывания банки. Важно: блок сверху имеет те же X/Z chunk coordinates, поэтому это **защитная проверка**, а не доказательство реального cross-chunk бага или исправление #273. [Core #328 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/328).
- `81ac6c6` — полная [NeoForge #333 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/333); `69ca035` вернул `run_compile.default=false` до любых новых коммитов.
- `00b7fad` — самостоятельный smoke-сценарий отказа переноса при давлении source=64 / sink=32, плюс Core-тест. [Core #343 SUCCESS](https://circleci.com/gh/craftkot/tgaumcraft/343). Игрового PASS пока **нет**, он требует устранить фактическую причину [#273 FAILURE](https://circleci.com/gh/craftkot/tgaumcraft/273) по подробному логу.
- M04.1/M04.2/M04.4 остаются открытыми. `main` и соседние ветки не изменены, merge не выполнялся. Следующий шаг — получить и разобрать `build_273_step_103_container_0.txt`, затем перезапустить mirror smoke только после прицельного исправления.

## 18.10.2026 — M04.4: исключён reuse скана другого партнёра
- Исправлен дополнительный риск в `EssentiaMirrorBlockEntity.remoteSource`: прежний однатиковый кэш проверял, что исходный источник **входит в область текущего партнёра**, но две области поисков разных зеркал могут пересекаться. Поэтому старый результат нельзя использовать для нового партнёра даже при проверенном диапазоне. Теперь кэш привязан к паре `(dimension, x,y,z)` **именно того партнёра, для которого проводился скан**, и тиковому номеру. При смене любого из этих значений выполняется настоящий перескан, включая ранее закэшированный результат `null`.
- Добавлена чистая функция `LegacyEssentiaMirrorLogic.sameSourceScan` и 7 Core-проверок: та же точка, то же значение Endpoint, соседнее зеркало, другая размерность, следующий тик и null endpoint. Одновременно в четырёх местах явного сброса source cache очищается partner key.
- Это защитная доработка M04.4 без обещаний об успешном Minecraft сценарии. Нужно Core CI, full NeoForge compile и отдельно игровой restart/relink smoke. `main` не изменять.

### Точный handoff M04.4 — скан кэша источника
- `4cb6ddf`: атомарная правка `LegacyEssentiaMirrorLogic.sameSourceScan` + 7 Core-тестов и `EssentiaMirrorBlockEntity.sourceScanPartner`. Кэш валиден только при равенстве полного адреса текущего партнёра (dimension+XYZ) и игрового тика; отклоняется даже кэш от соседнего зеркала с перекрывающейся областью поиска. Сброс key во всех четырёх путях сброса кэша.
- [#347](https://circleci.com/gh/craftkot/tgaumcraft/347): **SUCCESS** (Core). Одноразовый `d166e39` включил `run_compile=true`, запустив [NeoForge #350](https://circleci.com/gh/craftkot/tgaumcraft/350): **SUCCESS** на момент записи. `1e020b6` вернул `run_compile.default=false`.
- **Не закрывать M04:** полная client/relink-game проверка остаётся незакрытой. Механика M04.1 не имеет свежего реального PASS после [#273 FAILURE](https://circleci.com/gh/craftkot/tgaumcraft/273), причина отказа неизвестна без логов. Дальше — разобрать `build_273_step_103_container_0.txt` по факту и восстановить end-to-end проверку, затем продвигаться к M04.5. Ни чужих веток, ни merge.

## 07.12.2026 — isolated integration candidate
- Integration base 9d4361e; gameplay changes selected from #8/#57; overflow-safe conservation check and native runner from #56; positive in-world client fixture from #48. Original candidate branches are unchanged. The divergent #8 client script is intentionally not substituted for the previously successful #48 fixture.
- Added native live BlockEntity tests: 249→250, full jar refusal, wrong label, brace and mixed-aspect refusal. Tests exercise actual placed jar/tube and real server ticker; not a world restart or multiplayer proof. All CI evidence for this combined candidate is pending. No merge or score increase.
