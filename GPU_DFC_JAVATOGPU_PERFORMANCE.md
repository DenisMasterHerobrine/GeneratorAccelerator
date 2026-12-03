# Manual и JavaToGpu: измерения и причины различий

Дата: 20 ноября 2026. Среда: Windows, Java 21, NVIDIA GeForce RTX 5070, OpenCL 3.0 CUDA, driver 595.97. Код в рабочей ветке `feat/java-to-gpu`, включая текущие незакоммиченные изменения миграции. Набор измеряет production pipeline GA2; JVM JMH helpers учитываются отдельно.

## Методика

Шесть одинаковых fixtures × fp64/auto. Два backend используют один CPU world/seed 1234567, одинаковые origin/структуры/liquid tables. Проверки CPU-результатов выполняются до измерений. Порядок AB/BA чередуется, новые координаты на каждом раунде исключают ответ готового region cache. Основной размер — 32×32=1024 чанка, пять warmup и пять measured rounds на backend; повтор — с обратным первым backend. Отдельные samples, stages, CPU apply, recheck counts и surface fallback masks сохранены в JSON. Настройки очередей production defaults; profiling включён у обоих backend.

Для noise-сценариев wall — от запросов до готовых noise/biome результатов, CPU apply отдельно. `surface` включает noise/biomes, CPU apply, biome window и GPU surface. Запуск CPU surface для fallback-чанков в это время не входит: маски fallback старого и нового пути проверяются по каждому чанку. Kernel durations могут перекрываться между очередями и не равны wall time.

Числа итогового сравнения и все ranges находятся в `build/migration/comparison-final-summary.md` / `.json`. Положительная Δ означает большее время JavaToGpu, а не ровно такой же процент падения chunks/s.

## Выполнение: результаты двух больших серий

Медианы объединённых десяти измерений на backend, мкс/чанк. Первая цифра — manual, вторая — JavaToGpu.

| Сценарий | FP64 manual → Java | Δ времени FP64 | auto manual → Java | Δ времени auto |
|---|---:|---:|---:|---:|
| Обычный мир | 201,3 → 232,0 | +15,3% | 98,1 → 101,9 | +3,9% |
| Per-chunk + структуры | 524,1 → 557,6 | +6,4% | 427,8 → 426,5 | −0,3% |
| Liquid regions | 203,4 → 235,3 | +15,7% | 98,3 → 100,7 | +2,5% |
| Cellular extern | 278,5 → 311,6 | +11,9% | 153,9 → 157,3 | +2,2% |
| Пустые producers | 48,8 → 48,4 | −0,8% | 48,6 → 46,9 | −3,4% |
| Surface pipeline | 488,7 → 557,2 | +14,0% | 215,6 → 235,1 | +9,1% |

FP64-регрессия на вычислительных сценариях устойчива: каждая пара vanilla/extern/liquids/perChunk/surface в итоговых сериях дала более долгое время Java. Например, у vanilla FP64 paired Δ лежит от **+4,0% до +20,2%**, у extern — **+9,3…+16,5%**. Небольшие различия auto и empty менее устойчивы: у vanilla auto диапазон пар **−2,5…+23,1%**, у surface auto **−14,4…+33,1%**. Поэтому −3,4% empty нельзя объявлять доказанным ускорением, а небольшую auto-разницу — гарантированной регрессией. Surface auto имеет заметную медиану, но гораздо больший разброс.

## Подготовка: измеренный разрыв

Один primer, пять повторов с уже готовыми бинарниками. Во всех warm samples проверено ноль source builds. Source serial — отдельное наблюдение с отключённым GA2 binary cache и уникальным source nonce; manual worker processes отключены для измерения суммарной работы драйвера. Это не полностью холодный production parallel start: кэши ОС и внутренние кэши драйвера не очищались, source serial имеет одну выборку на backend/случай.

| Сценарий | Binary warm manual / Java, мс | Source serial manual / Java, мс | Число programs manual / Java | Read-only uploads manual / Java, байт |
|---|---:|---:|---:|---:|
| vanilla/fp64 | 11,7 / 1077,7 | 1026,4 / 4032,3 | 3 / 8 | 1 235 932 / 1 760 456 |
| vanilla/auto | 11,7 / 1128,8 | 1426,4 / 4703,8 | 4 / 11 | 1 235 932 / 1 987 576 |
| surface/fp64 | 12,0 / 1045,1 | 1424,9 / 6308,0 | 4 / 9 | 1 276 368 / 1 798 934 |
| surface/auto | 16,0 / 1222,1 | 2145,3 / 7058,6 | 5 / 12 | 1 276 368 / 2 026 054 |

В vanilla/auto driver binary loading занимает лишь **4,7 / 19,3 мс**, а вся подготовка **11,7 / 1128,8 мс**. Значит основная часть warm-разрыва возникает до/вокруг загрузки, не в native binary build. `JavaToGpuCompiler.compile` каждый раз выполняет ASM frontend, optimizer и emission каждой stage; GA2 binary cache сохраняет результат драйвера, но не отменяет этот Java-проход. Больше отдельных программ и повторная упаковка/загрузка таблиц добавляют работу.

В vanilla/fp64 driver получил суммарно **186 643 / 1 111 001 символов** исходника в **3 / 8** программах. Это прямое измерение observer, учитывающее manual parts, а не сравнение одного CL-файла с суммой Java artifacts. Повторение library/helper code между программами объясняет часть увеличения source-build cost. Сам observer включён только в preparation-группе, поэтому reflection не влияет на throughput.

Отдельный `jmhAbi` подтвердил работоспособность новой короткой JMH-группы: direct ClApi helper **1,335 ± 0,023 нс**, prepared ABI **1,896 ± 0,048 нс**, по пять measurement samples, GC profiler. На этом mock-входе prepared медленнее примерно на **42% (+0,561 нс/операцию)**; значимых аллокаций нет, около 10⁻⁵ B/op. Это CPU dispatch microbenchmark без реального драйвера; он не объясняет десятки мкс kernel time на чанк. Лог `comparison-final-targeted.log`, JSON `microbench/abi.json`; вместе с ним повторно прошёл production `exactAndFast` после удаления смешанного throughput helper.

## Где искать GPU-регрессии

Stage timings локализуют потери, но сами по себе не доказывают причину на уровне GPU assembly. В итоговой выборке основная разница vanilla FP64 лежит в `corner`: **103,0 → 122,6 мкс/чанк**, затем `block`: **67,8 → 74,4**, APOINT `surface` walk: **2,2 → 7,3**. У perChunk/auto особенно дороже `terrain`: **0,06 → 22,58 мкс/чанк**, несмотря на почти одинаковый общий wall; у Java в этом случае часть других стадий быстрее/перекрывается. Конечный surface build сам по себе тоже медленнее: примерно **13,5 → 17,5 мкс/чанк** в surface/auto.

Наиболее вероятные объяснения, проверяемые отдельными изменениями:

1. **Гранулярность generated helpers и inline policy.** `GpuJavaEmitter.deviceMethod` ставит `InlinePolicy.NEVER` всем выпускаемым graph helpers; Java-методы передают несколько массивов, их LENGTH и private state. Ручной код чаще оставляет простые выражения внутри более крупного helper с `Ctx*`. Более частые вызовы и широкий контекст могут увеличивать register/private-memory pressure и мешать межпроцедурной оптимизации. Сам manual тоже использует noinline для ряда тяжёлых функций; сравнение требует менять политику выборочно, с bit parity tests. Occupancy/register spills здесь не измерялись.
2. **Сброс memo в APOINT.** `APointKernel.reset` проходит весь `MEMOS` и проверяет `KEEP[i]`; manual `reset_APOINT_Y` в этом vanilla source сбрасывает конкретный известный флаг напрямую. Если драйвер не устранил общий цикл/ветвления, вертикальный walk платит эту стоимость на каждой Y-ступени. Это согласуется с замедлением preliminary surface walk.
3. **Специализация геометрии.** Manual `k_terrain` встраивает `terrainInts`, `cellsPerChunk`, `minGridY`, `height` и surface policy в исходник. В `TerrainKernel.terrain` часть этих значений остаётся скалярными kernel arguments: деления/остатки и ветки труднее свернуть. Это конкретный кандидат для наблюдаемой дорогой metadata stage. Аналогично стоит проверить специализацию heights/predicates.
4. **Подготовка и таблицы.** Для времени запуска мира приоритетнее кэш immutable compiler artifacts и повторное использование общей library/table preparation: warm driver time уже мал по сравнению со всем Java prepare. Совместное владение buffers потребует сохранить rollback и независимое закрытие stages.

Эти причины не исправлялись ради получения сравнения. Production arithmetic, tolerances и default backend в этом изменении не оптимизировались и не переключались.

## Покрытие и воспроизведение

Команды отдельных сценариев, групп, budgets и JMH — в `GPU_TESTING.md`. Новые `GpuBackendComparisonTest`, `GpuBackendPerformanceTest`, `GpuBackendBuildPerformanceTest` используют один fixture factory. Селекция проверена CPU-тестом; Python summary имеет offline tests направления процентов, единиц, парности раундов и stage aliases и отклоняет смешение разных размеров/устройств/очередей и частичные результаты неуспешных runner runs.

Первичные логи:

- `comparison-correctness-2.log`: 12/12 новых случаев, обе точности и оба backend, CPU и surface parity;
- `comparison-throughput.log` и `runs/20261120-000747-657-perf/`: две первоначальные серии с 12×12 чанками; сохранены для проверки чувствительности, не смешиваются с основными 32×32;
- `comparison-preparation.log`, `comparison-preparation-data/`: четыре preparation scenarios, пять warm и один source serial sample каждого backend;
- `runs/20261120-000906-655-all/`: 270 групповых JUnit cases, 0 skipped/failures/errors, обе packaging smoke; 2 мин 47 с. В число входят повторно запущенные surface interpreter tests из Compiler/Surface;
- `runs/20261120-001213-685-perf/`: неуспешное расширение до 32×32 — исходная ошибочная предпосылка benchmark «surface никогда не fallback»; частичные timings не входят в итоговую выборку;
- `runs/20261120-001544-035-perf/`: 12/12 при 32×32, 1 мин 42 с; fallback masks совпали, 0–105 fallback surface chunks на 1024 в measured rounds. Для этих чанков CPU surface work не измерялся.
- `runs/20261120-001756-615-perf/`: повтор 12/12 при 32×32 с `orderOffset=1`, 1 мин 45 с; итоговая выборка объединяет только эти две успешные большие серии, по десять paired rounds на сценарий/точность.
- `runs/20261120-002055-375-cpu/`: CPU-группа, **257 passed, 9 skipped, 0 failures/errors**, 266 cases; 4 мин 50 с;
- `runs/20261120-002754-134-compiler/`: окончательный Compiler с Governor/PickerShape — **141/141 passed**, около 23 с;
- `runs/20261120-002848-523-all/`: окончательный состав GPU-групп со старым GpuProbe — **280 passed, 1 skipped, 0 failures/errors**, 281 cases, обе platform packaging smoke; **2 мин 48 с**. Skip — отдельный opt-in structures probe;
- `comparison-group-coverage.log`: назначены все **127 top-level `*Test` classes**; `comparison-final-targeted.log`: production exactness и два JMH ABI benchmarks; три Python summary tests проходят.

Малые empty-сценарии и часть auto-сценариев чувствительны к host scheduling, overlap и частоте GPU; процент из одного короткого раунда не следует считать устойчивой регрессией. Результаты относятся к этой карте/драйверу и данным fixtures; реальный modpack throughput и полный server pipeline могут отличаться.
