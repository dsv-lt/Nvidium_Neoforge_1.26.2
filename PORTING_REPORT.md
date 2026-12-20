# Отчёт о портировании Nvidium на NeoForge (Minecraft 26.2)

## 1. Исходная база и целевой стек

- **Апстрим:** `https://github.com/drouarb/nvidium`, ветка `26.2`, коммит `bda9ff4` (`0.4.4-beta6-26.2`, поддержка Sodium `0.9.2`).
- **Лицензия:** `LGPL-3.0-only` (файл `LICENSE.txt` сохранён без изменений и включается в релизный JAR).
- **Целевой загрузчик:** `NeoForge 26.2.0.95` (диапазон в метаданных `[26.2.0.0-beta,)`).
- **Целевой Sodium:** `net.caffeinemc:sodium-neoforge:0.9.4+mc26.2` (диапазон `[0.9.1,0.10)`).
- **Опциональный Iris:** `compileOnly` против `1.11.4+26.2-neoforge`, в `META-INF/neoforge.mods.toml` выставлен диапазон `[1.11.5,)` (соответствует ограничению совместимости в самом `sodium-neoforge 0.9.4`).
- **Платформа:** Java 25 (`LTS`, classfile major version `69`), Gradle `9.5.0`, `ModDevGradle 2.0.151`, Sponge Mixin `0.17.4+mixin.0.8.7`.

Перенос ядра рендерера (OpenGL mesh shader pipeline и GLSL-шейдеры) не потребовался: Minecraft `26.2` поставляется без обфускации, а официальный `sodium-neoforge 0.9.4+mc26.2` сохраняет те же классы и сигнатуры, что и Fabric-сборка.

## 2. Архитектура выполнения работ

Портирование выполнено по схеме «3 изолированных пишущих воркера + 1 независимый read-only верификатор»:

1. **`Build Toolchain Porter`** (`settings.gradle`, `gradle.properties`, `build.gradle`, `.gitignore`) — замена `fabric-loom` на `net.neoforged.moddev`, настройка Java 25 toolchain, `foojay-resolver-convention`, зависимостей NeoForge/Sodium/Iris и тестовой конфигурации JUnit 5 + ASM.
2. **`Loader Metadata Porter`** (`src/main/resources/**`, `NvidiumNeoForge.java`) — удаление `fabric.mod.json` и `nvidium.accesswidener`, добавление `META-INF/neoforge.mods.toml`, `META-INF/accesstransformer.cfg`, регистрация `minecraft.GpuDeviceAccessor` в `nvidium.mixins.json`, клиентская точка входа `@Mod(value = "nvidium", dist = Dist.CLIENT)`.
3. **`Java Runtime Porter`** (`Nvidium.java`, `NvidiumConfig.java`, `ConfigGuiBuilder.java`, `IrisCheck.java`, `GpuDeviceAccessor.java`, `MixinRenderSectionManager.java`, `MixinSodiumWorldRenderer.java`) — замена обращений к `FabricLoader`, защита OpenGL-бэкенда от Vulkan и обёрток `ValidationGpuDevice`, переход на `@ConfigEntryPointForge("nvidium")`.
4. **`QA & Bytecode Verifier`** — независимый read-only аудит полного диффа, собранного JAR, байткода всех 16 миксинов и качества автотестов.

## 3. Ключевые изменения и исправленные дефекты

### 3.1. Система сборки и окружение
- **Устранён OOM декомпилятора в WSL2 (3.8 GiB RAM):** встроенный Vineflower в `ModDevGradle` запускается с `-Xmx4096m`. В `build.gradle` добавлен опциональный флаг `-Pneoforge.disableRecompilation=true` (`neoForge.enable { disableRecompilation = ... }`), использующий бинарный патчинг вместо декомпиляции. Поведение по умолчанию для ПК с объёмом RAM > 4 GiB не изменено.
- **Убрано дублирование артефактов Sodium в `runtimeOnly`:** `sodium-neoforge-0.9.4+mc26.2.jar` уже содержит вложенный `sodium-neoforge-mod` через JarJar (`META-INF/jarjar/`). В `runtimeOnly` оставлен только `sodium-neoforge`, а `sodium-neoforge-mod` используется в `compileOnly` и `test*`. Артефакт `sodium-neoforge-api` намеренно не подключается во избежание JPMS split-package.
- **Удалён неиспользуемый плагин `maven-publish`**, добавлено включение `LICENSE.txt` в релизный JAR и передача `nvidium.builtJarPath` / `nvidium.expectedVersion` в задачу `test`.
- **`.gitignore`:** добавлен каталог `logs/`, создаваемый Log4j2 при запуске юнит-тестов.

### 3.2. Метаданные загрузчика и совместимость Sodium / Iris
- **Однократная регистрация GUI настроек Sodium:** сверка с `ConfigLoaderForge.collectConfigEntryPoints()` и `ConfigManager` показала, что регистрация одновременно через `[modproperties.nvidium] "sodium:config_api_user"` и через аннотацию `@ConfigEntryPointForge("nvidium")` приводит к `IllegalArgumentException` (дублирующийся `modId`). Используется только аннотация `@ConfigEntryPointForge("nvidium")` на `ConfigGuiBuilder`.
- **Согласование версии Iris:** `sodium-neoforge 0.9.4` помечает `iris (,1.11.5)` как `incompatible`. В `META-INF/neoforge.mods.toml` указан диапазон `[1.11.5,)` (на момент сборки на Modrinth для NeoForge `26.2` доступна `1.11.4`, поэтому `compileOnly` остаётся на `1.11.4` для проверки стабильного `IrisApi`).
- **Access Transformer:** `nvidium.accesswidener` заменён на `META-INF/accesstransformer.cfg` с правилом `public com.mojang.blaze3d.opengl.GlDevice`.
- **`nvidium.mixins.json`:** значение `compatibilityLevel` обновлено с `JAVA_17` на `JAVA_25` (соответствует major-версии `69` скомпилированных классов и поддерживается Sponge Mixin `0.17.4+mixin.0.8.7`).

### 3.3. Рантайм-адаптация и исправленные ошибки апстрима
- **`FMLLoader.getCurrent()` вместо `FabricLoader`:** в `Nvidium.java` и `IrisCheck.java` чтение метаданных выполняется через `FMLLoader.getCurrent().getLoadingModList()` (безопасно на ранней стадии миксинов до инициализации `ModList.get()`), с защитой от запуска вне FML (юнит-тесты). В `NvidiumConfig.java` используется `FMLPaths.CONFIGDIR.get()` с поддержкой переопределения `nvidium.configDir` для тестов, обработкой пустого/битого JSON и созданием родительских каталогов.
- **Защита от Vulkan-бэкенда и обёрток `GpuDevice`:** добавлен миксин `GpuDeviceAccessor` (`GpuDevice.backend`) и методы `Nvidium.isGlDevice(Object)` / `Nvidium.isGlBackendActive()`. При активном Vulkan или обёртке, не реализующей `GpuDeviceAccessor`, Nvidium не падает с `ClassCastException`, пишет однократное предупреждение и штатно отключается. В `MixinSodiumWorldRenderer.renderLayer` небезопасное цепочечное приведение заменено на проверку `instanceof` и добавлена проверка `renderer != null`.
- **Исправлен баг `MixinOptionFlag` из апстрима:** ранее статический инициализатор добавлял `NvidiumOptionFlags.REQUIRES_SHADER_RELOAD` в `OptionFlag.$VALUES` до создания экземпляра (элемент `null` в массиве и смещённый ordinal `6` вместо `5`). Заменено на `@Inject(method = "<clinit>", at = @At("TAIL"))` с последовательностью: создание `optionFlagCreator(...)`, сохранение в `NvidiumOptionFlags.REQUIRES_SHADER_RELOAD`, расширение `$VALUES` через `ArrayUtils.add`.
- **Исправлен жизненный цикл `MixinRenderSectionManager.destroy()`:** проверка `if (Nvidium.IS_ENABLED)` заменена на `if (renderer != null)`, что устраняет утечку `renderer` при переключении `IS_ENABLED` (`true -> false`) и исключение `IllegalStateException("Pipeline already destroyed")` при переходе `false -> true`. В `deleteSection` и `redirectDebug` добавлена проверка `renderer != null`.
- **Диагностика в `ConfigGuiBuilder`:** сообщение о принудительном отключении теперь различает активный не-OpenGL бэкенд и загруженные шейдеры Iris.
- **Удалён `remap = true` в `MixinRenderSectionManager.modifyVertexType`** (на NeoForge `26.2` код не обфусцирован, refmap отсутствует).

## 4. Автоматическая верификация (JUnit 5 + ASM)

Поскольку в WSL2 отсутствует проброс проприетарного расширения `GL_NV_mesh_shader`, разработан набор из 16 автоматических тестов в 5 классах (`src/test/java/me/cortex/nvidium/`). Тестовые зависимости (`JUnit 5`, `ASM`) изолированы в конфигурациях `test*` и не попадают в релизный JAR.

1. **`JarArtifactIntegrityTest` (5 тестов):**
   - Проверка `META-INF/MANIFEST.MF`, `LICENSE.txt` (`LGPL-3.0`), `META-INF/neoforge.mods.toml`, `META-INF/accesstransformer.cfg`, `nvidium.mixins.json` (`JAVA_25`), иконки `assets/nvidium/nvidium.png`, `en_us.json` и ровно 22 файлов шейдеров; отсутствие `fabric.mod.json`, `nvidium.accesswidener`, `org/junit/*`, `org/ow2/asm/*` и `*Test.class`.
   - Сканирование всех `.class`-файлов (включая прямой парсинг `CONSTANT_Utf8_info` в constant pool) и всех текстовых ресурсов на полное отсутствие `fabricmc`; проверка major-версии `69` (Java 25).
   - Проверка отсутствия JPMS split-package между Nvidium и `sodium-neoforge-mod:0.9.4+mc26.2`.
   - Проверка байткода `@Mod(value = "nvidium", dist = Dist.CLIENT)` и публичного конструктора без аргументов у `NvidiumNeoForge`.
2. **`NeoForgeMetadataAndConfigRegistrationTest` (2 теста):**
   - Парсинг `META-INF/neoforge.mods.toml` через `NightConfig TomlParser`, проверка отсутствия нераскрытых `${...}`, совпадения `version` с `project.version`, формата git-хеша `commit`, `buildtime`, `ordering`, диапазонов зависимостей и живая сверка диапазона `iris` с `incompatible`-правилом из `META-INF/neoforge.mods.toml` самого `sodium-neoforge-mod`.
   - Эмуляция двухпроходной загрузки `ConfigLoaderForge`: проверка, что `ConfigGuiBuilder` регистрируется ровно один раз (только через `@ConfigEntryPointForge("nvidium")`), реализует `ConfigEntryPoint` и имеет публичный конструктор без аргументов.
3. **`MixinTargetsAndAccessTransformerTest` (4 теста):**
   - Проверка, что `AccessTransformer` сделал `com.mojang.blaze3d.opengl.GlDevice` публичным, и проверка содержимого `META-INF/accesstransformer.cfg`.
   - Проверка байткода `MixinOptionFlag` (`<clinit>` отсутствует, инжект в `<clinit>` `TAIL` создаёт флаг до `ArrayUtils.add`).
   - Проверка 1-в-1 соответствия `nvidium.mixins.json` и 16 скомпилированных миксинов, отсутствия `remap = true` на `@Mixin`/инжекторах/`@At`, и валидация дескрипторов/сигнатур всех `@Shadow`, `@Accessor`, `@Invoker`, `@Inject`, `@Redirect`, `@ModifyArg`, `@ModifyExpressionValue`, `@ModifyVariable` (с учётом параметров и `STORE`-слотов нужного типа) против реального байткода Minecraft `26.2` и `sodium-neoforge-mod:0.9.4+mc26.2`.
4. **`ShaderPackAndPreprocessorTest` (1 тест):**
   - Точное извлечение всех 15 точек входа шейдеров из байткода `Identifier.fromNamespaceAndPath("nvidium", ...)` и прогон через реальный `GlslPreprocessor` + `ShaderDefines` в 4 комбинациях настроек (включая `DEBUG`).
   - Проверка подстановки кросс-модового `#moj_import <sodium:include/fog.glsl>` из `sodium-neoforge-mod`, сохранения `#version ` на первой строке после `injectDefines` и трассировка достижимости всех 22 файлов шейдеров (недостижимый файл только апстримный `terrain/task_common.glsl`).
5. **`RuntimeGuardsAndConfigTest` (4 теста):**
   - Полная таблица истинности `Nvidium.shouldEnable` (все 16 комбинаций).
   - Проверка `NvidiumConfig`: значения по умолчанию, запись/чтение с созданием директорий, `nvidium.configDir` (включая пустое значение), частичный JSON, неверный тип поля, битый и пустой JSON.
   - Проверка `IrisCheck` в изолированном `ClassLoader`, блокирующем `net.irisshaders.*`.
   - Проверка `Nvidium.isGlDevice` и `Nvidium.isGlBackendActive` для OpenGL `GlDevice`, имитации Vulkan, обёртки без `GpuDeviceAccessor`, выбрасывающего исключение аксессора, `null` и неинициализированного `RenderSystem`, а также поведения флага `warnedNonGlDevice`.

Все 16/16 тестов проходят успешно (`./gradlew clean check -Pneoforge.disableRecompilation=true --no-daemon`).

## 5. Инструкция по проверке GPU-рендера на Windows-хосте

1. Установите **Java 25** (Eclipse Temurin 25 или эквивалент).
2. Создайте профиль **Minecraft 26.2** с **NeoForge `26.2.0.95`** (или новее из ветки `26.2.0.x`).
3. Поместите в папку `mods/`:
   - `sodium-neoforge-0.9.4+mc26.2.jar`
   - `nvidium-neoforge-0.4.4-beta6-26.2.jar` (из раздела GitHub Releases или `build/libs/`)
4. Проверьте, что в `config/neoforge-client.toml` параметр `enableB3DValidationLayer` имеет значение `false` (значение по умолчанию в релизном клиенте).
5. **Тест режима OpenGL (основной):**
   - Убедитесь, что в настройках видеовыхода выбран `Graphics API: OpenGL`.
   - Запустите клиент, откройте настройки Sodium и проверьте наличие вкладки **Nvidium** (и иконки `nvidium.png`).
   - В `logs/latest.log` должны присутствовать строки `All capabilities met` и `Enabling Nvidium`.
   - Загрузите мир, откройте экран отладки `F3`: в секции Sodium должна отображаться статистика Nvidium.
   - Проверьте визуально непрозрачные (`SOLID`), вырезные (`CUTOUT` — листва, трава) и полупрозрачные (`TRANSLUCENT` — вода, стекло, лёд) блоки, туман на дистанции и пересборку чанков при изменении прорисовки.
   - Проверьте, что изменение опций `Translucency Sorting`, `Statistics Level` и `Disable nvidium` не вызывает сбоев и не роняет `EnumSet.allOf(OptionFlag.class)`.
6. **Тест переключения на Vulkan (проверка защиты):**
   - Переключите `Graphics API: Vulkan` и перезапустите клиент.
   - Клиент не должен падать с `ClassCastException`; в `logs/latest.log` должно появиться предупреждение о несовместимом Blaze3D-устройстве, вкладка Nvidium должна показывать статус отключения, рендер должен выполняться стандартным пайплайном Sodium.
7. **Тест опционального Iris (после выхода `Iris >= 1.11.5` для NeoForge `26.2`):**
   - Установите совместимый `Iris` и включите шейдерпак — Nvidium должен корректно отключаться и освобождать свой `NvidiumWorldRenderer` без утечек и исключений.
