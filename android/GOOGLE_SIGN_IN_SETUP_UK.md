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

Або зберегти в untracked файлі `android/local.properties` (ігнорується `.gitignore`):

```properties
googleSignInConfigured=true
googleWebClientId=<web-client-id>.apps.googleusercontent.com
```

Пріоритет читання у `app/build.gradle.kts`: `CLI/Gradle (-P) -> android/local.properties -> дефолт (false / "")`.

Без обох значень ресурс `google_sign_in_configured` лишається `false`, тому екран профілю не показує недоступну OAuth-дію. Мінімум Android залишається API 23; використовується `googleid:1.1.1`, оскільки `1.2.1` вимагає API 24.

Перед публікацією збірки з увімкненим OAuth перевірити на підписаному цим ключем Android-пристрої: вибір Google акаунта через Credential Manager, локальне відображення профілю, окремий scope prompt перед YouTube API і вихід/очищення Credential Manager state. ID token, access token, пароль і cookie не виводити в logcat чи звіт.

## Наявна сесія в браузері

LowTube не може автоматично витягнути cookies з окремо встановленого Chrome, Firefox чи іншого браузера: `CookieManager` керує WebView cookies самого застосунку, а не чужими браузерними даними. Не просити користувача передавати Chrome/Firefox профіль або базу cookies.

Для входу без повторного введення пароля спершу використовувати Google Credential Manager та Authorization API. Якщо буде додано браузерний OAuth fallback, він має запускатися у системній Auth Tab/Custom Tab, повторно використовувати активну Chrome-сесію за підтримки браузера і повертати лише результат OAuth у LowTube. Auth Tab доступний через AndroidX Browser 1.9+ у Chrome 137+; старіші браузери мають переходити на сумісний Custom Tab. Потік потребує зареєстрованої OAuth-конфігурації, PKCE/state та дозволеного безпечного callback; не використовувати вбудований WebView для входу Google. Для Android 6 основним шляхом лишається сумісний Credential Manager/system authorization flow. Цей fallback поки не реалізований і залежить від Cloud OAuth/callback конфігурації.

Джерела: [Android Auth Tab: спільна Chrome-сесія та OAuth вимоги](https://developer.android.com/identity/passkeys/architecture), [Android WebView CookieManager](https://developer.android.com/reference/android/webkit/CookieManager), [Google Sign in best practices](https://developers.google.com/identity/siwg/best-practices).
