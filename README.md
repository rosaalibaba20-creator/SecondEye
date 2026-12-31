# Second Eye / چشم دوم من — Alpha 0.5.0

نسخه آزمایشی توسعه، نه محصول آماده انتشار. رابط اندروید فارسی و راست‌چین است. حالت پیش‌فرض Mock است؛ تحلیل واقعی تصویر فقط با تنظیم اختیاری سرور فعال می‌شود. دستیار پرسش تکمیلی قاعده‌محور است.

## اجرای Backend محلی
Python 3.13:
~~~bash
cd backend
python -m venv .venv
# Linux/macOS: source .venv/bin/activate
# Windows PowerShell: .venv\Scripts\Activate.ps1
python -m pip install -r requirements-dev.txt
python -m pytest -q
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
~~~
Docs: http://127.0.0.1:8000/docs
سرور را در اینترنت عمومی قرار ندهید. نشست‌ها و نتایج در RAM ذخیره می‌شوند.

## Android
JDK 17، Gradle 8.9، Android SDK 35. پوشه android را در Android Studio باز کنید یا از GitHub Actions خروجی APK بگیرید.
~~~bash
cd android
gradle assembleDebug
~~~
آدرس پیش‌فرض شبیه‌ساز: http://10.0.2.2:8000/api/v1/
برای گوشی با USB، سرور روی کامپیوتر روشن باشد:
~~~bash
adb devices
adb reverse tcp:8000 tcp:8000
~~~
در Actions > Second Eye Alpha CI > Run workflow گزینه usb_phone را فعال کنید. خروجی Artifacts > SecondEye-Alpha-debug-APK را دانلود کنید.
فقط از تصاویر غیرحساس استفاده کنید. HTTP محلی رمزگذاری نشده است. نسخه Release عمداً آدرس غیرعملیاتی دارد.

## محدودیت‌ها
بدون تأیید میدانی AI، صف، دیتابیس پایدار، اشتراک و احراز هویت تولیدی. آزمون CameraX روی دستگاه واقعی لازم است. Gradle Wrapper باینری موجود نیست؛ CI از Gradle نصب‌شده استفاده می‌کند.

## Alpha 0.3
[راهنمای نسخه](docs/ALPHA-0.3.md) — [تنظیم اختیاری Vision](docs/ALPHA-0.2.md).

## Alpha 0.4
[تاریخچه، بازخورد و منابع](docs/ALPHA-0.4.md)

## Alpha 0.5
[راهنمای استقرار خصوصی آزمایشی](docs/ALPHA-0.5.md). سرور عمومی هنوز راه‌اندازی نشده است.

## Hosted Alpha 0.5.1
[راهنمای Render و Neon](docs/HOSTED-ALPHA.md). تنظیمات آماده؛ سرویس و URL واقعی باید در داشبورد ایجاد و آزموده شوند.
