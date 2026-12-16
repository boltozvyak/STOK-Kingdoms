# STOK Kingdoms 0.1.0

База `AsakiQ:integration/kingdoms-2026-12-16`, SHA `340920f488ffac009ba18f6fbe24027850587c9b`. Рабочая ветка `boltozvyak:feature/artem-stok-010`. У mamavprime и swappcommends на старте только main (17f12df). Отчёты ANTON v11, MISHA r10 и исправление ХАС для E1 учтены как входные данные. Старый PR #2 не меняем.

## 1. Ядро
В отдельной копии исходного ядра на Corretto 21.0.13.1 прошли Mill test, Production test, Relocation test, Settlement test, Supply test, Warehouse test и StokShiftCheck с -ea. Прямой EXIT с E1 запрещён для новых событий. Старое воспроизведение сохранено.

Перенос в ru.stok.kingdoms.core. Таблица и сценарии читаются из ресурсов. Контрольный StokShiftCheck находится в тестах, игровые обработчики не вызывают тестовые main. Дальше — сборка NeoForge и адаптер поселения. Игровая приёмка ещё не проводилась.
Повтор после переноса — 7/7 из собственного тестового JAR в отдельном каталоге без data/. Запуск java -ea -cp core010.jar ru.stok.kingdoms.core.Mill test и аналогично для остальных классов.
