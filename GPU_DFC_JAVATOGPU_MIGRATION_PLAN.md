# План миграции GPU DFC на JavaToGpu

Дата: 19 ноября 2026. Статус: подключён JavaToGpu v0.3.0; opt-in backend исполняет production flat/hoist/bhoist, shared/per-chunk FP64 corners, full/sparse FP64 block decisions, certified bookkeeping, packing/heightmaps, aquifer metadata/terrain и APOINT surface walks/statuses. Перенесены certified FP32 corners, BLOCK/VEIN и FP64 recheck, climate sampling/biome search, четыре GPU surface entries и поддерживаемые cellular extern samplers. Независимый `GpuGraphPlanner` строит layouts; Java backend больше не создаёт `ClEmitter`, ручные программы и legacy noise buffers. Default пока `manual`; широкая приёмка платформ, datapacks, холодной сборки и GPU throughput ещё необходима. Результаты и оставшийся объём — в `GPU_DFC_JAVATOGPU_STATUS.md`.

Основание: Generator Accelerator 2, commit `fadbc749`; целевой JavaToGpu — тег `v0.3.0`, commit `b41f961efb4bd1a125df77c68bdac641ecf78d6c`.
Приложенный `H:/Java Projects/JavaToGpu/docs/AGENTS.md` использован как техническое руководство по интеграции. Его примеры и рекомендации не являются отдельными поручениями на изменение проекта.
Дополнительно проверены `docs/USER_GUIDE.md` и исходники `AsmJit`, `ClProgram`, `OpenClEmitter`, `OptimizeOptions` в JavaToGpu.
Три ограничения предыдущей версии устранены в коде v0.3.0: доступны `@Private`, `Gpu.atomicCmpxchg`, `KernelAbi.localMemoryBytes()` и `ClProgram.constantBytes()`. API проверен по исходникам и тестами GA2, включая реальное устройство.
Координаты зависимостей: `com.github.Team-Argentum.JavaToGpu:<модуль>:v0.3.0`. Артефакты JitPack разрешены и включены в оба platform jar.

## 1. Рекомендуемое решение

Использовать JavaToGpu как компилятор для существующего GPU-рантайма GA2:

```text
DensityFunction / модифицированные density functions
    → существующие Compiler / IrBuilder / BytecodeLifter
    → существующие Node / INode / ProgramSet
    → план вычислений, таблиц и контекстов GA2
    → сгенерированные static-методы в ASM ClassNode + библиотека Java device-функций
    → AsmJit → IR JavaToGpu → Optimizer → OpenClEmitter.program
    → ClProgram: source + buildOptions + requiredFeatures + ABI
    → существующие ProgramCache / ClApi / GpuDevice / GpuWorldgen
```

GA2 продолжает отвечать за семантику Minecraft, выбор вычислений, кэширование регионов, очереди, события, память GPU и CPU fallback. JavaToGpu отвечает за преобразование ограниченного Java-байткода в OpenCL C.

Для динамического графа роутера подходит `frontend-asm` / `AsmJit`. Gradle-плагин JavaToGpu, weaver и `frontend-java` для этого пути не требуются. Они добавили бы требования Java 25, тогда как GA2 собирается и работает на Java 21.

Существующий `dfc.codegen.Emitter` нельзя просто передать в JavaToGpu: он генерирует экземплярные методы с объектами `FunctionContext`, `NoiseSpec`, `DensityFunction`, полями и виртуальными вызовами. Нужен отдельный GPU-генератор static-методов с примитивными параметрами. Переиспользуются DFC IR и правила вычисления.

## 2. Что обнаружено в текущей реализации

Таблица фиксирует состояние до начала реализации; выполненные изменения описаны в отчете о статусе. Пути Java ниже указаны относительно `common/src/main/java/dev/denismasterherobrine/generatoraccelerator2/`, тесты — относительно соответствующего пакета в `fabric/src/test/java/`.

| Компонент | Текущее назначение | Что требуется |
|---|---|---|
| `dfc/pipeline/Compiler`, `dfc/ir`, `dfc/analysis`, `dfc/lift` | Построение графа, анализ координат и маркеров, поддержка модифицированных функций | Сохранить входной контракт; использовать для нового GPU-пути |
| `gpu/codegen/ClEmitter.java`, 4082 строки | Граф → строки CL, шумы, сплайны, aquifer, veins, climate, packing, certified FP32 и recheck | Разделить планирование, Java device-код и ASM-генерацию |
| `gpu/runtime/GpuWorldgen.java`, 3493 строки | Создание генератора, чтение его метаданных, сборка программ, ручные индексы аргументов и запуск | Получать независимый результат компиляции и привязывать аргументы по ABI |
| `gpu/runtime/ProgramParts.java` | Поиск и удаление ядер регулярным выражением в CL-тексте | Для нового пути формировать части по спискам entry points и ABI |
| `gpu/runtime/ProgramCache.java` | Бинарный кэш по исходнику, опциям, устройству и драйверу; сборка частей через worker-процессы | Сохранить механизм; передавать опции и метаданные каждой новой части |
| `gpu/cl/ClLoader.java`, `common/build.gradle` | Изоляция LWJGL, вложенные библиотеки и natives для клиента и dedicated server | Сохранить; отдельно упаковать JavaToGpu и исключить конфликт ASM |
| `gpu/surface/SurfaceSpec.java`, 1066 строк | Дописывает CL к программе DFC, использует ее `Ctx`, шумы, RNG и таблицы | Перенести зависимый GPU surface в отдельную единицу JavaToGpu |
| `dfc/runtime/ExternSamplers.java`, `compat/lithostitched/*` | GPU-формы сторонних шумов и регистрация CL-фрагментов | Заменить CL-фрагменты Java device-функциями и явными данными |
| `gpu/runtime/SelfTest.java` | Арифметический CL-тест устройства и проверка чанков перед включением GPU | Проверять арифметику через новый компилятор, сохранить проверку чанков |
| `GpuRuntimeTest`, `GpuReleaseTest`, `GpuBuildBench` | Проверки настоящего production-пути | Расширить выбором генератора и использовать для приемки |
| `ClGen`, часть `GpuProbe` / `GpuCompileBench` / `GpuPipelineBench` | Отдельный тестовый CL-генератор и экспериментальный путь | Привязать сравнения к production-пути; результаты старого прототипа недостаточны для приемки |

### Границы миграции

Цель — заменить ручное формирование CL в GPU DFC и связанных вычислениях, находящихся в `ClEmitter`: шумы, интерполяцию, aquifer, veins, climate/biomes, packing и recheck. GPU surface включен как технически связанная зависимость: сейчас он не является независимым потребителем DFC.

CPU DFC, CPU worldgen, mixin-интеграции и поддерживаемые форматы графа сохраняются. GPU lighting (`gpu/light/LightProgram`) — отдельная задача и в эту миграцию не входит.

Существующие ограничения поддержки сохраняются явно. Например, `Node.EndIslands` сейчас отклоняется GPU-генератором; миграция сама по себе не означает добавление GPU-поддержки End islands. Неподдерживаемые роутеры, blending и состояния продолжают направляться в CPU-путь согласно действующим проверкам GA2.

## 3. Контракты, которые нужно решить до массового переноса

### 3.1. ABI и запуск

`ClProgram` — обязательная часть интеграции, одного `source()` недостаточно:

- Каждый Java-массив всегда раскрывается в `BUFFER` и следующий за ним `LENGTH` типа `int`, даже если `.length` не читается. Существующие числовые позиции `cl.argMem/argInt/argLong` нельзя сохранить без адаптации.
- Длины задаются в элементах соответствующего типа. Для pooled-буферов передавать логическую длину, отдельно хранить выделенную емкость. JavaToGpu не вставляет проверки границ: доступ к хвосту предыдущего batch предотвращают индексы и явные проверки в сгенерированном коде.
- Сохранить тип, размер, адресное пространство и `reads/writes` каждого буфера. Несколько параметров могут ссылаться на один `cl_mem`.
- В RELEASE имя имеет вид `k<индекс функции>`: при наличии helper-функций даже первое ядро может называться `k1`. Сопоставление строить через `AsmJit.Kernel.function()`, затем `OptimizeResult.newIndexOf()`, затем `KernelAbi.function()`. Индексы до и после оптимизации могут различаться; порядок ядер не заменяет это сопоставление.
- `reqdWorkGroup()` определяет допустимый local size. При округлении global size нужны проверки границ. Перед барьерами все work-items группы должны сохранять согласованный поток управления: ранний `return` отдельных lanes дает `GPU0130` и недопустим для packing.
- Учитывать `ClProgram.buildOptions()` каждой части и `requiredFeatures()`. Проверки устройства сейчас недостаточны для полного контракта JavaToGpu: `ClDeviceInfo` содержит FP64, но не все сведения о FP32 divide/sqrt, local/constant memory и допустимых размерах групп.
- До `clBuildProgram` сравнивать `KernelAbi.localMemoryBytes()` каждого ядра с `CL_DEVICE_LOCAL_MEM_SIZE`, а `ClProgram.constantBytes()` части программы — с `CL_DEVICE_MAX_CONSTANT_BUFFER_SIZE`. v0.3.0 считает размеры по ABI, включая размер `float3` 16 байт и дедупликацию одинаковых таблиц. Проверки `RT-D04` внутри `GpuContext` при использовании GA2 `ClApi` не выполняются: проверку и понятную причину отказа реализовать в GA2. После сборки учитывать также сообщенный драйвером фактический расход local memory ядра.
- Пределы количества/размера аргументов и private/local memory проверить на реальных устройствах. Развернутый `Ctx` увеличит параметры device-функций.

Нужен подготовленный план привязки аргументов: ABI анализируется при компиляции, повторный запуск использует готовые позиции и типы. Отражение, карты имен и создание описателей не должны добавляться в цикл запуска чанков.

### 3.2. Замена `Ctx`

Текущий C `Ctx` содержит указатели на global-буферы, приватные массивы memo, координаты, параметры интерполяции и изменяемые флаги. `@Struct` JavaToGpu имеет value-семантику и не допускает массивов или указателей внутри. Прямой перенос `Ctx` в Java-класс не поддерживается.

Предлагаемое представление:

- Global-буферы и их смещения передаются явными параметрами. Для `int/long/float/double` допустимы также `Global*Ptr.of(array, base)` и параметры device-функций с такими указателями. Для прежних `uchar` использовать `byte[]` и базовые индексы: byte-pointer API отсутствует.
- Координаты и малые группы скаляров — отдельные параметры либо небольшие value-struct. Изменяемые результаты возвращаются явно.
- Memo, метки готовности и scratch — private-массивы константного для данной компиляции размера в ядре; соответствующие параметры helper-функций помечаются `@Private`. v0.3.0 передает массив по ссылке как `__private T*` с длиной: записи helper видны вызывающему, `.length` доступен. При генерации ASM записывать invisible parameter annotation `Lcom/sixik/gpu/api/annotations/Private;` через `visitParameterAnnotation(parameterIndex, descriptor, false)`.
- Для local-массивов аннотировать параметры helper-функций `@Local`; пространство параметра не выводится автоматически из места вызова. Проверить отдельным тестом передачу массива из packing-ядра.
- `@Private` допустим только у параметра-массива device-функции. У параметра ядра, скаляра или вместе с `@Local`/`@Global` это `GPU0123`; несовпадение пространства массива и параметра остается `GPU0121`.
- Пара `(value, error)` certified FP32 может быть value-struct; битовые причины recheck возвращаются отдельно либо в том же результате. Нельзя рассчитывать на изменение переданной struct по ссылке.
- Сначала использовать существующие раскладки `perm/oi/od/of`, регионов и batch. Новые структуры и размещение scratch менять только после проверки ресурсов и времени выполнения.

### 3.3. Точность

- Для FP64 использовать `compilationProperties = "exact=true;opt=2"`, без разрешающих изменение арифметики флагов `fp`. Пары свойств разделяются точкой с запятой; запятые разделяют значения внутри одного свойства, например `fp=contract,native`.
- Сохранить порядок операций, ленивые ветви MUL/MIN/MAX, диапазоны RangeChoice, NaN, знак нуля, JVM-семантику сравнений, сдвигов, переполнения и float/double → int.
- Интерполяция в cell fill и чтение интерполятора в vein-контексте имеют разный порядок операций. Это отдельные device-функции.
- `byte` на JVM знаковый: чтения прежних CL `uchar` требуют `& 255`; `char` подходит для `ushort` при сохранении 16-битного формата. Не менять размер выходных буферов ради удобства.
- Явные `Math.fma`, необходимые float-float алгоритму и оценке ошибки, сохранить как явные вызовы. `fp=contract` не включать.
- `exact=true` для certified-ядра проверяет точность его Java-арифметики. Равенство окончательных блоков FP64-эталону по-прежнему обеспечивают оценки погрешности, консервативные решения и recheck.
- Возможности и точность устройства проверять в GA2: при использовании собственного `ClApi` проверки `GpuContext` автоматически не выполняются.

### 3.4. Данные и детерминизм

Сохранять `Node/INode` как предметный IR GA2. Маркеры `FLAT_CACHE`, `CACHE_2D`, `CACHE_ONCE`, `CACHE_ALL_IN_CELL`, `INTERPOLATED`, области memo и правила hoisting определяются контекстом вычисления GA2.

Малые конфигурационные значения можно передавать через `Bindings.constant`. Большие/seed-зависимые таблицы сначала оставить global-буферами. `Bindings.table` размещает данные в `__constant` и ограничен памятью устройства; перевод всех перестановок и octave-таблиц в него недопустим без измерений.

Генерируемые имена, порядок обхода графа, функций, entries, таблиц и bindings должны быть стабильными. Не использовать счетчики запусков, identity hash или номер регистрации extern sampler как устойчивую идентичность компиляции. Сторонние samplers получают локальные стабильные номера в плане компиляции.

Разделять исходный `AsmJit.moduleId()` и результат выбранного уровня оптимизации. Ограничение времени может понизить `opt`; фактический уровень брать из `OptimizeResult.level()`. Кэш промежуточных/компиляторных артефактов должен учитывать исходный moduleId, фактический уровень, версию компилятора и настройки выпуска. Бинарный кэш GA2 уже учитывает итоговый CL, опции и драйвер, поэтому его можно сохранить. `moduleId` сам по себе не заменяет ключ бинарного кэша.

### 3.5. Библиотека device-функций

Фиксированные алгоритмы писать обычными статическими Java-методами с `@DeviceFunction`, собранными под Java 21. Генератор ASM отвечает за динамический граф, размеры scratch, специализацию и entry points.

Соблюдать контракт `AsmJit`: только поддерживаемые типы, естественные циклы, отсутствие рекурсии и объектов Minecraft; операнды перед переходами сохранять в локали. Слоты локалей должны иметь согласованные типы. Можно включить `synthesizeLvt(true)` для всех единиц: методы библиотеки с собственной LVT сохраняют ее. Генерируемые ClassNode не требуется сериализовать или загружать как JVM-классы.

Аннотации читаются и у сгенерированных методов ClassNode. Для memo/helpers, которым требуется запрет встраивания, записывать `@DeviceFunction(inline = InlinePolicy.NEVER)` через ASM с enum-значением аннотации; frontend передает эту политику в выпуск `noinline`. Измерениями проверить влияние на private scratch и давление на регистры.

Для вызова сгенерированных корней из статической библиотеки применять `@Extern` / `Links.redirect` с одинаковыми дескрипторами. Это связь Java device-функций, а не механизм подстановки произвольного CL-текста. ClassSource должен читать фактические упакованные классы библиотеки после remap/shadow, что отдельно проверяется на Fabric и NeoForge.

### 3.6. Контракты JavaToGpu v0.3.0 и их приемка в GA2

Необходимые расширения доступны в целевой версии; ожидание изменений API снято. До массового переноса проверить их через компилятор и рантайм GA2. Наличие реализации и тестов в JavaToGpu не заменяет эту интеграционную приемку.

| API v0.3.0 | Для чего нужен в GA2 | Условие готовности интеграции |
|---|---|---|
| `@Private` у параметра-массива device-функции | Memo, ready flags и scratch между ядром и helper-функциями | Private → private, изменение массива и чтение `.length` работают; выпускается `__private T*`. Негативные случаи сохраняют `GPU0121` и `GPU0123` |
| `Gpu.atomicCmpxchg(ptr, expected, value)` для Global/Local Int/Long Ptr | Recheck-флаги и CAS-вставка `cmpxchg(&key[slot], -1, s)` в local hash table GPU surface | CAS возвращает прежнее значение, записывает только при совпадении; конкурентный тест вставки, барьеров и флагов проходит. Проверены нужные GA2 типы и адресные пространства |
| `KernelAbi.localMemoryBytes()` и `ClProgram.constantBytes()` | Проверка ресурсов в GA2 при использовании собственного `ClApi` | Артефакт GA2 переносит оба значения; корректный случай принимается, превышение local/constant memory отклоняется до `clBuildProgram`; учтены ABI и дедупликация таблиц |

Основной перенос recheck сохраняет операцию CAS: `Gpu.atomicCmpxchg(GlobalIntPtr.of(flags, i), 0, 1) == 0`. Для local hash table surface используется `LocalIntPtr` и условная вставка через тот же API. В OpenCL для int выпускается `atomic_cmpxchg`, для long — `atom_cmpxchg`; 64-битный CAS требует `cl_khr_int64_base_atomics`, расширенные 64-битные атомики для него не требуются. Feature checks собственного рантайма должны учитывать именно необходимые операции и расширения.

`atomic_inc` на счетчиках заменяется на `atomicAdd(p, 1)` с использованием возвращенного прежнего значения. Для флагов, которые между сбросом и завершением стадии только переходят `0 → 1`, допустим также `atomicXchg(p, 1) == 0`; это необязательная замена после проверки инварианта. Для хэш-таблицы surface она не подходит. Переполнение счетчиков и порядок reset/очередей проверяются отдельно.

Перенос private scratch и CAS-пути surface можно выполнять на v0.3.0 после прототипа этапа 1. Обход через global scratch или монолитное тело ядра не требуется как целевая архитектура.

## 4. Предлагаемое разделение кода

Разделение ниже целевое. Реализованы `JavaToGpuCompiler`, `KernelBindings`, `JavaToGpuProgram`, `GpuNoiseTables`, часть `GpuJavaEmitter` и `gpu/kernel`; `JavaToGpuFlatProgram` интегрирует первую перенесённую стадию. Метаданные полного графа еще предстоит выделить. Выход компилятора — `JavaToGpuCompiler.Artifact`, дальнейшее расширение до набора частей отражено как `GpuProgramArtifact`.

| Компонент | Ответственность |
|---|---|
| `GpuGraphPlan` | Roots, режимы вычисления, маркеры, hoisting, memo/scratch, поддерживаемые возможности |
| `GpuTables` / `GpuLayout` | Стабильная упаковка таблиц, форматы блоков/sections, индексы и размеры; замена зависимости от констант `ClEmitter` |
| `GpuJavaEmitter` | `Node/INode` → static-методы ASM, позиции диагностик по узлам графа |
| `gpu/kernel/*` | Java-библиотека шумов, spline, интерполяции, beardifier, RNG, aquifer, veins, biomes, packing и certified math |
| `JavaToGpuCompiler` | ClassSource/Bindings/Links, `AsmJit`, оптимизация, валидация, выпуск `ClProgram` |
| `GpuProgramArtifact` | Набор частей с CL, опциями, ABI, расходом local/constant memory, хэшами, метаданными графа, диагностикой и фактическим `opt` |
| `KernelBindings` | Проверенная при подготовке раскладка аргументов, длины и привязка к существующему `ClApi` |

Артефакт не должен удерживать RandomState, ClassNode, полные IR и ClassLoader после завершения подготовки без необходимости. Диагностические дампы хранить только при включенном режиме отладки. Владение samplers и таблицами согласовать с существующим временем жизни `ProgramSet` и мира.

## 5. Этапы миграции

Ниже сохранена исходная последовательность и критерии этапов. Код стадий 1–6 уже перенесён, включая независимое планирование и удаление ручной программы из Java backend. Оставшаяся работа относится к широкой приёмке, измерениям и последующему выбору default/удалению manual backend; актуальные результаты приведены в отчёте о статусе.

### Этап 0. Зафиксировать эталон и покрытие

1. Составить матрицу текущих режимов: `fp64` / `auto`, aquifer/veins, hoisting, региональные и per-chunk corners, биомы, surface, `CACHE_2D` WALK/FLOODED, extern samplers и модификации beardifier.
2. Снять результаты production `GpuRuntimeTest`, включая `certifiedBounds` и решения на границе ошибки; сохранить семена, координаты, settings и datapacks.
3. Снять холодную сборку, прогретый бинарный кэш, время подготовки dimension/surface, время отдельных стадий, чанки/с, VRAM и удерживаемую память после закрытия мира.
4. Выделить пользовательские datapacks/модпаки в воспроизводимые фикстуры. Отсутствующий набор пометить как непроверенный, а не считать автоматически покрытым.

Результат: воспроизводимый baseline, список поддерживаемых и отклоняемых случаев, команды сравнения.

### Этап 1. Зависимости и прототип совместимости

1. Закрепить `com.github.Team-Argentum.JavaToGpu:<модуль>:v0.3.0` для `frontend-asm`, `codegen-opencl`, `ir-optimizer` и необходимого `api`; транзитивные `ir/frontend-common` проверить по dependency graph. Проверить разрешение артефактов JitPack; если сборки тега еще нет, инициировать ее для `Team-Argentum/JavaToGpu:v0.3.0` и проверить итоговую публикацию перед продолжением сборки GA2.
2. Подключить `ir-interpreter` только в тесты Java 21. Не включать Java 25 `test-support`.
3. Расширить ограниченный content-filter JitPack в корневом `build.gradle`: сейчас он разрешает только группу MixinSquared.
4. Исключить транзитивный `org.ow2.asm` JavaToGpu из поставки и использовать ASM загрузчика 9.7+. Деревья ASM нужны в compile classpath; упаковку JavaToGpu проверить в обоих platform jars. Не переносить случайно Java 25-модули.
5. Не подключать `runtime`, `runtime-opencl-ffm` или `runtime-opencl-lwjgl`: OpenCL уже запускает GA2. Новые LWJGL/natives для этого не нужны.
6. Проверить отдельными маленькими ядрами: обязательный BUFFER+LENGTH, private scratch в `@Private` helper с invisible parameter annotation на ClassNode, local-массив в `@Local` helper, scalar-struct результат, global/local атомики и `atomicCmpxchg`, CAS-вставку surface, барьеры и local memory packing, unsigned bytes, FP64 и явный FMA. Проверить `localMemoryBytes()`/`constantBytes()` и отказ при превышении local/constant memory до сборки драйвером.
7. Прогнать настоящий путь `AsmJit → Optimizer → ClProgram → ProgramCache → ClApi`, включая загрузку из бинарного кэша и клиент/dedicated server.

Критерий перехода: v0.3.0 разрешается из выбранного репозитория, контракты раздела 3.6 приняты интеграционными тестами; ключевые конструкции работают на Java 21 и ASM загрузчиков. Дополнительные пробелы воспроизводить минимальным примером до переноса зависящего блока.

### Этап 2. Выделить метаданные и границу генератора

1. Выполнено: `GpuGraphPlanner` независимо строит marker/root/hoist layouts, per-chunk policies, CACHE_2D и climate column metadata. Primitive tables подготавливаются Java stages.
2. Выполнено: `GpuWorldgen.gen` хранит общий `GpuGraphPlanner.Plan`; `GpuBlockPlan`, `GpuPointPlan` и `GpuClimatePlan` создаются из него. `ClEmitter.plan()` использует тот же анализ только для manual backend и сравнительных fixtures.
3. Добавлен временный выбор `generatoraccelerator2.gpu.codegen=manual|javatogpu` (default `manual`). Java backend исполняет все перенесённые стадии без ручной программы и `perm/oi/od/of`. Certified preflight использует Java lowering с переходом на Java FP64 при неподдержанном входе; пустые flat/hoist producers заменены queue events. Роутеры без interpolated roots по-прежнему отклоняются.
4. Реализовать ABI binder, сопоставление логических имен, feature checks и проверку `localMemoryBytes()`/`constantBytes()` до `clBuildProgram` каждой части. Расширить `ClDeviceInfo/ClApi/LwjglCl` необходимыми запросами пределов памяти, возможностей и типами аргументов; по возможности сохранить int/long параметры текущего launch API.
5. Для нового пути компилировать части по наборам entries, сохранив смысл текущих групп: общие стадии, corners/blocks, recheck, climate/biome, surface. Начальная реализация — отдельная `AsmJit.Unit` с entries каждой части; стоимость повторного анализа измерить. Между частями переиспользовать кэш байтов классов поверх `ClassSource.of(loader)`, учитывая время жизни загрузчика. Это сокращает чтение ресурсов, но не устраняет повторный разбор функций frontend.
6. Каждая часть имеет собственные ABI, имена и build options. Адаптировать `ProgramCache.start` и передачу опций в worker, если они различаются. Сохранить параллельную сборку и позднее включение surface.

Критерий перехода: старый production-путь работает через новую границу с прежними результатами и механизмом кэширования.

### Этап 3. FP64: граф и основные стадии DFC

1. Реализовать lowering арифметики `Node/INode`, ветвлений, RangeChoice, преобразований и whitelist статических вызовов. Вызовы Minecraft `Mth` понижать в проверенные Java helpers/интринсики, без переноса всего класса Minecraft во frontend.
2. Перенести Improved/Perlin/Normal/Blended noise, spline, lerp, memo и поддерживаемые маркеры. Для spline использовать DAG функций либо ограниченный явный стек, без рекурсивного GPU-вызова.
3. Перенести `flat`, `hoist`, `corner`, `corner_pc`, `bhoist`, point roots и контексты FLAT/HOIST/CORNER/BLOCK/VEIN/APOINT/XZBLOCK.
4. Проверить разделяемые границы регионов, y-зависимые flat cache, per-chunk beardifier и разные порядки интерполяции.

Критерий перехода: значения проверенных корней и промежуточных буферов совпадают с JVM и прежним FP64-путем побитово. Частичный backend пока используется в адресных тестах.

### Этап 4. Полный FP64 worldgen и совместимость

1. Перенести предварительные уровни поверхности, aquifer status/levels, CACHE_2D WALK/FLOODED и флаги конфликтов, RNG, ore veins и финальные block decisions.
2. Перенести climate/biome search, обработку ties и handed lookups; сохранить TerraBlender region trees и Lithostitched climate targets.
3. Перенести packing, heightmaps, marks и terrain buffers. Сохранить размер и порядок section storage, palette/meta, byte output и fluid-update flags.
4. Перенести поддерживаемые enhanced beardifier adaptations, глобальный fluid picker, liquid regions и canonical block IDs.
5. Вместо `ExternSamplers.addGpuSource/gpuSource` предоставить Java device-реализации уже поддерживаемых `GpuForm`: FastNoise cellular и Lithostitched cellular. Сохранить проверку GPU-ответов против живого sampler и управление временем жизни.
6. Перенести арифметический `SelfTest` на JavaToGpu. Проверять тот же путь кодогенерации, который исполняет новые ядра.

Критерий перехода: полный noise/biome FP64-результат совпадает с CPU и прежним backend; непокрытые возможности дают явную причину CPU fallback. Окончательное переключение ждет certified и surface.

### Этап 5. Certified FP32 и double recheck

1. Перенести float-float арифметику, noise lattice, `(value,error)` и все причины неопределенности, сохранив явный FMA и округления.
2. Добавить certified lowering графа, corners, spline, density, aquifer и veins.
3. Перенести `corner32`, `corner32_pc`, `block32`, zeroing, атомарные списки/счетчики и `recheck_mark/corners/blocks`. Счетчики используют `atomicAdd`, флаги захвата — `atomicCmpxchg`; необязательная замена однонаправленных флагов на `atomicXchg` описана в разделе 3.6.
4. Сохранить ограничения емкостей списков и поведение при переполнении, очередность reset, синхронизацию с side queue и отказ от использования недостоверного float-решения.
5. Выполнить `certifiedBounds` и тесты решений вблизи границы ошибки; расширить их сравнением нового и старого backend.

Критерий перехода: ни одного нарушения оценки ошибки и ни одного различия конечного результата относительно FP64/CPU; все сомнительные решения покрыты recheck. Измерены доля recheck, размер scratch и spill.

### Этап 6. Развязать и перенести GPU surface

1. Сохранить CPU-разбор правил и `surface.compile.Ir` как вход. Заменить формирование строк условий и правил ASM-методами.
2. Перенести fixed helpers поверхности, positional RNG, noise predicates, biome/temperature lookup и упаковку в Java device-библиотеку. Хэш-таблица упаковки использует `Gpu.atomicCmpxchg(LocalIntPtr.of(key, slot), -1, state)`; безусловный Xchg нарушает условную вставку ключа.
3. Собирать `sunpack/sbuild/spack/sheights` отдельной единицей JavaToGpu с явными буферами и общей библиотекой шумов. Вызовы динамически сгенерированных правил связывать через Links при необходимости.
4. Перенести поддерживаемые extern conditions/rules; отсутствие поддержки отдельной функции не должно молча расширять CPU fallback относительно baseline.
5. Удалить связь `ClEmitter.extra → SurfaceSpec.source`, сохранить совместные форматы таблиц и отложенную готовность surface-программы.

До окончания этапа старый backend остается доступен для полного GPU-конвейера. Временные ручные CL-компоненты должны быть явно отмечены; перенос только DFC expressions не считается завершением миграции всего связанного контура.

Критерий перехода: итоговая поверхность, palette/storage и heightmaps совпадают с CPU и существующим backend; новая surface-программа не зависит от старого CL `Ctx` и имен helper-функций.

### Этап 7. Приемка, производительность и включение

1. Прогнать матрицу CPU → JavaToGpu IR interpreter → новый GPU, а также сравнение со старым GPU на одних входах. Для больших миров интерпретатором проверять отдельные ядра/корни и небольшие ranges, полный конвейер — production GPU-тестами.
2. Проверить Fabric и NeoForge: клиент, dedicated server без LWJGL в classpath, упакованные remapped jars, поддерживаемые ОС и устройства с необходимыми возможностями.
3. Проверить отсутствие GPU/FP64, несовместимые функции, ошибки frontend/оптимизатора/драйвера, непригодный бинарный кэш, закрытие мира во время подготовки и освобождение частично созданных ресурсов.
4. Перевести benchmarks, использующие `ClGen`, на production artifacts либо четко отделить их как исторические эксперименты. Добавить JMH для стоимости планирования/ASM/frontend/binder там, где микроизмерение полезно; GPU throughput измерять существующим сквозным harness.
5. Настроить размер функций, inline policy, число частей и уровень оптимизации по измерениям. При прямом вызове Optimizer задавать `withTimeBudget(jit.remaining(options))`; стандартный бюджет — 2 секунды. Превышение frontend-бюджета дает предупреждение, оптимизатор может понизить уровень. Каждый вызов AsmJit создает отдельный DeepStack-поток с резервом стека 512 МБ виртуальной памяти: ограничивать одновременное число компиляций, измерять фактическую память и выполнять подготовку вне main server thread.
6. Предлагаемый ориентир до переключения: ноль расхождений; медианный прогретый throughput не хуже baseline более чем на 5%; холодная готовность dimension/surface не хуже более чем на 10%. Проверить разброс и закрепить итоговые пороги по baseline, отдельно для больших datapacks.
7. После прохождения приемки сделать JavaToGpu default, сохранив временный ручной rollback на период стабилизации. В тестах требовать фактическое исполнение выбранного backend: CPU/старый backend не должны скрывать отказ нового.

Критерий перехода: отчет с командами, устройствами, datapacks, различиями, временем сборки/исполнения и памятью. Непроверенные платформы обозначены явно.

### Этап 8. Удаление старого генератора

1. Удалить `ClEmitter` после переноса всех потребителей его полей, констант и helpers.
2. Удалить CL-фрагменты из DFC/surface/extern samplers и старый путь разделения нового исходника через regex. `ProgramParts` удалить только после проверки остальных потребителей.
3. Удалить временный manual backend и дублирующий тестовый генератор либо вынести исторические эксперименты из актуальной приемки.
4. Обновить документацию диагностики, зависимостей, настройки и воспроизведения проблем.

Критерий завершения: production GPU DFC и зависимый surface получают CL только из JavaToGpu; сохранены поддержка, точность и производительность в принятой матрице. GPU light остается отдельным компонентом.

## 6. Проверки и диагностика

### Без устройства

- Lowering каждого семейства узлов, ленивые ветви и граничные значения чисел; сравнение исходного и оптимизированного IR с JVM-эталоном.
- Семантика всех маркеров по контекстам, порядок интерполяции, reset memo и scratch, unsigned byte/char, RNG и overflow.
- ABI binder: позиции, типы, длины, aliases, отличия частей и RELEASE-имена ядер; фиктивный ClApi проверяет фактические установки аргументов.
- Контракты v0.3.0: private/local-массивы в helpers, invisible `@Private` и аннотации inline на ClassNode, обязательный LENGTH даже без `.length`, параметры `Global*Ptr`, CAS в интерпретаторе и метаданные local/constant memory. Проверить `GPU0121`/`GPU0123` и размер `float3`/дедупликацию таблиц.
- Повторная компиляция одинакового плана в отдельных JVM дает одинаковый `moduleId`, таблицы и CL при фиксированных настройках/уровне оптимизации. Отдельно проверить влияние bindings и локальной нумерации externs.
- Ошибки сгенерированного байткода, unsupported узлы и корректное освобождение результатов незавершенной подготовки.

### На устройстве

- `GpuRuntimeTest`: `fp64` и `auto`, промежуточные буферы и окончательные блоки, биомы, surface, heightmaps и fluid marks.
- `certifiedBounds` и тесты изменения плотности в пределах оценки ошибки; отрицательные координаты, границы ячеек/регионов, octave wrap, большие координаты и граница мира.
- `GpuReleaseTest`: повторное открытие миров, отсутствие удержания registries/samplers/IR и утечек GPU-объектов.
- `GpuBuildBench`: parts on/off, холодная сборка под нагрузкой, прогретый кэш, worker failures и время до включения surface.
- Атомики: единственная регистрация recheck-флага через CAS (и Xchg при выборе такой замены), CAS-вставка одинаковых и конфликтующих ключей surface, local memory и барьеры при частично заполненных группах. Для long CAS отдельно проверить требование только базового 64-битного расширения, если такой путь используется.
- Минимум доступные NVIDIA/AMD/Intel с подходящими возможностями; неподдерживаемые устройства проверять на корректный отказ. Не считать запуск только на одном драйвере общей гарантией.

Команды существующей основы приемки, выполнять при реализации:

```powershell
.\gradlew.bat :fabric:test --tests '*DfcExactnessTest*' --tests '*SurfaceExactnessTest*' --no-configuration-cache
.\gradlew.bat :fabric:test --tests '*GpuRuntimeTest*' -Dga2.gpu=true --no-configuration-cache
.\gradlew.bat :fabric:test --tests '*GpuReleaseTest*' -Dga2.gpu=true --no-configuration-cache
.\gradlew.bat :fabric:test --tests '*GpuBuildBench*' -Dga2.gpu.build=true --no-configuration-cache
.\gradlew.bat :fabric:build :neoforge:build --no-configuration-cache
```

После появления переключателя backend команды GPU повторяются для `manual` и `javatogpu`. Для проверочных сборок задавать `$env:CI='true'`, чтобы не увеличивать `build_number.properties`. В PowerShell надёжно задавать GPU-флаги через `$env:JAVA_TOOL_OPTIONS='-Dga2.gpu=true'` (либо передавать `'-Dga2.gpu=true'` одной строкой).

Диагностика нового компилятора должна включать stage, logical kernel, router/root, идентификатор узла и исходную позицию через `visitSource/visitLineNumber` и `AsmJit.position`. Сохранять коды `GPU*`, `IR-*`, `CG-*`, журнал драйвера, фактический opt и причину fallback. Дамп CL, IR и ABI — по диагностическому флагу.

CPU fallback остается механизмом GA2: у динамических ядер `AsmJit` отсутствует `$jvm`-тело. IR-интерпретатор предназначен для тестов, а не для production-генерации чанков.

## 7. Следующие задачи

Провести приёмку этапа 7 на реальных модифицированных datapacks, других устройствах и ОС, dedicated server и NeoForge runtime. Отдельно измерить холодную подготовку, удерживаемую память и сквозной GPU throughput; существующие JMH измеряют JVM helpers и ABI, а не скорость GPU. По результатам решить, нужно ли объединять подготовку/владение общими primitive tables между стадиями. Default и удаление manual backend менять после этой приёмки; GPU lighting остаётся за пределами миграции.

Этот прототип должен подтвердить самый рискованный контракт — представление состояния и массивов — до переноса тысяч строк алгоритмов. После него можно закрепить новые интерфейсы и последовательно переносить конвейер.

Реализованы компилятор/ABI/runtime-интеграция, production arithmetic self-test и динамический lowering DFC DAG: арифметика, NormalNoise, BlendedNoise, nested splines, integer/lifter nodes и поддерживаемые static calls. Opt-in `-Dgeneratoraccelerator2.gpu.codegen=javatogpu` заменяет flat-cache fill, corner/block X/Z hoisting, shared/per-chunk FP64 corners с vanilla/enhanced beardifier, certified reset/corner-list construction и sparse FP64 corner rechecks. Перенесены full/sparse FP64 block decisions с отдельными BLOCK/VEIN callbacks через @Extern/Links, двумя порядками интерполяции, aquifer pressure/lazy barrier, positional ore RNG, liquid regions и enhanced override masks. Также перенесены packing/heightmaps, aquifer metadata reductions и terrain export для CPU surface/carvers. APOINT surface walks и aquifer statuses используют связанную Java library с тремя entries, private memo/reset policy для WALK, lazy FLOODED capture и bitwise conflicts, point flat-cache ranges и bounded positional RNG. Стадии обмениваются прежними region/batch buffers через ABI JavaToGpu, включая producer events между очередями. `GpuGraphPlan`/`GpuBlockPlan`/`GpuPointPlan` фиксируют раскладки, но исходное планирование пока выполняет `ClEmitter`.

Проверены raw/optimized IR, реальные OpenCL-запуски, точность 480 полных чанков в шести сценариях `fp64`/`auto`, соответствие terrain-снимков настоящему CPU NoiseChunk, независимая override-mask oracle и освобождение native-ресурсов. Актуальные результаты регрессии и JMH находятся в `GPU_DFC_JAVATOGPU_STATUS.md`. Перенесены certified corner32/corner32_pc и block32: float-float noise lattice, NormalNoise/BlendedNoise, spline slope/rounding bounds, lifted primitives, BLOCK/VEIN interpolation/error propagation, aquifer/ore comparison margins и прежние uncertainty masks. Kernel block32 имеет ABI 55, bounded CAS cell listing и диагностические value/bound/reason triples. Climate/biome сохраняет шесть параметров, long R-tree search, CPU tie resolution, TerraBlender region fallback, Lithostitched targets и handed lookup. GPU surface также перенесён: четыре kernel entries и ASM helpers правил/условий, lazy biome/noise caches, vanilla palette resize/CAS и прежние heightmaps. Java backend больше не вызывает SurfaceSpec.source и не добавляет surface noises к legacy noise tables. Сохранены отложенная публикация surface и CPU fallback для прежних исключений. Поддерживаемые extern samplers также перенесены: FNL Cellular (все режимы), Lithostitched Cellular без condition (2D/3D), raw-bit records в существующей float table и JavaToGpu preflight против live CPU sampler на 2048 точках. Проверены native CPU/manual parity, certified offsets/masks, rollback и 320 полных чанков на manual/javatogpu × fp64/auto. Следующие работы — выделение планировщика и широкая приёмка производительности/платформ. Полная миграция конвейера ещё не завершена.
