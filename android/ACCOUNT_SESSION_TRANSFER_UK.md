# Перенесення сесії LowTube з Windows на Android

Це резервний вхід для debug-збірки, коли Google OAuth власника застосунку не налаштований. Пароль Google не передається. Не надсилай нікому `cookies.txt`, логи з cookies чи сам файл сесії.

## Перед початком

1. Відклич у Google попередню сесію LowTube, вміст якої потрапив у локальний діагностичний вивід. Не використовуй її повторно.
2. Увійди у Windows LowTube заново, щоб застосунок зберіг нову активну сесію для потрібного акаунта.
3. Під’єднай Android USB-кабелем, увімкни USB debugging і підтвердь ADB-запит на самому пристрої.
4. Встанови на Android debug APK LowTube; helper перевіряє, що `com.lowtube.android` підтримує `run-as`.

## Передавання

У PowerShell з каталогу `LowTube-Android` переглянь serial у `adb devices -l`, потім виконай:

```powershell
.\android\tools\Import-WindowsSavedYouTubeSession.ps1 -Serial "DEVICE_SERIAL" -TransferConfirmed
```

Скрипт читає сесію Windows LowTube під поточним Windows-користувачем. Він створює тимчасову host-копію з ACL лише для цього користувача, передає її у `/data/local/tmp`, копіює під UID LowTube до внутрішнього `filesDir` і видаляє ADB staging-файл та host-копію. Вміст cookie-файла не виводиться.

Після повідомлення про успішне передавання відкрий LowTube → Profile → **Import YouTube browser session**. Застосунок перевірить сесію в YouTube, збереже підтримувані cookies зашифрованими Android Keystore та видалить тимчасовий файл. Якщо перевірка не пройшла, застосунок теж намагається його видалити. Не залишай LowTube-session transfer без імпорту; якщо процес перервався, повтори дію імпорту для очищення.

Якщо скрипт повідомляє, що debug APK не підтримує `run-as`, онови LowTube з APK у гілці `android`. Не обходь цю перевірку передаванням cookies у спільну папку.

## Межі

- Це імпорт уже авторизованої браузерної сесії, а не OAuth і не вхід через вбудований WebView.
- Сесія може завершитися або бути відкликана Google. Після цього створи нову сесію у Windows LowTube та повтори імпорт.
- Після імпорту перевір доступ до Home, підписок, історії та Watch Later; приватні InnerTube endpoint можуть змінюватися.
- Для офіційного Google AuthorizationClient власник LowTube має зареєструвати Android OAuth client і YouTube Data API. Користувачеві не потрібно створювати Cloud project.
