## Русский

- Минимальная версия Android — 10 (API 29). Поддерживаются arm64-v8a, armeabi-v7a и x86_64. Сборки для 64-битных ABI проверяются на выравнивание нативных библиотек и APK для страниц 16 КиБ.
- Обновлены NF Core и проверенные зависимости. Укреплено владение C-буферами NaiveProxy и закрытие активных соединений, исправлено чтение последнего блока padding. Штатный отказ для неподдерживаемого UDP больше не засоряет журнал.
- Генератор WARP и конвертер Proton получили проверяемый выбор endpoint для AWG, декларативные параметры I1, улучшения диагностики и сохранение управляемых цепочек Proton/WARP при экспорте и импорте. Сохранён ручной экспорт проверенного Proton TCP endpoint.
- Улучшены согласованное восстановление Android-туннеля, диагностика ROOT BPF и обработка сетевых отказов. Исправлены редакторы профилей при работе с клавиатурой, системная навигация назад, настройки инструментов и разрешения уведомлений подписок.
- Релиз включает наборы SRS из физически проверенного S22 Preview. Для встроенных правил фиксируются источник, ревизия, SHA-256 и размер. GoMobile и GoBind закреплены на одной ревизии.

Физическая проверка ограничена журналом OnePlus 13 с Android 16 для Naive H2, QUIC, JNI, AWG и ROOT BPF2SOCKS. Она не охватывает все режимы. Если терминальный callback Cronet потерян безвозвратно, остановка может ждать бессрочно. Безопасного способа завершить её через текущий API не найдено. Проверенные сценарии обёртки не выявили утечек, но Chromium целиком не инструментирован ASan. Полный C heap и Android JNI global references отдельно не измерялись.

## English

- Android 10 (API 29) is the minimum. Supported ABIs are arm64-v8a, armeabi-v7a and x86_64. The build checks native and APK alignment for 16 KiB pages on 64-bit ABIs.
- Updated NF Core and reviewed dependencies. Hardened NaiveProxy C buffer ownership and shutdown, fixed the final padding-block read, and reduced repetitive logs for expected unsupported UDP traffic.
- WARP Generator and Proton Converter gained verified endpoint selection for AWG, declarative I1 settings, improved diagnostics, and managed Proton/WARP chain import and export. Manual export of verified Proton TCP endpoints remains available.
- Improved coordinated Android tunnel recovery, ROOT BPF diagnostics and failure handling. Fixed profile editing with the keyboard, system Back navigation, tool preferences and subscription notification permissions.
- The release bundles the SRS content from the device-tested S22 Preview. Rule sets record their source, revision, SHA-256 and size. GoMobile and GoBind share a pinned revision.

Device evidence is limited to the OnePlus 13 Android 16 log for Naive H2, QUIC, JNI, AWG and ROOT BPF2SOCKS. It does not cover every mode. A permanently lost Cronet terminal callback can stall shutdown indefinitely. No safe recovery was found in the current API. The tested wrapper scenarios showed no leaks. Full Chromium was not ASan-instrumented, and the complete C heap and Android JNI global references were not measured separately.
