# Миграция GPU DFC на JavaToGpu: текущий результат

Дата: 20 ноября 2026.

JavaToGpu v0.3.0 подключён к существующему OpenCL-рантайму GA2. Экспериментальный backend исполняет production flat-cache fill, corner-column/block-column hoist, общие и per-chunk FP64 corners через Java-байткод. Перенесены полные FP64 block decisions и разреженный FP64 пересчёт блоков certified-пути: block/vein interpolation, aquifer pressure, ore RNG, liquid regions и enhanced override masks. В certified-пути перенесены shared/per-chunk FP32 corners, BLOCK/VEIN с running error bounds, решения block32 и весь FP64 recheck: reset, CAS-регистрация ячеек/углов и sparse corner/block rechecks. Перенесены упаковка секций, обе worldgen heightmaps, свёртки aquifer metadata и terrain-снимки для CPU surface/carvers. Перенесён APOINT: preliminary surface walks и aquifer status production с bounded positional RNG и проверкой конфликтов CACHE_2D. Climate/biome вычисляет параметры, обходит деревья и выдаёт tie/target/handed результаты через JavaToGpu. GPU surface (`sunpack/sbuild/spack/sheights`) также перенесён; ручной backend сохраняется для сравнений и отката.

Перенесены поддерживаемые extern samplers: FastNoiseLite Cellular и Lithostitched Cellular без condition, включая вызовы в обычных и certified графах. Проверка каждого live CPU sampler на 2048 точках при подготовке мира также выполняется программой JavaToGpu.

Включение: `-Dgeneratoraccelerator2.gpu.codegen=javatogpu`. По умолчанию остаётся `manual`. Java backend получает весь CL для DFC и surface через JavaToGpu: он не создаёт `ClEmitter`, ручные программы, kernels и старые буферы `perm/oi/od/of`. Строка статуса перечисляет активные JavaToGpu-стадии и время их подготовки. Неподдержанный certified-граф сначала переводится на Java FP64; если и тот не поддержан, действует существующий CPU fallback GA2. Роутеры без interpolated roots по-прежнему отклоняются при подготовке.

## Что перенесено

| Часть | Результат |
|---|---|
| Инфраструктура | JitPack `api`, `frontend-asm`, `ir-optimizer`, `codegen-opencl`, версия `v0.3.0`; JavaToGpu runtime не нужен |
| Компиляция | `JavaToGpuCompiler`: AsmJit → Optimizer с оставшимся общим бюджетом → ClProgram; исходный moduleId, фактический opt и RELEASE ABI |
| Свой рантайм | `JavaToGpuProgram`, `KernelBindings`, существующий ProgramCache, ClApi/LwjglCl, контекст и очереди GA2 |
| Проверки устройства | FP64, атомики, exact divide/sqrt, local/constant memory, work-group и размер аргументов до driver build |
| Production arithmetic self-test | Java `ArithmeticKernel` вместо ручной CL-строки |
| DFC DAG | Арифметика и lazy MIN/MAX/MUL, range/mapped/clamp/Y-gradient, все NormalNoise coordinate forms, Weird rarity, BlendedNoise, nested/multipoint float splines |
| Lifted expressions | Все INode, JVM int overflow/shift/casts, Select/SelectInt с NaN-aware comparisons, разрешённые Math/Mth calls и `$op` |
| Планирование графа | `GpuGraphPlanner`: порядок interpolated roots и identity maps, flat planes, maximal corner/block hoisting, per-chunk policies, `CACHE_2D` WALK/FLOODED и climate columns до генерации исходника |
| `flat` | Quart X/Z, Y=0, NoiseChunk folding policy; прежний plane-major ABI `root*nqx*nqz+g` |
| `hoist` | Читает уже заполненные flat-плоскости; пишет `output[column*rootCount+root]` на density-corner X/Z, Y=0 |
| `bhoist` | Та же семантика flat reads и interleaved output, с отдельным sample на каждый block X/Z, Y=0 |
| `corner` | Общие FP64 corners: flat/hoist reads, Y от minY с cellHeight; прежние root-major output planes |
| `corner_pc` | Независимые FP64 planes `[listed chunk][root][local column][Y]`, каждая со своим vanilla/enhanced beardifier; сохраняются hoist/flat reads |
| `corner32` / `corner32_pc` | Binary32 values и running error bounds: float-float lattice, NormalNoise/BlendedNoise со smear/wrap flags, arithmetic/range hulls, nested spline slope bounds, lifted expressions, producer reads и свой beardifier; прежние layouts и negative uncertainty masks |
| `block32` | Certified BLOCK/VEIN с раздельными memo/interpolation contexts, convex corner error propagation и прежним rounding sum; aquifer/ore threshold margins, lazy barrier, liquid regions, reached-beard override, canonical ids, diagnostic triples и bounded CAS cell list |
| `zero` / `recheck_mark` | Обнуление логических рабочих диапазонов, CAS для уникальных углов и atomicAdd для счётчика; обработка превышенной ёмкости cell list |
| `recheck_corners` | Один work-item на выбранный угол/root; прежние chunk/root/column/Y позиции cval, невыбранные элементы не меняются; flat/hoist reads и свой beardifier |
| `block` | Полные FP64 block decisions: отдельные BLOCK/VEIN graph helpers, shared/per-chunk interpolation, aquifer nearest cells/pressure/lazy barrier, ore RNG, liquid regions, enhanced masks и canonical ids |
| `recheck_blocks` | Те же FP64 decisions только для первых min(counts[0],capacity) выбранных cells; прежний порядок blocks внутри cell, cval per listed chunk и сохранение остальных decided bytes |
| `pack` | Группа 256 на секцию, 4292 байта local-памяти, histogram/atomic minimum first-write rank, vanilla palette order, 4-bit storage и fluid marks |
| `heights` | WORLD_SURFACE_WG/OCEAN_FLOOR_WG по predicates states; отрицательные Y и Integer.MIN_VALUE для отсутствующей вершины |
| `surface` / `surface_in` / `status` | SinglePointContext: flat reads внутри 5×5 quart диапазона, child снаружи, прозрачные interpolated/cell markers, WALK persistence/equal wrappers, FLOODED capture/conflicts, bounded RNG и прежний порядок fluid decisions |
| `climate` / `biome` | Шесть параметров с выборкой по колонке или по quart, vanilla float quantization, точный long R-tree walk, region-zero fallback, bounded tie records, packed targets и два handed ответа на дерево |
| `levels` / `c2flags` | Максимальный fluid level и побитовое OR конфликтов floodedness CACHE_2D по aquifer cells каждого region chunk |
| `terrain` | Aquifer levels/packed offsets/lava bit, 25 preliminary surface levels из общего или per-chunk view, флаг aquifer после последнего блока fill; прежний формат CPU consumers |
| `sunpack` / `sbuild` / `spack` / `sheights` | Java device-library, сгенерированные ASM rule/condition methods, lazy biome/noise caches, unsigned 16-bit ids, exact palette replay/parallel resize и CPU fallback flags |
| Extern samplers | FNL Cellular: все transform/distance/return modes; Lithostitched Cellular: 2D/3D без condition, legacy RNG, float distance/combine semantics; JavaToGpu preflight против live CPU object |
| Ресурсы | `JavaToGpuGraphProgram` владеет тремя read-only таблицами и native program/kernels; wrappers используют заимствованные region/structure buffers и очереди; reset/mark делят одну программу с двумя kernels |

`GpuGraphPlanner` строит immutable layouts, identity maps flat/interpolator/hoist, ordered corner/block-hoist roots, point roots и шаги density cells независимо от генераторов. `ClEmitter.plan()` применяет готовый план к совместимым полям legacy backend до `source()`. В production этот же объект передаётся в `GpuBlockPlan`/`GpuPointPlan`/`GpuClimatePlan` и JavaToGpu stages. `CACHE_2D` policy перенесена в нейтральный `GpuGraphPlan.Cache2d`; layout больше не требует типов ручного эмиттера. Options копируют picker intervals/canonical ids, получатели не могут изменить исходные таблицы.

`GpuWorldgen.gen` теперь хранит `GpuGraphPlanner.Plan`. Java ветка напрямую строит этот план и выполняет `GpuCertifiedEmitter.validate` до создания native stages; проверка использует действительный Java lowering corner/BLOCK/VEIN. Неподдержанный вход оставляет тот же план и переключает stages на Java FP64. Для folded add/multiply нечисловые и бесконечные аргументы отклоняются так же, как отдельные константы. При пустых flat/hoist producers ставится событие очереди через `ClApi.barrier`, без сборки пустых kernels. `sourceChars=0` и `hasManualResources=false` проверяются production-тестами Java backend.

Ручной `ClEmitter` вызывается только при `codegen=manual`; этот backend остаётся сравнительным oracle и вариантом отката. Флаг `generatoraccelerator2.gpu.dumpSource=<dir>` сохраняет фактические JavaToGpu artifacts в `javatogpu-<moduleId>-opt<level>.cl`. Общие primitive tables пока подготавливаются и загружаются отдельно для каждой графовой программы; возможное совместное владение требует отдельного изменения и измерений.

`GpuNoiseTables` пакует только примитивные данные: expanded 512-byte permutations, NormalNoise octave records, BlendedNoise headers/banks. Spline locations/derivatives и extern records используют общую float-таблицу. `GpuExternTables` сохраняет signed int parameters через raw float bits и дедуплицирует FNL vectors по identity; в certified BLOCK/VEIN учитываются noise prefix и смещения обеих частей. ABI и число таблиц графа не меняются. Prepared stages не удерживают Minecraft noise objects, ASM trees или compiler IR.

`ExternKernel` сохраняет wrapping hashes, float rounding order, legacy 48-bit RNG и bounded rejection. В certified extern координаты из block ints/constants и add/sub/mul вычисляются в FP64; остальные используют certified float value и выставляют прежний mask 256 при ненулевой ошибке координаты. Результат сэмплера округляется в float с прежним нулевым локальным bound, после чего entry применяет общую safety floor. Дробные FP64 координаты имеют отдельные ASM locals типа double; переиспользование long slots для packed pairs недопустимо. Сборщик также сохраняет integer dependencies noise coordinates, когда их double wrapper вынесен в hoist.

`JavaToGpuExternProgram` владеет одной packed table и временной probe-программой, заимствует контекст/очередь и освобождает input/output buffers после каждой проверки. Несовпадение с live CPU sampler отклоняет GPU подготовку мира. `Plan.externSamplers()` находит sampler slots напрямую в графах producers, без legacy tables, с дедупликацией по слоту и исключением отключённых biome-only roots. Ручные `k_fnl_cellular_test`/`k_litho_cellular_test` остаются только у manual backend.

Helper-функции получают private double memo и byte validity через invisible `@Private`; NaN не используется как sentinel. Private layout передаётся тем же способом. Вызовы с ветвлениями сохраняют промежуточные значения в typed locals: это необходимо для корректных scopes AsmJit на большом spline DAG.

`BeardKernel` переносит vanilla BURY/BEARD_THIN/BEARD_BOX/ENCAPSULATE, junctions, YUNG/Integrated adaptations, inversion, carve/beard gates и exact/fast inverse sqrt. Данные читаются из существующих packed batch buffers; логические LENGTH не равны pooled capacity. Плотность структуры хранится в зарезервированном private memo slot. Полный и разреженный corner entries используют общий lowering; sparse entry выбирает один root, берёт corner index из clist и ограничивается counts[1]. Граф без beardifier не читает структуру. Aquifer override mask по-прежнему вычисляет block stage. Producer events региона/marking передаются через `KernelBindings.launch(..., dependency)` без смены владельца события.

`PackKernel` и `JavaToGpuPackProgram` заменяют ручные k_pack/k_heights в обоих precision modes. В pack нет раннего выхода перед барьерами; runtime запускает только целые группы секций. Local histograms, first-write ranks и общий anyMark обновляются 32-битными атомиками; packed long words не требуют 64-битных атомиков. Метаданные остаются по 32 int на секцию, storage по 256 long, marks по 64 long. State predicates и геометрия передаются скалярами; все массивы получают логические LENGTH.

`TerrainKernel` и `JavaToGpuTerrainProgram` заменяют k_levels/k_c2flags/k_terrain при включённых aquifers. Статусы ячеек производит JavaToGpu APointKernel.status; свёртки читают их на той же region queue. Снимок terrain строится на batch/side queue после окончательных block decisions и сохраняет порядок списка чанков, offsets 16×12×16 grid, lava bit и последний update flag. Включение и чтение floodedness conflicts определяется `C2d.FLOODED`, независимо от наличия старого kernel handle; прежний CPU fallback сохранён. Программа владеет только program/kernels, все девять входных/выходных буферов остаются у региона/пакета.

`GpuBlockPlan` фиксирует finalized BLOCK/VEIN roots, identity maps interpolators/block-hoists, picker intervals и canonical ids из независимого `GpuGraphPlanner.Plan`. `GpuJavaEmitter` выпускает два набора graph helpers с общей noise/spline storage и раздельными memo layouts, затем связывает библиотечный `BlockKernel.value` с generated dispatcher через `@Extern`/`Links`. BLOCK интерполирует X→Y→Z, VEIN — Y→X→Z; shared memo flags сбрасываются перед переходом к vein, reserved beard/block-hoist values сохраняются. FLAT_CACHE и block-hoisted subtrees читают существующие producer buffers. Private scratch использует compile-time размеры через `Bindings.constant`; picker/canonical tables — `Bindings.table`.

`BlockKernel` сохраняет порядок aquifer nearest-cell ties, FP64 pressure arithmetic и ленивое чтение barrier root. `RngKernel` воспроизводит positional Mth hash с int overflow, Xoroshiro128++ wrapping/rotates и nextFloat из верхних 24 бит. Better Caves liquid-region step идёт перед vein rule, enhanced aquifer override — после него, перед canonical id mapping. Beard density заранее доступна в private scratch; override разрешается только после фактического вызова beardifier helper выбранной ветвью DAG. Full и sparse variants используют одну Java library, 49 ABI arguments с обязательными LENGTH, те же borrowed buffers и очереди. Пробник WRITE_DENSITY сохраняет region-indexed FP64 layout; sparse recheck не пишет его, как и прежний kernel.

`GpuPointPlan` фиксирует первые шесть APOINT router roots, picker intervals и grid geometry. `APointKernel` и `JavaToGpuPointProgram` заменяют k_surface/k_surface_in/k_status одной программой с тремя entries и общими noise/spline buffers. Flat-cache внутри собственного 5×5 quart диапазона читает region plane, снаружи вычисляет child при фактическом Y. CACHE_2D WALK хранит первое вычисление wrapper на протяжении walk; равные vanilla wrappers разделяют слот. При смене Y сохраняются только WALK и point-XZ/CONST memos. FLOODED захватывается только при фактическом чтении wrapper; дополнительные оценки в совпадающих X/Z колонках сравнивают raw double bits, в том числе NaN/signed zero. Capture переживает coordinate resets при spread/lava. Conflict masks и CPU fallback сохраняют прежний контракт. RngKernel.nextInt использует vanilla unsigned multiply/rejection; целочисленные переполнения в surface sentinel arithmetic сохранены. ABI surface/surfaceIn — 18 аргументов, status — 29, включая LENGTH каждого массива. Native rollback освобождает все три kernels при сбое любой таблицы.

`GpuCertifiedEmitter` создаёт отдельные static helpers, возвращающие value/error как два raw float в long. `CertifiedMathKernel`, `CertifiedDfcKernel`, `CertifiedNoiseKernel`, `CertifiedSplineKernel` и `CertifiedCornerKernel` реализуют прежние certified формулы без неявного FMA; явный Math.fma нужен только для low parts float-float произведений. Spline segment — value-semantic @Struct из четырёх float, на устройстве без heap allocation. Splines сохраняют eager coordinate evaluation, lazy endpoint selection, соседние slope/rounding bounds и нулевую ошибку точных входов/детей. `GpuCertifiedTables` хранит split offsets и normalization; permutation offsets BlendedNoise передаются raw int bits в float storage, без потери точности больших offsets. Wrapper `JavaToGpuCertifiedCornerProgram` владеет тремя таблицами и одним kernel/program; ABI — 37 аргументов, logical LENGTH, existing shared/listed-chunk layouts и borrowed producer events. Все roots оцениваются до записи errors: uncertainty одного root маркирует все roots данного sample, как в прежнем CL.

При проверке JavaToGpu v0.3.0 обнаружено повторное использование чтений private scratch после нескольких lattice helper calls: opt=2 CL использовал X cell/error также для Y и Z. Workaround — отдельные пары private slots для каждой оси. Проверки raw/optimized IR, независимой FP64 oracle и native bit parity покрывают этот случай. Исходный диагностический CL сохранён в `build/migration/certified-scratch-before.cl`; сторонняя библиотека не изменялась.

`CertifiedBlockKernel` и `JavaToGpuCertifiedBlockProgram` заменяют k_block32, сохраняя shared/per-chunk corner buffers и полный downstream recheck. BLOCK интерполирует X→Y→Z, VEIN — Y→X→Z; cornersE интерполируется X→Y→Z в обоих контекстах, затем прибавляется прежняя сумма семи rounding allowances. Negative corner errors сохраняют `512 | reason`. Доли интерполяции на отрицательных координатах используют floorMod. BLOCK/VEIN имеют отдельные generated classes, общие primitive tables и reserved scratch для rounded beard/block-hoist values; перед vein сбрасываются lazy flags, spline tables обоих контекстов имеют независимые offsets. Private layout хранит uncertainty отдельно от corner geometry и флага фактически вызванного beardifier.

Aquifer pressure и ore thresholds сохраняют FP64 comparison margins, safe float bounds, lazy barrier evaluation, positional RNG draw order и все десять reason bits. Pressure error outputs используют отдельные scratch slots для трёх пар статусов, учитывая ограничение CSE v0.3.0. CAS регистрирует ячейку один раз, atomicAdd увеличивает полный count даже при исчерпании rlist capacity; прежний CPU fallback при переполнении сохранён. Diagnostic WRITE_DENSITY пишет value/bound/raw-reason triples в region order, PERTURB смещает density на ±0,999 error до decisions. Kernel ABI — 55 аргументов, обязательные logical LENGTH; очереди, producer events и владельцы region/batch buffers сохранены. Wrapper владеет только program/kernel и тремя таблицами.

`FLAT_CACHE` в chunk consumer stages читает только входной буфер. Hoisted subtrees в corner заменяются только чтением hoist-буфера. Stateful markers, которым нужен ещё не перенесённый контекст, отклоняются; им не назначается point-семантика. BlendDensity прозрачен только в пределах существующего GPU-контракта GA2, который отклоняет chunks с Blender.

`GpuClimatePlan` фиксирует шесть корней и прежнюю классификацию X/Z-параметров. `GpuJavaEmitter` связывает `ClimateKernel` с их ASM-реализацией; climate samples лежат внутри собственного chunk flat cache, а interpolated и cell-cache wrappers вычисляются в `SinglePointContext`. Колонки сохраняют FP64 значения; перед поиском применяется `(long)((float)value * 10000.0f)`. `ClimateTreeKernel` использует прежний порядок DFS и `long`-расстояния, считается вся кратность ближайшего расстояния. GPU сохраняет layout `[chunk][Y][X][Z]`, хотя work-items идут по колонке с Y fastest. CPU разрешает tie с учётом последнего результата; счётчик включает записи сверх capacity. Region map, fallback leaves, targets и hand используют прежние consumer formats, включая sentinel для непредставимого target и отсутствие второго биома. Программа владеет двумя kernels и тремя primitive tables, заимствует tree/region buffers и события. ABI `climate`/`biome` — 20/48 аргументов, включая logical LENGTH; tree stack — 64 private int, без `__local`.

`SurfaceJavaPlan` фиксирует разрешённые surface tables и primitive noise descriptors. `GpuSurfaceEmitter` генерирует отдельные Java bytecode methods для правил и short-circuit условий; `Links` связывает их с обходом колонок в `SurfaceBuildKernel`. Все четыре entry компилируются одной единицей JavaToGpu. Программа владеет четырьмя kernels и семью read-only buffers, batch buffers и очереди остаются заимствованными. ABI build/unpack/pack/heights — 23/10/16/9 аргументов с logical LENGTH. Пакер использует группу 256 и 19 744 байта local-памяти; состояние колонок, biome cache и lazy noise samples передаются через `@Private`.

Сохранены исходные surface depth/RNG rounding, biome zoom и temperature simplex/FROZEN/Tectonic semantics, air/fluid/solid walk и fallback flags. Palette packing использует настоящий local CAS, first-write order, parallel resize rounds и serial replay при переполнении 64-slot hash table. Палитра свыше 256 entries по-прежнему требует CPU. Выходные форматы palettes/counts/storage/marks/heights и pinned batch dispatcher не менялись.

В Java backend `GpuWorldgen` не вызывает `SurfaceSpec.source` и не добавляет surface noises к legacy tables. `prepareSurface()` собирает новую программу после готовности обязательных стадий и публикует её на GPU thread; до этого surface остаётся на CPU. Поддержанные surface externs получают типизированный `JavaForm`: Biomes We’ve Gone bands/weighted draws и Vanilla Backport spatial noise. Эти формы заменяют CL-строки; сторонний extern без Java-формы сообщает явную причину CPU fallback. Приёмка реальных пакетов этих модов остаётся отдельной работой.

Валидатор JavaToGpu v0.3.0 выдаёт консервативные GPU0130/IR-B01 для вызовов helper с local arrays под ветвлением: note и replay не содержат барьеров; resize вызывается всей группой по uniform данным после fence. Uniform exits помечены `Gpu.assumeUniform`. Raw/optimized interpreter и native проверки обоих resize путей проходят; strict-barrier compilation пока не используется.

## Проверки

После разделения тестов и сравнения backend: окончательный `testGpuAll` — **281 case: 280 passed, 1 opt-in skip**, обе platform packaging smoke, **2 мин 48 с**; `testCpu` — **266 cases: 257 passed, 9 skipped**, **4 мин 50 с**. Во всех группах 0 failures/errors; отчёты независимо сохранены в `build/migration/runs/20261120-002848-523-all/` и `20261120-002055-375-cpu/`. `verifyGpuTestGroups` подтвердил назначение всех 127 top-level Test classes. Новая матрица correctness — 12/12; два больших performance прогона — по 12/12; preparation — 4/4. Состав групп, повторный запуск сценариев, JMH и бюджет 55 минут описаны в `GPU_TESTING.md`.

Финальная регрессия после удаления ручной программы из Java backend: **556 тестовых случаев, 516 passed, 40 skipped, 0 failures/errors**, 148 suites. Команда `:fabric:test :fabric:verifyGpuCompilerPackaging --no-configuration-cache` с `CI=true` и `JAVA_TOOL_OPTIONS=-Dga2.gpu=true`; `planner-source-full.log`: **BUILD SUCCESSFUL за 6 мин 35 с**. Обе remapped platform packaging smoke подтвердили все перенесённые stages, surface и cellular externs при opt=2. Независимые XML — `planner-source-full-results/junit/`, сводка — `planner-source-full-summary.json`. VRAM release: **+0/+21/+20 МиБ**, прежний допуск 96 МиБ сохранён. В полном прогоне также прошли новая проверка extern discovery, folded nonfinite operands, whole-chunk FP64/certified/fallback, producer events, surface publication и существующие native parity/rollback checks.

Отдельная проверка независимого планировщика до удаления ручной программы: `planner-full.log`, **392 passed, 93 skipped, 0 failures/errors**, 485 случаев, 148 suites, BUILD SUCCESSFUL за 4 мин 51 с. В этом запуске GPU был отключён; затем `planner-final-targeted.log` подтвердил native certified corner/block, production и обе packaging smoke: **45/45 passed**, BUILD SUCCESSFUL за 36 с. XML и сводки сохранены отдельно в `planner-full-results/junit/`, `planner-full-summary.json`, `planner-final-results/junit/`, `planner-final-summary.json`.

После удаления ручной программы целевые production-проверки прошли в `planner-source-runtime-1.log`: обычный worldgen в `fp64`/`auto`, Lithostitched на manual/Java × fp64/auto, WALK/FLOODED/flat и отложенная публикация surface. `planner-fallback-runtime-2.log`: **6/6 passed**, включая три случая folded operand (`NaN`, `-Infinity`, `Infinity`) и три production-варианта без flat/hoist roots. В каждом из `fp64`, `auto` и перехода `auto → Java FP64` сверены **80 полных чанков** с CPU; manual resources отсутствуют. В `auto` перепроверено 1280 из 61 440 cells. Первый fallback-тест выявил пропущенную проверку nonfinite `MulOrAdd.argument`; неуспешный лог `planner-fallback-runtime.log` сохранён. Первоначальный constant-only fixture также отклонялся из-за отсутствия interpolated roots (`planner-empty-runtime.log`); поддержка таких роутеров не добавлялась.

Полная регрессия этапа extern: **542 тестовых случая, 502 passed, 40 skipped, 0 failures/errors**, 147 suites. `extern-full.log`: **BUILD SUCCESSFUL за 6 мин 27 с**, включая Fabric/NeoForge packaged compiler smoke. Независимые XML — `extern-full-results/junit/`, сводка — `extern-full-summary.json`. VRAM release: **+0/+0/+1 МиБ**, допуск 96 МиБ не менялся. После этого прогона убраны неиспользуемые registry-slot helpers из IR и добавлены проверки стабильности moduleId и трёх граничных RNG bounds. Финальный целевой запуск **23/23 passed**, обе packaging smoke: `extern-final-targeted.log`, **BUILD SUCCESSFUL за 31 с**; XML — `extern-final-results/junit/`, сводка — `extern-final-summary.json`.

Среда: Windows, Java 21 (CLI Temurin 21.0.12.1; JMH — JDK 21.0.9), NVIDIA GeForce RTX 5070, драйвер 595.97, OpenCL 3.0 CUDA.

Полная регрессия после переноса GPU surface: **527 тестовых случаев, 487 passed, 40 skipped, 0 failures/errors**, 144 suites. `surface-full.log`: **BUILD SUCCESSFUL за 6 мин 44 с**, включая обе platform packaging smoke. Независимые XML находятся в `surface-full-results/junit/`, сводка — `surface-full-summary.json`. VRAM release: **+1/+8/+4 МиБ**, допуск 96 МиБ не менялся. Все прежние whole-chunk/certified проверки прошли; 9 437 184 плотности certified block — 0 нарушений bound.

Surface-проверки:

- Raw/optimized IR: обе реальные rule trees Overworld/Amplified, short-circuit rule/condition methods и private context; serial/parallel palette replay на 1/8/17/40/80/270 состояниях, включая неизменённую секцию и переход к CPU свыше 256 entries.
- RTX 5070: native palette replay с id до 65535, переходами 4–8 bits, переполнением 64-slot hash table, counts/words/fluid marks и sentinel tails. Все buffers четырёх kernels совпали с прежним CL в vanilla/mixed/air/compat сценариях на block origins 0, -3 000 000 и 28 000 000, по три чанка на запуск.
- Pinned `SurfaceBatches`: восемь настоящих filled chunks двух seed совпали с vanilla по каждому блоку и обеим heightmaps, все восемь построены на GPU. Production deferred publication отдельно проверена в `GpuRuntimeTest`; старые surface kernel strings отсутствуют в legacy artifact нового backend.
- Native resource tracking: откат при сбое каждой из семи table allocations, idempotent close, запрет запуска после close, проверка пустого batch/index overflow; число program/kernel/memory handles возвращается к нулю.
- JDK/vanilla oracle: 10 000 произвольных double bit patterns для round и wrapping LCG, 3 000 simplex samples на отрицательных/дальних координатах с raw-bit сравнением.

После общей регрессии добавлен compat stand-in для четырёх primitive extern operations: constant state, scaled secondary bands, weighted column table и spatial noise interval. Все четыре native сценария прошли повторно (`surface-compat-jmh.log`, XML `surface-compat-results/junit/`). Это проверяет device forms, а не полноценную загрузку соответствующих модов. Тот же запуск завершил четыре новых JMH benchmark: **BUILD SUCCESSFUL за 59 с**.

Полная JUnit-регрессия climate/biome: **509 тестовых случаев; 469 успешных, 40 пропущены условиями запуска, failures/errors — 0**, 140 suites. Добавлено 23 случая с JUnit и JMH для дерева поиска. Лог — `climate-full.log`, XML — `climate-full-results/`, сводка — `climate-full-summary.json`. VRAM release прошёл три цикла без прироста (+0/+0/+0 МиБ), допуск 96 МиБ не менялся.

В предыдущих полных прогонах существующий `GpuReleaseTest` давал единичные failures по глобальному `nvidia-smi memory.used` (+99/+188 МиБ). Отдельные повторы тогда прошли с прежним backend (+9/+13/+4 МиБ) и с JavaToGpu (+3/+4/+5 МиБ; `terrain-release-javatogpu.log`). Native handle tracking новых wrappers подтвердил возврат числа program/kernel/memory objects и сохранность заимствованных buffers. На этой Windows/WDDM сессии per-process memory у `nvidia-smi` недоступна, а глобальная метрика включает другие приложения; причина прежней нестабильности не установлена. Исторические логи/неуспехи сохранены, текущий полный прогон зелёный.

Целевые проверки нового block stage также прошли отдельно до общей регрессии: `block-unit.log`, `block-gpu-worldgen.log`, `block-sparse-tests.log`, `block-override-tests.log`, `block-liquids.log`. Неподдержанные producer children в fixture исключают скрытое повторное вычисление flat/corner/hoist inputs. Sparse тесты проверяют пустой список, частичный набор, полное покрытие и reported count выше capacity.

Проверены:

- certified corners: raw/optimized IR containment относительно независимого DFC, упаковка value/error без heap объектов, integer endpoints, lazy zero multiplication, branch comparisons и shifted int casts; неподдержанные маркеры/вызовы/nonfinite constants отклоняются до driver build;
- на RTX 5070 все float value/error bits совпадают с ручными k_corner32/k_corner32_pc для 14/15 roots, 405/500 samples и трёх origins (-32, 16 777 216, -29 999 984), включая noise, blended smear, nested splines, Weird, lifted expressions, independent flat/hoist inputs и vanilla/enhanced structures; shuffled list, padded tails, producer event между очередями, double close и rollback трёх table uploads;
- production auto с JavaToGpu corners и block32: **9 437 184** block densities на шести origins до world border, **0** нарушений certified error bound, максимальное отношение фактической ошибки к bound — **0,311**; отдельные 80 полных чанков с плотностью, смещённой на ±0,999 bound, совпали с CPU (95/61 440 cells rechecked);
- certified block32: raw/optimized IR для shared/per-chunk producers, aquifer/vein/spline contexts и lazy reached/skipped enhanced overrides; 10 000 случайных наборов corner values/errors с двумя порядками интерполяции укладываются в независимую FP64 oracle;
- native block32: все decided bytes и diagnostic value/bound/reason bits совпадают с ручным k_block32 в shared/per-chunk × aquifers on/off на origins -32, 16 777 216 и -29 999 984; проверены независимые flat/block-hoist/corner planes, отдельные BLOCK/VEIN splines, liquid entries, canonical ids, отрицательные corner masks и structures;
- bounded cell list: flags совпадают с manual, count равен числу уникальных flagged cells даже при capacity=3, первые slots не дублируются, pooled tails сохраняются. Aggregate reason counts зависят от того, какой work-item первым захватил cell flag; побитово сравниваются reason masks каждого блока. Native rollback трёх table allocations, double close и передача producer event между очередями прошли;
- climate/biome: восемь комбинаций regions/targets/hand проверены в raw/optimized IR, на RTX 5070 и против независимого перебора листьев; GPU outputs побитово совпали с ручным CL на origins -32, 16 777 216 и -29 999 984. Tie records проверены при capacity 0, 3 и полном списке, независимо от порядка записи атомиками. Проверены missing regions, placeholder fallback, single-leaf trees, ties первого/второго листа, target sentinel, отрицательные координаты, pooled tails, cross-queue event и откат при сбое каждой table allocation;
- сквозная совместимость обоих backend: TerraBlender-совместимое дерево — 64 чанка и состояние last results, 3 012 placeholder quarts, 2 ties; handed lookups — 64 чанка, 98 304 targets, 101 215 пар листьев, включая 3 012 после placeholder, проверены относительно CPU; Lithostitched — 80 полных чанков совпали с CPU, в дополнительных 64 чанках заменено 9 516 quarts;

- APOINT raw/optimized IR: transparent interpolated/cell markers, flat внутри/снаружи chunk range, inclusive minY/top, strict surface threshold, NaN/infinity, WALK persistence с равными wrappers и reset обычных Y-dependent memos;
- aquifer status raw/optimized/GPU: global/randomized/dry/deep-dark ветви, floorDiv при отрицательных координатах, lava threshold, Integer.MAX_VALUE surface overflow, lazy/skipped floodedness capture и raw-bit конфликты NaN/signed zero; центры и bounded RNG сверены с vanilla, включая rejection-heavy bounds;
- три native entries делят одну программу и три primitive buffers; logical lengths, padded lanes, двойной close и сбой каждой из трёх таблиц сохраняют borrowed buffers и возвращают число native объектов к исходному;
- production APOINT: WALK и per-chunk flat view — по 16 чанков с полным сравнением storage/meta/marks/tops/terrain с manual, без fallback; FLOODED — одинаковые 16/16 CPU fallback решения;

- raw и optimized IR против DFC interpreter: несколько NoiseSpec с ненулевыми offsets, nested/multipoint splines, duplicate/unordered knots, NaN/Infinity/signed zero, integer overflow MIN/-1, shifts и saturating casts;
- все 15 vanilla router roots Overworld/Nether и отдельный BlendedNoise root; реальные GPU-запуски на 257 точках, включая отрицательные/дальние координаты и octave wrap boundaries;
- private arrays в helper, local arrays/barriers, конкурентные int/long CAS, value-struct, смещения GlobalDoublePtr и явный FMA;
- mandatory BUFFER/LENGTH, table deduplication, pre-build resource checks и загрузка из бинарного кэша GA2;
- hoist с двумя структурно равными, но identity-distinct flat-маркерами; их дочерние узлы намеренно unsupported, поэтому тест исключает скрытый пересчёт flat;
- corner с предварительно заполненным hoist-буфером, отличающимся от пересчёта графа, отрицательными не выровненными по quart X/Z, несколькими вертикальными samples и root-major layout;
- block-hoist на unit spacing с теми же независимыми flat-плоскостями и без скрытого пересчёта дочерних узлов;
- per-chunk corners против настоящего vanilla Beardifier и object oracle EnhancedBeard, raw/optimized IR и GPU: пустые списки, все terrain adjustments, YUNG/Integrated, inversion, exact/approximate sqrt, carve/beard gates, разные значения на общей границе и переставленный список chunk indices;
- передача producer event между настоящими OpenCL-очередями при заполнении per-chunk corners;
- certified reset сохраняет pooled tails; CAS-listing совпадает с независимым геометрическим множеством углов для пустого списка, соседних/дублирующихся ячеек и счётчика выше cell-list capacity;
- sparse FP64 corner rechecks: raw/optimized IR и GPU для 0, 7 и 500 выбранных углов в переставленном списке; неактивные элементы clist заполнены -1, cval и его хвосты — sentinel, структура и counter buffers остаются заимствованными;
- pack: raw/optimized IR и GPU против независимого CPU-обхода vanilla fill order для cellWidth 1/2/4/8/16, all-air/single-state/fluid/16-state секций; проверены palette order, counts, mark summary, все packed words и marks, включая старший бит long;
- heights: отсутствие вершин, отрицательные Y, fluid/motion predicates, guard добавочных lanes и сохранение pooled tails;
- levels/c2flags/terrain: raw/optimized IR и GPU против независимого снимка из заранее выбранных grid offsets; переставленный список чанков, отрицательные координаты, MIN/MAX уровни, sign-bit conflict masks, оба surface views и последний fill flag; хвосты и внешнее владение буферами сохраняются;
- production floodedness CACHE_2D с y-dependent child и per-chunk preliminary surfaces: решения о CPU fallback совпали с ручным backend для всех 16 чанков, все 16 действительно имели конфликт;
- full block: raw/optimized IR и GPU против независимых flat/hoist/corner producer planes, с unsupported children у producer-owned subtrees; shared/per-chunk planes, отрицательные координаты, reordered chunks, region-indexed density probe, unlisted chunks и pooled tails;
- sparse block recheck: raw/optimized IR и GPU для 0/3/64/70 reported cells при capacity=64; изменяются только блоки выбранных ячеек, сохраняются хвосты и неактивные output позиции;
- interpolation helpers против вложенных Mth.lerp в двух порядках, включая nonfinite values/signed zeros; positional RNG против vanilla factory/draws на крайних int coordinates, wrapping seeds и forbidden zero state;
- enhanced override mask против object oracle EnhancedBeard: reached/skipped lazy branch, замена water на TUFF только при фактической оценке beardifier; raw/optimized IR и GPU. Синтетический CPU hook worldgen добавляет enhanced density, но не завершающий YUNG override pass, поэтому whole-chunk equality для override отдельно не заявляется;
- padded lanes не изменяют хвост output; повторный close освобождает только owned таблицы/program/kernel, сохраняя внешние flat/hoist/output buffers;
- сбой на первом, втором и третьем выделении таблицы откатывает все ранее созданные native buffers/program/kernel; счётчики live objects возвращаются к исходным значениям;
- production worldgen: **480 чанков в шести сценариях** (обычный router, модифицированный с block-column noise + beardifier внутри interpolated, liquid regions с enhanced density; каждый в `fp64`/`auto`) с биомами и структурами совпали с CPU побитово по секциям, counters, heightmaps и marks; terrain-снимки дополнительно сверены с настоящим CPU NoiseChunk по centres/statuses ячеек, всем 25 preliminary surface levels и aquifer update flag; каждый сценарий запросил 3 tie quarts на CPU;
- в `fp64` активны JavaToGpu flat/hoist, shared либо per-chunk corners и full block decisions; в модифицированном router также активен bhoist. В `auto` перенесены flat/hoist/bhoist, certified corner/block arithmetic, zero/recheck_mark, recheck_corners и recheck_blocks. Pack/heights, APOINT surface/status и aquifer metadata/terrain работают через JavaToGpu в обоих режимах;
- `auto`: 97 из 61 440 cells перепроверены в обычном router, 98 из 61 440 в модифицированном и 101 из 61 440 с liquid regions/enhanced density; результат совпал с CPU;
- существующие DFC/surface, certified bounds, VRAM release и light exactness regression tests.

Оба remapped platform jar успешно проверены компиляцией packaged arithmetic, offset NormalNoise, BlendedNoise, cubic spline, vanilla/enhanced beardifier в отдельной JVM Java 21 с ASM 9.7, без Minecraft/LWJGL в classpath. Smoke также компилирует certified reset/CAS-listing, pack/heights и levels/c2flags/terrain с target без FP64, проверяя полный ABI, размер группы 256 и localMemoryBytes=4292 для packing. Дополнительно компилируются full/sparse block kernels со всеми decision helpers, private RNG, linked graph callback, 49 ABI arguments и отсутствием local memory. Три packaged APOINT entries проверяют linked callback, bounded RNG, private memo/reset и ABI 18/18/29. Certified smoke компилирует float-float/noise/struct helpers и оба shared/per-chunk corner variants с linked callback и ABI 37, затем оба block32 variants с aquifer/vein/liquid/recheck logic, ABI 55 и localMemoryBytes=0. Climate smoke компилирует обычный и regions/targets/hand варианты, проверяя ABI 20/48 и отсутствие local memory. Последняя проверка обеих платформ — `climate-packaging.log`, BUILD SUCCESSFUL. Это проверка упаковки; запуск dedicated server и NeoForge в игре ещё не проверялся. Транзитивный ASM, JavaToGpu native runtime и JMH в поставку не включаются.

Команды PowerShell:

```powershell
$env:CI = 'true' # Не увеличивать build_number.properties.
$env:JAVA_TOOL_OPTIONS = '-Dga2.gpu=true'
.\gradlew.bat :fabric:test :fabric:verifyGpuCompilerPackaging :fabric:jmh --continue --no-configuration-cache
```

## Производительность

Выполнено прямое сравнение production `manual`/`javatogpu`: шесть сценариев × fp64/auto, две серии с 1024 чанками и обратным первым backend, по пять warmup + пять измерений в каждой. На этой RTX 5070 Java FP64 дольше на **6,4–15,7%** в вычислительных scenarios; обычный мир — **201,3 → 232,0 мкс/чанк (+15,3%)**. У auto обычный мир — **98,1 → 101,9 (+3,9%)**, perChunk практически равен; у surface auto медиана +9,1%, но заметно больший разброс. Корректность обеих веток и одинаковые surface fallback masks проверены отдельно. Warm preparation с готовыми бинарниками — примерно **12 мс manual против 1,1 с Java**; повторный frontend/optimizer и больше program parts остаются затратными. Подробные числа, ranges, причины и ограничения — в [GPU_DFC_JAVATOGPU_PERFORMANCE.md](GPU_DFC_JAVATOGPU_PERFORMANCE.md); команды групп/сценариев и общий бюджет 55 минут — в [GPU_TESTING.md](GPU_TESTING.md). Сырые данные и сводка — `build/migration/comparison-final-summary.*`.

JMH измеряет JVM helpers и подготовленную ABI-привязку; GPU throughput сюда не входит. Доступны 44 benchmarks: 5 warmup + 5 measurement итераций по секунде, один fork, `-prof gc`. Шесть новых extern benchmark завершены с `-foe true` (ошибка отдельного benchmark завершает задачу); результаты — `extern-jmh.json`, лог — `extern-jmh-final.log`, **BUILD SUCCESSFUL за 1 мин 3 с**. Команда: `:fabric:jmh -I build/migration/extern-jmh.init.gradle --no-configuration-cache`.

| Extern helper на JVM | Прежний вариант | Java device helper |
|---|---:|---:|
| FastNoiseLite Cellular | 85,399 ± 1,185 нс | 96,254 ± 2,159 нс |
| Lithostitched Cellular 3D | 116,774 ± 2,808 нс | 215,879 ± 4,858 нс |
| 48-bit nextInt с частым rejection | 9,193 ± 0,663 нс | 9,909 ± 0,224 нс |

На этом JVM-входе FNL медленнее примерно на **12,7%**, Lithostitched — **в 1,85 раза**, RNG — на **7,8%** (reported error последней пары перекрывается). Аллокации всех шести — **0,000062–0,001468 B/op**, на уровне фонового шума. Новые helpers исполняются через JavaToGpu на устройстве; CPU worldgen продолжает использовать прежний код. Эти результаты не устанавливают скорость GPU; сквозной GPU throughput и cold-build cost требуют отдельной приёмки. Первый JMH-запуск не завершил baseline Lithostitched из-за недостающего Minecraft type при JVM verification; лог `extern-jmh.log` и `extern-jmh-incomplete.json` сохранены. Runtime classpath benchmark дополнен нужными type dependencies, игра не запускается.

На этапе climate отдельно измерены четыре новых benchmark, предыдущие 30 сохранены из прогона certified block. Команда того измерения:

```powershell
.\gradlew.bat :fabric:jmh -I build/migration/climate-jmh.init.gradle --no-configuration-cache
```

Последние climate-метрики находятся в `climate-jmh.json`; среднее и reported error JMH, нс/операцию:

| Сравнение | Прежний JVM-вариант | Новый JVM-вариант |
|---|---:|---:|
| Climate node distance | 3,073 ± 0,069 | 3,066 ± 0,459 |
| Climate iterative tree search | 53,682 ± 5,494 | 54,634 ± 1,271 |

Все четыре новых сценария без заметных аллокаций: 0,000021–0,000372 B/op, на уровне фонового шума. Разница времени внутри reported error; измерение GPU throughput этим не заменяется.

На этапе surface отдельно выполнены четыре новых benchmark; остальные результаты выше/ниже сохранены из предыдущих запусков. Команда: `:fabric:jmh -I build/migration/surface-jmh.init.gradle --no-configuration-cache`, GC profiler, 5×1 с warmup и 5×1 с measurement, один fork. Результат — `surface-jmh.json`:

| Сравнение | Прежний JVM-вариант | Новый JVM-вариант |
|---|---:|---:|
| Math.round → device round | 1,044 ± 0,020 нс | 0,758 ± 0,040 нс |
| Biome zoom LCG/fiddle | 2,745 ± 0,011 нс | 2,746 ± 0,005 нс |

Аллокации — 0,000005–0,000019 B/op, на уровне фонового шума. На измеренном входе round быстрее JDK baseline, zoom hash совпадает по времени; регрессии этой пары helpers нет. Это JVM microbenchmark: скорость полного GPU surface, холодную сборку и throughput на datapacks ещё нужно измерить отдельно.

Прежние измерения (`certified-block-full.log`, `certified-block-interpolation-jmh.log`, итоговый `certified-block-jmh.json`): direct ClApi/ABI, FusedNoise/device library, cubic arithmetic, beard contribution, fast inverse sqrt, packing fill rank, block/vein interpolation и Xoroshiro128++ next/nextInt. Certified пары проверяют smoothstep, float-float multiply, spline bounds и block interpolation с error/mask scan. Для interpolation выполнен отдельный повтор после исправления baseline: оба варианта читают base/X/Z strides из одного layout. Исходные данные сохранены в `certified-block-full-jmh.json` и `certified-block-interpolation-jmh.json`; итоговый JSON заменяет только эту пару. Повтор — `:fabric:jmh -I build/migration/certified-block-jmh.init.gradle --no-configuration-cache`. Среднее и reported error JMH, нс/операцию:

| Сравнение | Прежний JVM-вариант | Новый JVM-вариант |
|---|---:|---:|
| Прямой ClApi → prepared ABI | 1,326 ± 0,040 | 1,949 ± 0,046 |
| ImprovedNoise → Java device library | 11,552 ± 0,287 | 18,519 ± 0,591 |
| Quantized-Y octave → Java device library | 11,601 ± 0,241 | 18,688 ± 0,292 |
| Cubic spline → splineInterval | 0,726 ± 0,021 | 0,726 ± 0,019 |
| Fast inverse sqrt → device helper | 0,509 ± 0,009 | 0,510 ± 0,027 |
| Beard contribution → device helper | 9,683 ± 0,198 | 8,723 ± 0,159 |
| Packing fill rank → device helper | 3,384 ± 0,026 | 3,388 ± 0,069 |
| Block interpolation X/Y/Z → device helper | 1,383 ± 0,047 | 1,395 ± 0,059 |
| Vein interpolation Y/X/Z → device helper | 1,384 ± 0,023 | 1,401 ± 0,071 |
| Xoroshiro128++ next draw → device helper | 1,620 ± 0,027 | 1,623 ± 0,035 |
| Xoroshiro128++ bounded nextInt(10) → device helper | 1,731 ± 0,057 | 1,737 ± 0,051 |
| Certified smoothstep → device helper | 3,065 ± 0,098 | 3,073 ± 0,090 |
| Float-float multiply → device helper | 0,909 ± 0,035 | 0,904 ± 0,013 |
| Certified cubic segment → struct-return helper | 6,477 ± 0,111 | 9,548 ± 0,556 |
| Certified block interpolation → packed-pair helper | 15,518 ± 0,246 | 21,887 ± 1,357 |

В JVM benchmark certified spline struct не устраняется scalar replacement: **32,000 B/op**, время примерно в **1,47 раза** выше исходной формулы. Этот helper предназначен для GPU: JavaToGpu выпускает value-struct, heap allocation на устройстве нет. Использование такого JVM helper в CPU hot path потребовало бы отдельной доработки; CPU generator сохраняет прежнюю реализацию. Остальные 29 сценариев дают от 0,000003 до 0,000149 B/op, на уровне фонового шума. Certified smoothstep и float-float multiply сопоставимы с исходными формулами в пределах reported error.

Certified block interpolation на JVM также медленнее исходной формулы: **21,887 против 15,518 нс**, примерно **+41%**, при одинаковом чтении геометрии и без heap allocation. Новый helper возвращает packed value/error и поддерживает оба порядка интерполяции; CPU hot path его не использует. Это зарегистрированная JVM-регрессия, а скорость соответствующего OpenCL-кода требует отдельного GPU-измерения.

JVM device-library noise примерно в 1,6 раза медленнее CPU FusedNoise; CPU-ускорение не заявляется. ABI добавляет около 0,62 нс в синтетическом sink без native driver cost. Beard arithmetic, fill-rank, FP64 interpolation и RNG draw не показывают регрессии сверх reported error; это не измерение полного Beardifier, block/packing kernels или GPU throughput. Сквозную производительность перенесённых стадий требуется измерить отдельно.

## Приёмка extern samplers

- Raw и optimized IR: все 112 FNL transform/distance/return combinations и 14 вариантов Lithostitched 2D/3D; JVM oracle — прежние CPU implementations. Проверены fractional/negative/far coordinates, seed с NaN-подобными raw bits, общий vector table и nonzero offsets.
- RTX 5070: те же 126 форм и ещё три случая RNG (bound 1, большое power-of-two и bound с примерно 50% rejection) побитно совпали одновременно с прежним CPU и ручным OpenCL на 32 точках каждая. Mixed extern+spline graph также совпал с DFC interpreter.
- Shared/per-chunk certified corners: совпадают все value/error/mask bits, включая extern с неопределённой дробной координатой. Четыре BLOCK/VEIN варианта с extern records и spline records, shared/per-chunk corners и aquifers on/off совпали с legacy; проверены bounded cell lists, tails, origins до ±30 млн и освобождение ресурсов.
- Native preflight: проверено несовпадение с live CPU sampler, откат table/input/output allocations, повторный вызов после ошибки, idempotent close и сохранность заимствованного контекста.
- Production Lithostitched stand-in: manual/javatogpu × auto/fp64, по 80 чанков с биомами и структурами; всего 320 чанков совпали с CPU по sections/counters/heightmaps/marks/biomes. Оба auto-пути пересчитали ровно 95 из 61 440 cells (0,1546%).
- Remapped Fabric и NeoForge jars компилируют `ExternKernel.probe` с полным ABI из 11 аргументов без игры и LWJGL.
- Номер регистрации extern не попадает в неиспользуемые IR helpers: moduleId до оптимизатора и выпущенный CL совпадают для одинаковых форм с разными registry slots, в FP64 и certified lowering.

Сопутствующие исправления: distinct double ASM locals для FP64 extern coordinates (иначе LVT long обрезала дробь), сбор прямых integer dependencies у hoisted noise coordinates. Оба случая покрыты regression tests. При переносе Lithostitched обойдены ограничения frontend-asm на side effects в do/while condition и условную границу внутреннего for: rejection оформлен явным while/return, Y bounds вычислены до цикла. JavaToGpu не изменялся.

Логи целевых проверок: `extern-unit-3.log`, `extern-lowering-3.log`, `extern-native-1.log`, `extern-graphs-2.log` (сохранённый неуспех uncertain coordinate до исправления), `extern-certified-fix.log`, `extern-hoisted-coordinate.log`, `extern-production-2.log` (JUnit + обе platform packaging).

Финальные extern проверки и JMH: `extern-full.log`, `extern-full-results/junit/`, `extern-full-summary.json`; после cache/RNG edge additions — `extern-final-targeted.log`, `extern-final-results/junit/`, `extern-final-summary.json`; все шесть JMH — `extern-jmh-final.log`, `extern-jmh.json`, `extern-jmh.init.gradle`.

## Оставшаяся работа

1. Уменьшить измеренную стоимость повторной Java-подготовки и проверить GPU hotspots corner/APOINT/terrain. Кандидаты — кэш compiler artifacts, выборочная inline policy, специализация геометрии и совместные tables с явным владением/rollback. Планировщик, certified preflight и пустые producers уже независимы от ручной генерации CL.
2. Расширить surface-проверки на реальные модифицированные datapacks и пакеты модов; перенесённые vanilla kernels и primitive extern forms должны пройти общую матрицу приёмки.
3. Расширить extern-приёмку на реальные версии модов и их datapacks. Lithostitched Cellular с condition остаётся CPU-only, как в legacy. EndIslands пока отклоняется и Java lowering, и legacy backend; для End потребуется отдельная проверка прежней проблемы точности у нижней границы островов.
4. Проверить остальные GPU/ОС, модифицированные datapacks, dedicated server/NeoForge, холодную сборку и сквозной throughput; учесть прежнюю нестабильность глобальной VRAM-метрики. После покрытия удалить ручной backend.

Прежние baseline/graph/region логи находятся в `build/migration/`. Проверки sparse recheck и packing: `sparse-corner-unit.log`, `sparse-corner-gpu.log`, `sparse-corner-worldgen.log`, `pack-unit.log`, `pack-gpu.log`, `pack-worldgen.log`. Metadata/terrain: `terrain-kernels.log`, `terrain-kernel-results/`, `terrain-worldgen-packaging-jmh.log`, `terrain-worldgen-results/`, `terrain-conflicts.log`, `terrain-conflict-results/`, `terrain-jmh.json`, `terrain-full-regression.log`, `terrain-full-results/`. Исходный полный прогон и отдельная проверка VRAM release: `sparse-pack-regression.log`, `sparse-pack-full-results/`, `sparse-pack-release-retry.log`, `sparse-pack-release-results/`.

Full/sparse blocks: `block-gpu-worldgen.log`, `block-gpu-worldgen-results/`, `block-sparse-tests.log`, `block-override-tests.log`, `block-override-results/`, `block-liquids.log`. Предыдущие общая регрессия, обе platform packaging smoke и 20 JMH benchmarks — `block-full-final.log`; независимая копия XML — `block-full-results/`, JSON — `block-jmh.json`. Предыдущий прогон APOINT — `point-full.log`: BUILD SUCCESSFUL за 9 мин 48 с; 459 JUnit случаев, platform packaging и 22 JMH benchmarks. XML — `point-full-results/`, JSON — `point-jmh.json`.

APOINT: `point-initial.log`, `point-unit.log`, `point-device.log`, `point-targeted.log` (IR + GPU + platform packaging), `point-runtime-initial.log` (480 чанков и floodedness fallback), `point-full.log`, `point-full-results/`, `point-full-summary.json`.

Certified corners: `certified-library.log`, `certified-components.log`, `certified-corners.log`, `certified-runtime.log`, `certified-native-parity.log`, `certified-targeted.log`, `certified-packaging-parity.log`. Предыдущий общий прогон — `certified-corners-full.log`: BUILD SUCCESSFUL за 11 мин, 472 JUnit случая (432 passed, 40 skipped, 0 failures/errors), обе platform packaging smoke и 28 JMH benchmarks. Независимая копия XML — `certified-corners-full-results/`, сводка — `certified-corners-full-summary.json`, JSON JMH — `certified-corners-jmh.json`.

Certified blocks: `certified-block-compile.log`, `certified-block-unit.log`, `certified-block-native.log`, `certified-block-targeted.log` (IR/worldgen/packaging). Предыдущий общий прогон — `certified-block-full.log`: BUILD SUCCESSFUL за 11 мин 20 с, 486 JUnit случаев (446 passed, 40 skipped, 0 failures/errors), обе platform packaging smoke и 30 JMH benchmarks. XML — `certified-block-full-results/`, сводка — `certified-block-full-summary.json`. Исправленная interpolation JMH-пара — `certified-block-interpolation-jmh.log` (BUILD SUCCESSFUL за 23 с); итоговые метрики — `certified-block-jmh.json`.

Climate/biome: `climate-compile.log`, `climate-unit.log`, `climate-native.log`, `climate-compat.log`. Последний полный запуск — `climate-full.log`: JUnit 509 случаев (469 passed, 40 skipped, 0 failures/errors), четыре JMH benchmark завершены. Общая команда закончилась BUILD FAILED за 7 мин 1 с из-за повторного имени локальной переменной в packaged smoke; после исправления packaging прошла для Fabric и NeoForge (`climate-packaging.log`, BUILD SUCCESSFUL за 3 с). Ошибочный лог сохранён. XML — `climate-full-results/`, сводка — `climate-full-summary.json`, JMH — `climate-jmh.json` и `climate-jmh.init.gradle`.

GPU surface: `surface-section-unit-4.log`, `surface-build-compile-5.log`, `surface-native-2.log`, `surface-native-palettes.log`, `surface-targeted.log`, `surface-production.log`. Первые standalone whole-chunk прогоны завершали JUnit, но зависали при выходе JVM до завершения асинхронного device close; после явного ожидания закрытия в test harness `surface-close-retry.log` завершился BUILD SUCCESSFUL. Полный зелёный запуск и обе packaging smoke — `surface-full.log`, XML `surface-full-results/junit/`, сводка `surface-full-summary.json`. Дополнительный native compat и четыре JMH — `surface-compat-jmh.log`, XML `surface-compat-results/junit/`, JSON `surface-jmh.json`.
