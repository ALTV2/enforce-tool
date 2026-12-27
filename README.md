# Enforcer Report

Утилита читает логи Maven Enforcer с ошибками `requireUpperBoundDeps` и `dependencyConvergence` и собирает один блок `<dependencyManagement>`. Для каждой пары `groupId:artifactId` она выбирает максимальную запрошенную версию по правилам Maven. В сводке видно, сколько модулей затрагивает каждый конфликт.

**Для запуска достаточно Java 8+ и одного файла `EnforcerReport.jar`.** Программа работает локально, не обращается к сети и не изменяет `pom.xml`. Готовый JAR в корне репозитория можно скопировать на компьютер без интернета.

### Если у тебя уже есть XML от предыдущего запуска

Замени старый JAR на [обновлённый файл](EnforcerReport.jar). Положи его рядом с прежним XML и новым логом. В открытом в этой папке терминале выполни

```sh
java -jar EnforcerReport.jar --merge dependencyManagement.generated.xml enforcer-2.log
```

Открой `dependencyManagement.merged.xml` и `enforcer-summary.merged.txt`. Предыдущий XML сохранится. Для следующих итераций см. [шаг 6](#merge).

## 1. Скачать проект

Скачай [ZIP с GitHub](https://github.com/ALTV2/enforce-tool/archive/refs/heads/main.zip) и распакуй его или выполни

```sh
git clone https://github.com/ALTV2/enforce-tool.git
cd enforce-tool
```

Открой терминал в папке с `pom.xml` и `mvnw`. В IntelliJ IDEA можно открыть эту папку через **File → Open**, выбрать JDK проекта и использовать вкладку **Terminal**.

## 2. Собрать из исходников

Нужен JDK, например 17 или 21. Проверь его командами `java -version` и `javac -version`. Maven Wrapper загружает Maven 3.9.12, поэтому отдельно устанавливать Maven необязательно.

| Среда | Сборка с тестами |
| --- | --- |
| Windows PowerShell или cmd | `.\mvnw.cmd clean verify` |
| Linux или macOS | `./mvnw clean verify` |
| С установленным Maven | `mvn clean verify` |

Первой сборке нужен доступ к дистрибутиву Maven, плагинам и библиотекам, если их ещё нет в локальном кеше. После успешной сборки можно повторить её без сети с флагом `-o`, например `./mvnw -o clean verify`.

Дождись `BUILD SUCCESS`. Для запуска используй **`target/EnforcerReport.jar`**. Он содержит все нужные классы. Файл `target/original-EnforcerReport.jar` — промежуточный результат без библиотек. Если после распаковки ZIP на Linux или macOS появляется `Permission denied`, выполни `chmod +x mvnw`.

## 3. Проверить запуск

В каталоге утилиты запусти

```sh
java -jar target/EnforcerReport.jar example/enforcer-3.5.log
```

Если запускаешь готовую копию без сборки, замени `target/EnforcerReport.jar` на `EnforcerReport.jar` во всех командах.

В [логе Enforcer 3.5.0](example/enforcer-3.5.log) два конфликта. В XML должны появиться `jackson-core` версии `2.18.3` и `slf4j-api` версии `2.0.17`. Оба файла появятся **в текущем каталоге терминала**.

| Файл | Содержание | Пример |
| --- | --- | --- |
| `dependencyManagement.generated.xml` | Черновик блока для POM | [XML](example/expected-3.5.xml) |
| `enforcer-summary.generated.txt` | Конфликты по убыванию числа модулей, выбранные и запрошенные версии | [Сводка](example/summary-3.5.txt) |

При успешном запуске файлы перезаписываются. Если программа не обнаружит блоков конфликтов, она завершится с кодом 2. Старые файлы при этом останутся на месте.

## 4. Получить лог своего сервиса

Если лог уже есть, переходи к шагу 5. Иначе в корне **своего сервиса или многомодульного проекта**, где настроено хотя бы одно из двух правил, выполни

```sh
mvn -B "-Denforcer.fail=false" -l enforcer.log validate
```

Если Enforcer привязан к другой фазе, подставь её вместо `validate`. Используй те же профили, что и при сборке. Параметр `enforcer.fail=false` позволяет продолжать проверку модулей при нарушении правил. Используй его только для диагностики.

Если все зависимости сервиса и плагины уже в кеше, для автономной сборки добавь `-o`. При сборе лога без `-T` пути из разных модулей не перемешиваются.

### Чем отличаются два правила

| Правило | Когда возникает ошибка |
| --- | --- |
| `requireUpperBoundDeps` | Maven выбрал `1.8`, хотя по одному из путей нужна `1.10`. |
| `dependencyConvergence` | По разным путям встречаются `1.8` и `1.10`. Ошибка возможна, даже если Maven уже выбрал `1.10`. |

Оба правила распознаются автоматически. В [примере с двумя правилами](example/enforcer-both-3.5.log) оба указывают на `jackson-core`. Утилита создаёт одну запись и один раз учитывает модуль. Для `dependencyConvergence` в колонке выбранной версии может быть прочерк, поскольку первая версия в заголовке не обязательно выбрана Maven.

### Что должно быть в логе

Передай полный лог сборки в UTF-8. Важны заголовок ошибки и строки путей с `+-`. Вывод одной команды `dependency:tree` таких заголовков не содержит.

**Enforcer 3.5.0 можно оставить в своём parent.** Утилита не требует встроенных XML-подсказок. В примере 3.5.0 два разделителя `and` объединяют три пути к `jackson-core`. В порядке следования это `2.15.3`, `2.18.3` и `2.17.2`. В результат попадает `2.18.3` из второго пути.

В [примере Enforcer 3.7.0](example/enforcer-3.7.log) к одному артефакту ведут два пути. Разделитель `and` начинает следующий путь того же конфликта.

```text
Require upper bound dependencies error for com.fasterxml.jackson.core:jackson-core:2.15.3. Paths to dependency are:
+-demo:app:1.0
  +-com.fasterxml.jackson.core:jackson-core:2.15.3
and
+-demo:app:1.0
  +-com.fasterxml.jackson.core:jackson-databind:2.18.3
    +-com.fasterxml.jackson.core:jackson-core:2.18.3
```

Maven выбрал `2.15.3`, а через `jackson-databind` пришёл запрос на `2.18.3`. Утилита сравнит версии именно `jackson-core`. Вложенность путей может различаться. Встроенные подсказки XML из лога Enforcer 3.7.0 пропускаются.

Если версия переопределена, программа понимает оба формата. В этих примерах исходный запрос — `2.0.17`.

```text
+-org.slf4j:slf4j-api:2.0.11 (managed) <-- org.slf4j:slf4j-api:2.0.17
+-org.slf4j:slf4j-api:2.0.11 (version managed from 2.0.17)
```

В [примере Enforcer 3.6.2](example/enforcer.log) перед строками есть префикс `[ERROR]`. Убирать его не нужно.

## 5. Обработать свои логи

Вернись в каталог утилиты и передай путь к логу. В Windows команда может выглядеть так

```powershell
java -jar target/EnforcerReport.jar "C:\projects\my-service\enforcer.log"
```

В Linux или macOS можно указать относительный путь

```sh
java -jar target/EnforcerReport.jar ../my-service/enforcer.log
```

Если несколько сервисов наследуют один parent и для них нужна общая версия, передай их логи за один запуск

```sh
java -jar target/EnforcerReport.jar service-a.log service-b.log
```

<a id="merge"></a>

## 6. Объединить прошлый XML и новые конфликты

Для тренировки в отдельном каталоге проекта выполни две команды. Первая создаёт исходный XML и перезаписывает ранее созданные файлы с `.generated` в имени.

```sh
java -jar EnforcerReport.jar example/enforcer-3.5.log
java -jar EnforcerReport.jar --merge dependencyManagement.generated.xml example/enforcer-next-3.5.log
```

В [новом логе](example/enforcer-next-3.5.log) осталось только расхождение версий `jackson-databind`. В [объединённом XML](example/expected-merged.xml) три записи. Там сохранились `jackson-core` и `slf4j-api`, к ним добавился `jackson-databind`. В [сводке](example/summary-merged.txt) видны изменения и правила, которые сработали в новом логе.

Для своего проекта используй последний проверенный XML утилиты и свежий лог. Можно указать несколько новых логов после XML. При следующем запуске передай предыдущий результат, например

```sh
java -jar EnforcerReport.jar --merge dependencyManagement.merged.xml enforcer-3.log
```

Утилита напечатает пути к новым файлам. Если имена заняты, к обоим добавится один и тот же свободный номер, например `dependencyManagement.merged-2.xml` и `enforcer-summary.merged-2.txt`.

| Статус в сводке | Что проверить |
| --- | --- |
| Добавлено | В XML появился новый артефакт. |
| Повышено | Версия из нового лога выше прежней. Проверь совместимость. |
| Сохранено | Артефакт есть только в предыдущем XML. Его необходимость по одному логу определить нельзя. |
| Повторный конфликт | В XML уже была такая же или более высокая версия. Проверь, попала ли правка в сборку, версию parent, активные профили и явные версии модуля. |
| Проверить вручную | Данные неоднозначны. Если версия была в предыдущем XML, она сохранена. |

На вход `--merge` подавай XML от утилиты с корневым `<dependencyManagement>` и записями `groupId`, `artifactId`, `version`. Полный POM, импорты BOM, свойства вида `${lib.version}` и дополнительные поля в XML обрабатываются как ошибка, чтобы не потерять настройки. Загрузка DTD и внешних сущностей отключена.

**При переносе в сервис обнови только те записи, которыми управляет утилита.** Не заменяй весь раздел с корпоративными версиями и BOM. Если ты вручную исключил предложение из POM, исключи его и из копии XML для следующей итерации.

## 7. Проверить результат в проекте

1. Начни с первых десяти строк в консоли. Слева указано число затронутых модулей. Весь список находится в `enforcer-summary.generated.txt`.
2. Проверь комментарии в XML. Подсказки по BOM основаны на `groupId`. Помеченные ими записи и переходы между основными версиями **активны**. При наличии BOM сначала проверь, можно ли выровнять версии через него. Для classifier, диапазона или блока без подтверждённой более высокой версии программа оставляет только комментарий.
3. Перенеси проверенные записи в сервис или общий parent. Если `dependencyManagement` уже есть, добавь новые `<dependency>` внутрь его `<dependencies>`, а существующие обнови без дублирования. У прямой зависимости в сервисе убери или обнови явную старую `<version>`.
4. В исходном проекте запусти `mvn clean verify` со строгим Enforcer и тестами. В логе видна только часть графа, а максимальная запрошенная версия не гарантирует совместимость.

При повторяющемся конфликте проверь действующие настройки конкретного модуля и дерево зависимостей. Если нужные плагины и артефакты уже в кеше, в каталоге модуля можно выполнить

```sh
mvn -o help:effective-pom -Dverbose -Doutput=effective-pom.xml
mvn -o dependency:tree -Dverbose "-Dincludes=com.fasterxml.jackson.core:jackson-databind"
```

Подставь свои `groupId:artifactId`. Если один BOM управляет всем семейством, сначала проверь его версию. Варианты для разных платформ, например Guava для Android и JRE, требуют отдельной проверки.

## Исходники и тесты

- [Точка входа и генерация XML](src/main/java/io/github/altv2/enforce/EnforcerReport.java)
- [Разбор логов](src/main/java/io/github/altv2/enforce/EnforcerLog.java)
- [Объединение версий](src/main/java/io/github/altv2/enforce/Merge.java)
- [Тесты JUnit](src/test/java/io/github/altv2/enforce)
- [Настройки сборки](pom.xml)

Готовый JAR включает классы ComparableVersion из Apache Maven Artifact 3.9.12. Лицензия Apache 2.0 и уведомление об авторских правах находятся внутри JAR в `META-INF/LICENSE` и `META-INF/NOTICE`.
