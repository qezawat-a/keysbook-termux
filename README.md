# KeysBook

**گاوصندوق رمزنگاری‌شدهٔ API Key + یک AI Agent واقعی روی Android.**
کلیدهای Providerها را امن نگه دار، مدل‌های واقعی هر کلید را ببین و تست کن، و با همان کلیدها یک Agent با Tool، MCP، Skill، Connector، Automation و صدای فارسی داشته باش. نسخهٔ سبک Python برای Termux هم در همین Repo هست.

[![Android CI](https://github.com/qezawat-a/keysbook-termux/actions/workflows/android.yml/badge.svg)](https://github.com/qezawat-a/keysbook-termux/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/qezawat-a/keysbook-termux)](https://github.com/qezawat-a/keysbook-termux/releases/latest)

## دانلود

آخرین APK از صفحهٔ [Releases](https://github.com/qezawat-a/keysbook-termux/releases/latest). هر Merge روی `main` خودکار یک نسخهٔ جدید می‌سازد. Android 8.0 (API 26) به بالا.

## امکانات اپ Android

### 🔑 Keys
- Vault رمزنگاری‌شده با رمز عبور، داخل حافظهٔ خصوصی اپ
- بیش از ۳۰ Provider آماده (OpenAI، Anthropic، Gemini، OpenRouter، NVIDIA NIM، Groq، DeepSeek، xAI، Mistral، Together، Fireworks، Hugging Face و …) به‌علاوهٔ **Custom Provider** با Base URL دلخواه
- Custom Providerهای مختلف هیچ‌وقت با هم Merge نمی‌شوند (فقط با Provider + Base URL + Label یکسان)

### 🧠 Models
- فقط مدل‌هایی که همان کلید واقعاً برمی‌گرداند (`/models`)
- تست مستقیم هر مدل

### 🤖 Agent
- Chat با هر مدل OpenAI-compatible از کلیدهای Vault
- Toolهای داخلی: `fetch_url`، `http_request`، `read_file` / `write_file` / `list_files`، `memory_read` / `memory_write`، `create_artifact`، `load_skill` / `save_skill`، `current_time`، `send_to_app`
- **MCP**: اضافه‌کردن MCP Server و استفادهٔ خودکار از Toolهایش
- **Skills**: دستورالعمل‌های قابل‌ذخیره که Agent هر وقت لازم شد Load می‌کند
- **Media**: عکس، ویدیو (تبدیل به Frame) و PDF (تبدیل به صفحه) برای مدل‌های Vision
- **Artifacts**: ساخت و باز کردن فایل‌ها (HTML، کد، …)
- Copy کامل جواب‌ها، بدون بریده‌شدن متن

### 🔊 Voice (TTS)
- **Edge neural voices** داخل خود اپ، رایگان و بدون کلید: **Dilara** (زن) و **Farid** (مرد) برای فارسی، و صدای جدا برای زبان‌های دیگر
- یا موتورهای TTS گوشی (مثل MultiTTS)
- یا صدای AI از کلیدهای خودت (`/audio/speech`، OpenAI-compatible)
- دکمهٔ 🔊 Listen زیر هر جواب، خواندن خودکار، سرعت 0.5x تا 2.5x

### 🔌 Connectors
- GitHub، Telegram، Railway، Slack و … به‌علاوهٔ Custom API / MCP، ذخیره‌شده به‌صورت رمزنگاری‌شده
- **On this phone**: Claude، ChatGPT، Gemini، Perplexity، Telegram، Termux (ارسال یک‌طرفهٔ متن به اپ)

### ⏰ Automations
- زمان‌بندی (Schedule)، Webhook خروجی، Page Watcher و اجرای Prompt با Agent، همراه با Notification
- اجرا تحت محدودیت‌های Background اندروید؛ در Android 13+ اجازهٔ Notification لازم است

### 📁 Projects
- Instructions، فایل‌ها (Upload / ساخت / باز کردن هر نوع)، لینک‌های مرجع، و Chat با Agent داخل Context پروژه

## نسخهٔ Termux (Python)

```bash
pkg install python -y   # فقط اگر Python نصب نیست
pip install -r requirements.txt
python keysbook.py
```

یا:

```bash
bash install_termux.sh
python keysbook.py
```

Termux:API برای Copy مستقیم به Clipboard اختیاری است. کلیدها در `~/.keysbook/vault.json` رمزنگاری می‌شوند. از منوی اصلی `1` را بزن، Provider را انتخاب کن و Key را وارد کن؛ برای سرویس‌های ناشناخته از `Custom Provider` با Base URL ریشهٔ API (مثل `https://example.com/v1`) استفاده کن.

## امنیت

- API Keyها هیچ‌وقت کامل نمایش داده نمی‌شوند و با رمز Vault رمزنگاری می‌شوند
- رمز Vault قابل بازیابی نیست؛ فراموشش نکن
- **Uninstall کردن اپ Android، Vault را پاک می‌کند.** قبلش از کلیدها نسخه بگیر
- فایل Vault یا Keystore را هرگز Commit یا ارسال نکن

## Build

بدون Compose و AppCompat، فقط Kotlin و Android Framework. هر PR به `main` توسط **Android CI** Build می‌شود و هر Push به `main` با **Release** خودکار Tag و APK منتشر می‌کند.

> صدای Edge از سرویس رایگان و غیررسمی Read Aloud مایکروسافت استفاده می‌کند (پورت [edge-tts](https://github.com/rany2/edge-tts)) و ممکن است روزی تغییر کند.
