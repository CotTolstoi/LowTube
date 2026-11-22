# Налаштування Google sign-in для LowTube Android

Поточна Android-реалізація використовує Credential Manager + Google ID credential для профілю, а Google Authorization API окремо видає scoped access token для YouTube. LowTube не вбудовує Google password form, не читає браузерні cookie database і не зберігає ID/access token.

## Google Cloud

1. У вибраному Google Cloud project налаштувати OAuth consent screen та додати свій акаунт як test user, якщо застосунок лишається в режимі Testing.
2. Створити OAuth 2.0 client типу **Web application**. Його Client ID передається в Credential Manager як `serverClientId`; клієнтський ID не є секретом. Client secret не потрібен і його не можна вбудовувати в APK.
3. Створити OAuth 2.0 client типу **Android** з package name `com.lowtube.android` та SHA-1 сертифіката, яким підписано встановлюваний APK. Для локального debug APK використати SHA-1 з локального Android debug keystore; для production APK створити окремий Android client для production signing certificate.
4. Якщо потрібно читати підписки/плейлисти через YouTube Data API, увімкнути YouTube Data API v3 у цьому project. OAuth consent screen має запитувати scopes, потрібні конкретним діям; LowTube просить YouTube дозволи окремо від профільного входу.

У цьому потоці ніколи не додавати client secret до Git, Gradle properties у репозиторії чи APK. Зберігати web Client ID у локальному середовищі збірки; він не дає доступу без користувацького sign-in і виданих scopes.

## Увімкнення для локальної збірки

PowerShell, лише для поточного процесу:

```powershell
$env:ORG_GRADLE_PROJECT_googleSignInConfigured = "true"
$env:ORG_GRADLE_PROJECT_googleWebClientId = "<web-client-id>.apps.googleusercontent.com"
.\gradlew.bat :app:assembleDebug
```

Або передати Gradle properties напряму:

```powershell
.\gradlew.bat :app:assembleDebug `
  -PgoogleSignInConfigured=true `
  -PgoogleWebClientId="<web-client-id>.apps.googleusercontent.com"
```

Без обох значень ресурс `google_sign_in_configured` лишається `false`, тому екран профілю не показує недоступну OAuth-дію. Мінімум Android залишається API 23; використовується `googleid:1.1.1`, оскільки `1.2.1` вимагає API 24.

Перед публікацією збірки з увімкненим OAuth перевірити на підписаному цим ключем Android-пристрої: вибір Google акаунта через Credential Manager, локальне відображення профілю, окремий scope prompt перед YouTube API і вихід/очищення Credential Manager state. ID token, access token, пароль і cookie не виводити в logcat чи звіт.
