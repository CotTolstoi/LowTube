# Git у процесі розробки LowTube

## Гілки та чиста схема на `origin`

Репозиторій `origin` (`https://github.com/CotTolstoi/LowTube.git`) має чисту спільну історію вихідного коду з трьома активними гілками (колишні незв’язані гілки перенесено до архівного репозиторію `LowTube-archive`):

1. `lowtube-main` ↔ `origin/lowtube-main` — стабільний Windows-клієнт `0.12.3`.
2. `android-main` ↔ `origin/android-main` — Android-клієнт (`android/`).
3. `experiment/new-ui-0124` ↔ `origin/experiment/new-ui-0124` — відкладений експеримент docked WinForms UI.

Не змішуйте гілки Windows і Android та не зливайте в код-гілки сторонні чи архівні історії з `LowTube-archive`.

## Модель роботи

- Для Windows базовою гілкою є `lowtube-main` (tracking `origin/lowtube-main`); для Android — `android-main`.
- Кожне завдання виконується в окремій task-гілці від відповідної базової гілки (`lowtube-main` для Windows, `android-main` для Android).
- Назви гілок: `fix/<короткий-опис>`, `feat/<короткий-опис>`, `docs/<короткий-опис>` або `build/<короткий-опис>`.
- Після завершення перевірок зміни зливаються у `lowtube-main` (Windows) або `android-main` (Android). Для одиночної локальної розробки можна зробити звичайне fast-forward злиття; паралельні чи довгі роботи зберігаються окремими гілками.
- До `lowtube-main` та `android-main` не потрапляють незавершені або неперевірені зміни. Windows `src/` не редагується на `android-main`.

## Рекомендований цикл завдання

```powershell
git switch lowtube-main            # або git switch android-main для Android
git switch -c fix/короткий-опис

# редагування та перевірки (для Windows)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
git diff --check
git status --short
git diff

git add <перевірені-файли>
git diff --cached --check
git diff --cached
git commit -m "fix: короткий опис"

git switch lowtube-main            # або android-main
git merge --ff-only fix/короткий-опис
```

Не запускайте `git add .` до перегляду `git status`: додавайте лише вихідний код, тести й документацію, потрібні для конкретного завдання. Для змін Windows-коду запускайте `Build-All.ps1`, який збирає всі чотири власні програми разом, а тоді відповідні перевірки з `Run-Checks.ps1`. Звітуйте окремо про збірку, офлайн-тести, Windows runtime (або AVD) і реальну перевірку GPU/аудіо (або фізичного Android-пристрою).

## Коміти

Формат повідомлення: `<тип>: <короткий опис>`.

Типи: `feat`, `fix`, `perf`, `refactor`, `test`, `docs`, `build`, `chore`.
Один коміт має описувати одну логічну зміну. Не включайте в коміт згенеровані EXE, APK у кодові гілки, архіви релізу, кеші встановлення, особисті налаштування, історію, cookies, сесії браузера, OAuth-дані чи локальні діагностичні файли.

Перед першим власним комітом за потреби задай автора лише для цього репозиторію:

```powershell
git config user.name "Твоє ім’я"
git config user.email "Твоя адреса для Git"
```

Це не змінює глобальні налаштування Git. Початкові імпортні коміти можуть мати технічного автора репозиторію.

## Публікація та відновлення

Локальний репозиторій підключено до `origin` (`CotTolstoi/LowTube`) з `push.default = simple`, але **`git push` не виконується без явного запиту користувача**; перед синхронізацією з `origin` перевірте, що тягнете правильну гілку (`origin/lowtube-main` для Windows або `origin/android-main` для Android).

```powershell
git status --short --branch
git log --oneline --decorate -10
git diff
```

Перед будь-яким відновленням спершу збережіть незакомічені зміни окремим комітом або `git stash`. Не використовуйте `reset --hard`, `clean -fd` чи примусове переписування історії для звичайного виправлення конфлікту.
