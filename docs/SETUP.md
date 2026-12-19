# Setting up Rafiq

[English](#english) · [العربية](#العربية)

## English

Rafiq runs on your Windows PC next to your coding agents. Your phone reaches it over Tailscale.
Commands below are for PowerShell. Paths with spaces are fine, but keep them in quotes.

### 1. Install uv

```powershell
winget install --id astral-sh.uv -e
```

Open a new terminal afterwards. uv installs Python 3.12 for Rafiq on its own.

### 2. Get the code

```powershell
git clone <your Rafiq repository URL> "E:\antigravity_projects\Rafiq_app"
```

### 3. Install the server's packages

```powershell
cd "E:\antigravity_projects\Rafiq_app\server"
uv sync
```

### 4. Create your config

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.rafiq"
Copy-Item config.example.yaml "$env:USERPROFILE\.rafiq\config.yaml"
notepad "$env:USERPROFILE\.rafiq\config.yaml"
```

In the config:

- Fix the dsh paths so they point at your dsh checkout.
- Set `repos:` to the folders your agents may work in. Each one must be a git repository.
- **Claude Code** needs the ACP adapter `claude-agent-acp` (npm package `@agentclientprotocol/claude-agent-acp`).
  If it is not on your PATH, give its full path, for example
  `command: E:\antigravity_projects\Rafiq_app\rafiq-step0\node_modules\.bin\claude-agent-acp.cmd`.
  It uses your Claude login (`claude auth login --claudeai` for a subscription), so it needs no API key.

The config holds no secrets. It only lists the *names* of secrets under `env_keys`.

### 5. Put your secrets in ~/.rafiq/.env (you, by hand)

```powershell
notepad "$env:USERPROFILE\.rafiq\.env"
```

Write one `NAME=value` per line. Never commit this file, paste it into a chat, or show it to an agent.

| Name | Needed for |
|---|---|
| `DEEPSEEK_API_KEY` | the chat coordinator (default model `deepseek/deepseek-chat`) and dsh |
| `DSH_HOME` | dsh, if you use a non-default dsh home |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_ALLOWED_USER_ID` | optional: Telegram fallback (bot from @BotFather, your numeric user id) |
| `ANTHROPIC_API_KEY` | only if Claude Code uses an API key instead of your subscription |

### 6. Check everything

```powershell
uv run rafiq doctor
```

Every line says OK, WARN or FIX. A FIX line includes the command or step that fixes it. The
doctor never prints secret values, only whether a name is set. Re-run it until there are no FIX lines.

### 7. Reach the server from your phone with Tailscale

Install Tailscale on the PC and on the phone and sign in to the same account on both. Then run:

```powershell
tailscale serve --bg 8787
```

This gives the server an HTTPS address that only your own devices can open (for example
`https://my-pc.tailnet-name.ts.net`). The server itself listens only on 127.0.0.1.

### 8. Start the server

```powershell
uv run rafiq serve
```

### 9. Pair the phone

In a second terminal:

```powershell
uv run rafiq pair --url https://my-pc.tailnet-name.ts.net
```

This shows a QR code that is valid for 10 minutes.

### 10. Install the app and scan

Install the Rafiq APK on the phone (`android/`, build output `app/build/outputs/apk/`). Open the app
and scan the QR code. Allow notifications when the app asks.

You can check push on its own with `uv run python scripts/push_probe.py --new-topic`. Subscribe to
that topic in the ntfy app, then run `uv run python scripts/push_probe.py --endpoint <url>`. It
should print `OK: HTTP 201`. To see the morning list right away, run `uv run rafiq brief --now`.

### Start Rafiq when you log in (no admin needed)

**Option A: Startup folder (simplest).** Save this as `rafiq.cmd` in the folder that
`shell:startup` opens (press Win+R and type `shell:startup`):

```bat
@echo off
cd /d "E:\antigravity_projects\Rafiq_app\server"
uv run rafiq serve >> "%USERPROFILE%\.rafiq\serve.log" 2>&1
```

**Option B: Task Scheduler.**

1. Open Task Scheduler.
2. Choose **Create Task** (not "Basic Task").
3. On the General tab, keep your own user and choose **Run only when user is logged on**. This
   option needs no admin rights.
4. On the Triggers tab, add **At log on**, set to your user only.
5. On the Actions tab, add **Start a program**:
   - Program: `cmd.exe`
   - Arguments: `/c uv run rafiq serve >> "%USERPROFILE%\.rafiq\serve.log" 2>&1`
   - Start in: `E:\antigravity_projects\Rafiq_app\server`
6. On the Settings tab, untick **Stop the task if it runs longer than 3 days**.

From the command line, `schtasks /Create /SC ONLOGON ...` is often refused without admin rights,
which is why the GUI steps above are given. `tailscale serve --bg` remembers its setting, so it
does not need its own task.

---

## العربية

<div dir="rtl">

يعمل رفيق على حاسوبك (Windows) بجانب وكلاء البرمجة، ويصل إليه هاتفك عبر Tailscale. الأوامر أدناه
تُكتب في PowerShell. المسارات التي فيها مسافات لا بأس بها، لكن ضعها بين علامتي تنصيص.

### ١. ثبّت uv

</div>

```powershell
winget install --id astral-sh.uv -e
```

<div dir="rtl">

افتح نافذة طرفية جديدة بعدها. سيثبّت uv إصدار Python 3.12 لرفيق وحده.

### ٢. انسخ الكود

</div>

```powershell
git clone <your Rafiq repository URL> "E:\antigravity_projects\Rafiq_app"
```

<div dir="rtl">

### ٣. ثبّت حزم الخادم

</div>

```powershell
cd "E:\antigravity_projects\Rafiq_app\server"
uv sync
```

<div dir="rtl">

### ٤. أنشئ ملف الإعداد

</div>

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.rafiq"
Copy-Item config.example.yaml "$env:USERPROFILE\.rafiq\config.yaml"
notepad "$env:USERPROFILE\.rafiq\config.yaml"
```

<div dir="rtl">

في ملف الإعداد:

- صحّح مسارات dsh لتشير إلى نسختك منه.
- اكتب تحت `repos:` المجلدات التي يُسمح للوكلاء بالعمل فيها، ويجب أن يكون كل مجلد منها مستودع git.
- يحتاج **Claude Code** إلى محوّل ACP المسمى `claude-agent-acp` (حزمة npm باسم
  `@agentclientprotocol/claude-agent-acp`). إن لم يكن على PATH فاكتب مساره الكامل، مثلاً:
  `command: E:\antigravity_projects\Rafiq_app\rafiq-step0\node_modules\.bin\claude-agent-acp.cmd`.
  وهو يستخدم تسجيل دخولك إلى Claude (`claude auth login --claudeai` للاشتراك)، فلا يحتاج إلى مفتاح API.

ملف الإعداد لا يحوي أي أسرار، بل يذكر *أسماءها* فقط تحت `env_keys`.

### ٥. ضع أسرارك في ‎~/.rafiq/.env (أنت بنفسك)

</div>

```powershell
notepad "$env:USERPROFILE\.rafiq\.env"
```

<div dir="rtl">

اكتب سطراً واحداً لكل سرّ بالشكل `NAME=value`. لا ترفع هذا الملف إلى git أبداً، ولا تلصقه في محادثة،
ولا تعرضه على أي وكيل.

| الاسم | لماذا |
|---|---|
| `DEEPSEEK_API_KEY` | منسّق المحادثة (النموذج الافتراضي `deepseek/deepseek-chat`) و dsh |
| `DSH_HOME` | لـ dsh إن كان مجلده الرئيسي غير الافتراضي |
| `TELEGRAM_BOT_TOKEN` و `TELEGRAM_ALLOWED_USER_ID` | اختياري: تيليجرام كبديل (بوت من ‎@BotFather، ورقم حسابك) |
| `ANTHROPIC_API_KEY` | فقط إن استخدم Claude Code مفتاح API بدل اشتراكك |

### ٦. افحص كل شيء

</div>

```powershell
uv run rafiq doctor
```

<div dir="rtl">

يُظهر كل سطر واحدة من ثلاث حالات: OK أو WARN أو FIX. وتحت كل سطر FIX الأمر أو الخطوة التي تُصلحه.
لا يطبع الفحص قيم الأسرار أبداً، بل يذكر فقط هل الاسم موجود. أعد تشغيله حتى لا يبقى أي سطر FIX.

### ٧. اجعل الهاتف يصل إلى الخادم عبر Tailscale

ثبّت Tailscale على الحاسوب وعلى الهاتف، وسجّل الدخول بالحساب نفسه على الجهازين، ثم شغّل:

</div>

```powershell
tailscale serve --bg 8787
```

<div dir="rtl">

بهذا يحصل الخادم على عنوان HTTPS لا تفتحه إلا أجهزتك أنت، مثل `https://my-pc.tailnet-name.ts.net`.
أما الخادم نفسه فلا يستمع إلا على 127.0.0.1.

### ٨. شغّل الخادم

</div>

```powershell
uv run rafiq serve
```

<div dir="rtl">

### ٩. اربط الهاتف

في نافذة طرفية ثانية:

</div>

```powershell
uv run rafiq pair --url https://my-pc.tailnet-name.ts.net
```

<div dir="rtl">

يظهر رمز QR صالح لمدة ١٠ دقائق.

### ١٠. ثبّت التطبيق وامسح الرمز

ثبّت ملف APK الخاص برفيق على الهاتف (من مجلد `android/`، وملف البناء في `app/build/outputs/apk/`).
افتح التطبيق وامسح رمز QR، واسمح بالإشعارات عندما يطلبها التطبيق.

لتجربة الإشعارات وحدها شغّل `uv run python scripts/push_probe.py --new-topic`، ثم اشترك في ذلك الموضوع
من تطبيق ntfy، ثم شغّل `uv run python scripts/push_probe.py --endpoint <url>`. يجب أن يطبع
`OK: HTTP 201`. ولترى قائمة الصباح فوراً شغّل `uv run rafiq brief --now`.

### تشغيل رفيق عند تسجيل الدخول (بلا صلاحيات مدير)

**الخيار أ: مجلد بدء التشغيل (الأبسط).** اضغط Win+R واكتب `shell:startup`، ثم احفظ في المجلد الذي
يُفتح ملفاً باسم `rafiq.cmd` فيه محتوى الكتلة `bat` الموجودة في القسم الإنجليزي أعلاه.

**الخيار ب: جدولة المهام (Task Scheduler).**

1. افتح Task Scheduler.
2. اختر **Create Task**، وليس Basic Task.
3. في تبويب General: أبقِ مستخدمك نفسه، واختر **Run only when user is logged on**. هذا الخيار لا
   يحتاج صلاحيات مدير.
4. في تبويب Triggers: أضف **At log on** لمستخدمك أنت فقط.
5. في تبويب Actions: أضف **Start a program** بالقيم المذكورة في القسم الإنجليزي.
6. في تبويب Settings: ألغِ تحديد **Stop the task if it runs longer than 3 days**.

الأمر `schtasks /Create /SC ONLOGON` يُرفض غالباً بلا صلاحيات مدير، لذلك كُتبت خطوات الواجهة أعلاه.
أما `tailscale serve --bg` فيحفظ إعداده، فلا يحتاج مهمة خاصة به.

</div>
