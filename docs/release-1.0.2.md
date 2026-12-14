## Русский

- Добавлен Auto Select для подписок. Для списка обычных ссылок можно создать общую группу, настроить включение новых серверов и сохранить ручные исключения. Очистка loopback выполняется по выбранной политике при наличии пригодной замены.
- При добавлении структурированной подписки можно проверить группы провайдера и явно выбрать совместимые независимые определения. При последующих обновлениях действует строгая проверка всего ответа. Первоначальный выбор не закрепляется как фильтр.
- Расширен импорт ссылок Happ и Incy, Xray JSON и архивов. Состав провайдерских групп доступен только при наличии исходных определений.
- NF Core поддерживает шесть стратегий и ограниченное подмножество VLESS XHTTP. Неизвестные взвешенные расширения Xray не преобразуются автоматически.
- Добавлены сохранение пользовательских групп в резервной копии и защита диагностики подписок.

Перед обновлением сохраните резервную копию 1.0.1. Для возврата к старой версии потребуется старая копия. Не рассчитывайте на чтение новой базы или Backup v2 старой версией.

## English

- Auto Select for subscriptions can create a general group from a flat server list. Configure inclusion of new servers and keep manual exclusions. Loopback cleanup follows your policy and requires a usable replacement.
- Review provider groups and explicitly choose compatible independent definitions during initial import. Refreshes validate the full response strictly. The initial choice is not a persistent filter.
- Improved handling of Happ and Incy links, Xray JSON and archives. Provider groups require actual structured definitions.
- NF Core supports six selection strategies and a limited subset of VLESS XHTTP. Unknown weighted Xray extensions are not translated automatically.
- Backups can include user groups. Subscription diagnostics redact additional sensitive fields.

Keep a 1.0.1 backup before upgrading. Use that backup if you need to roll back. Older builds may not read the new database or Backup v2.
