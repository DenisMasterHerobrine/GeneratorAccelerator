# Группы проверок GPU DFC

Запускать из корня репозитория в PowerShell. `Test-Gpu.ps1` устанавливает `CI=true`, сохраняет stdout/stderr, независимые JUnit XML, сводку и измерения в `build/migration/runs/<дата>-<группа>/`. По умолчанию весь запуск ограничен **55 минутами**, включая Gradle и bootstrap. При превышении runner завершает дерево отдельного Gradle-процесса с test workers и сообщает ошибку; частичный результат не считается успехом. Отдельные Gradle Test tasks ограничены 30/45 минутами, JUnit cases — своим timeout. Для тестов нет параллельных forks; GPU tasks упорядочены, runner запрещает второй одновременный запуск в этом workspace.

## Группы

| Runner `-Group` | Gradle task `:fabric:…` | Содержимое |
|---|---|---|
| `Cpu` | `testCpu` | Остальная CPU-корректность, без GPU migration package и opt-in Bench |
| `Compiler` | `testGpuCompiler` | Планировщик, lowering, IR interpreter, ABI, Governor/PickerShape, проверка выбора сценариев; GPU не нужен |
| `Device` | `testGpuDevice` | Native DFC kernels, атомики, private/local, CPU/manual parity, старый GpuProbe, rollback и владение buffers |
| `Surface` | `testGpuSurface` | Surface arithmetic/lowering, palette resize/CAS и native complete surface |
| `Worldgen` | `testGpuWorldgen` | Production chunks, certified/recheck/bounds, biome compatibility и новая матрица сценариев |
| `Lifecycle` | `testGpuLifecycle` | Повторное закрытие world/device и освобождение VRAM |
| `All` | `testGpuAll` | Compiler + Device + Surface + Worldgen + Lifecycle + packaging Fabric/NeoForge; CPU и performance запускаются отдельно |
| `Perf` | `testGpuPerf` | Сравнение throughput manual/Java, kernel durations, CPU apply, recheck counts |
| `BuildPerf` | `testGpuBuildPerf` | Подготовка с binary cache и serial source compilation; по умолчанию vanilla/surface × fp64/auto |

Обычный `:fabric:test` сохраняет общий набор correctness tests, но исключает тег `gpu-performance`. `GpuRuntimeTest.exactAndFast` больше не запускает throughput и не отключает точность по старому флагу `ga2.gpu.skipExact`. Старые opt-in `*Bench` не входят в новые группы; длительные исторические эксперименты запускаются только явно. JMH helpers имеют собственные короткие задачи, перечисленные ниже.

`verifyGpuTestGroups` проверяет, что каждый top-level `*Test` class назначен хотя бы одной группе, и включён в `testGpuAll`. Это защищает от случайного пропуска нового host/runtime/native test при расширении набора.

Проверено на RTX 5070 / Windows / Java 21: Compiler **23 с, 141/141 passed**; All **2 мин 48 с, 280 passed + 1 opt-in skip**, обе packaging smoke; Cpu **4 мин 50 с, 257 passed + 9 opt-in skips**; Perf 32×32 — **1 мин 42–45 с, 12/12**; BuildPerf — **1 мин 8 с, 4/4**. Это измеренное время текущих fixtures с прогретыми build caches, а не обещание времени для любого datapack; общий budget runner сохраняется при более тяжёлых входах.

```powershell
.\scripts\Test-Gpu.ps1 -Group Compiler
.\scripts\Test-Gpu.ps1 -Group All
.\scripts\Test-Gpu.ps1 -Group Cpu
```

## Каждый сценарий отдельно

Один и тот же fixture используется в correctness и throughput. Каждый случай проверяет `manual` и `javatogpu`; correctness сравнивает пять полных чанков на backend с CPU, включая отрицательные координаты, region boundary и дальний origin. Surface дополнительно сравнивает outputs двух backend: palettes/counts/bits/storage/marks/heights, без CPU fallback.

| `-Scenario` | Что должно действительно активироваться |
|---|---|
| `vanilla` | Shared corners, aquifers/veins и climate/biomes |
| `perChunk` | Interpolated beardifier, синтетические структуры, block-column hoist и per-chunk corners |
| `liquids` | Синтетические liquid-region tables; CPU использует те же формы |
| `extern` | Lithostitched Cellular в final density, с live sampler preflight |
| `empty` | Y-gradient interpolator, без flat/hoist roots; queue marker events |
| `surface` | Полный noise/biomes → biome window → sunpack/sbuild/spack/sheights |

`-Precision fp64|auto|all`, `-Scenario all` запускают выбранную матрицу. Для `Worldgen -Scenario …` runner автоматически ограничивает JUnit фильтром `GpuBackendComparisonTest`, поэтому остальные production tests не запускаются. Без `-Scenario` работает вся Worldgen-группа.

```powershell
.\scripts\Test-Gpu.ps1 -Group Worldgen -Scenario perChunk -Precision auto
.\scripts\Test-Gpu.ps1 -Group Perf -Scenario vanilla -Precision fp64
.\scripts\Test-Gpu.ps1 -Group BuildPerf -Scenario surface -Precision auto
```

Проверки остальных специальных политик уже существуют и доступны по методам:

```powershell
$env:CI='true'
.\gradlew.bat :fabric:testGpuWorldgen --tests '*GpuRuntimeTest.javaToGpuPointPolicies*' --no-configuration-cache
.\gradlew.bat :fabric:testGpuWorldgen --tests '*GpuRuntimeTest.biomeRegions*' --no-configuration-cache
.\gradlew.bat :fabric:testGpuDevice --tests '*JavaToGpuDeviceTest.certifiedCornerStage*' --no-configuration-cache
.\gradlew.bat :fabric:testGpuDevice --tests '*JavaToGpuDeviceTest.packingStages*' --no-configuration-cache
```

`--tests` поддерживается у каждой Test task. `ga2.gpu=true` группы выставляют сами; недоступный GPU даёт ошибку явно выбранной native группы. Compiler/Cpu выставляют `ga2.gpu=false`.

## Методика измерений

По умолчанию Perf: seed 1234567, квадрат **32×32=1024 чанка**, пять warmup + пять measured rounds на backend. AB/BA порядок чередуется; координаты у backend одинаковые, между раундами новые, чтобы region cache не подменял вычисление. До измерений выполняются CPU checks. Проверяется наличие всех noise/biome results. Для surface по каждому чанку сравнивается маска CPU fallback и требуется непустая GPU-работа; выполнение CPU fallback за пределами этого benchmark. Начальная подготовка не входит в throughput. В JSON сохраняются сырые времена, размеры, порядок, device, precision, seed, stages, recheck counts и surface fallback masks. Настройки очередей остаются production defaults; profiler включён у обоих backend.

```powershell
# Малая пачка для быстрой диагностики; её wall time сильнее зависит от host scheduling.
.\scripts\Test-Gpu.ps1 -Group Perf -Scenario extern -Side 12 -Rounds 5
# Больше измерений при том же общем лимите времени.
.\scripts\Test-Gpu.ps1 -Group Perf -Scenario vanilla -Rounds 10 -BudgetMinutes 10
```

Для повторного запуска с обратным первым backend:

```powershell
$env:JAVA_TOOL_OPTIONS='-Dga2.compare.orderOffset=1'
.\scripts\Test-Gpu.ps1 -Group Perf
Remove-Item Env:JAVA_TOOL_OPTIONS
```

BuildPerf: один primer каждого backend, пять подготовок с готовыми бинарниками (проверяется отсутствие source builds), затем одна подготовка с отключённым GA2 binary cache и новым source nonce. В этой группе manual worker processes отключены, чтобы отдельно измерить суммарную работу драйвера; source serial не равен production parallel cold start. Внутренние кэши драйвера и ОС не очищаются. `ga2.compare.buildRounds=3..10`, `ga2.compare.sourceRounds=1..3` позволяют увеличить выборку. CL dumps создаются только в primer, вне измеряемых подготовок. Observer учитывает число source/binary programs и объём read-only uploads; в throughput reflection observer отсутствует.

Медианы/диапазоны и per-stage разницы собираются без дополнительных зависимостей, Python 3.10+:

```powershell
python scripts/summarize_gpu_comparison.py build/migration/runs/<run>/measurements --output build/migration/my-comparison
python -m unittest discover -s scripts -p test_gpu_comparison_summary.py
```

Можно передать несколько каталогов с одинаковыми размерами пачек для объединения повторов. Положительная Δ означает большее время Java, а не снижение throughput в тех же процентах. Суммы event durations перекрываются между очередями и не складываются в wall time. Surface wall включает CPU apply/window и конечную GPU surface с учётом совпадающих fallback masks; остальные сценарии записывают CPU apply отдельно. Результаты не являются полным server tick/real-modpack benchmark.

## JVM microbenchmarks

Отдельные задачи: `:fabric:jmhAbi`, `jmhNoise`, `jmhBeard`, `jmhPack`, `jmhBlock`, `jmhCertified`, `jmhClimate`, `jmhSurface`, `jmhExtern`. Каждая запускает одно семейство существующих JMH benchmarks с GC profiler и fail-on-error, сохраняет JSON в `build/migration/microbench/`, имеет лимит 20 минут. Исходные JMH warmup/measurement/fork настройки сохранены. Эти измерения JVM helpers не заменяют GPU throughput.
