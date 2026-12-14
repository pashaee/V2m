# V2m - Advanced Android Proxy Client 🚀

[🇮🇷 توضیحات فارسی ](#-توضیحات-فارسی)

V2m is a highly customized and advanced version of the popular [v2rayNG](https://github.com/2dust/v2rayNG) Android client, specifically engineered to bypass severe network censorship and DPI (Deep Packet Inspection) systems.

This project is powered by a custom-modified **Xray-core**, developed and maintained by [@patterniha](https://github.com/patterniha). 

## ✨ Key Features & Improvements

*   **Fragment policy (hard ban):** TCP/TLS fragmentation and UDP-noise masks are deliberately never emitted in this build; they are stripped from every config (unified and Custom JSON) because they break ClientHello/QUIC on Iranian networks.
*   **Unsafe Fingerprint Support:** Fully supports the `unsafe` uTLS fingerprint for maximum camouflage and bypassing client hello analysis.
*   **Smart Routing:** Intelligent injection of core settings without breaking default VPN policies (Per-App proxy, Local DNS, etc. remain fully functional).
*   **Modern UI:** Rebuilt and customized User Interface for a better, smoother experience.

*   Powered by Project X (Xray-core).

---

# 🇮🇷 توضیحات فارسی

برنامه **V2m** یک نسخه کاملاً شخصی‌سازی شده و پیشرفته از کلاینت محبوب [v2rayNG](https://github.com/2dust/v2rayNG) برای سیستم‌عامل اندروید است. این نسخه با هدف عبور از فیلترینگ شدید و سیستم‌های بازرسی عمیق بسته‌ها (DPI) بهینه‌سازی شده است.

موتور محرک این برنامه، نسخه اصلاح‌شده‌ای از **Xray-core** است که توسط  [@patterniha](https://github.com/patterniha) توسعه یافته است.

## ✨ قابلیت‌ها و تغییرات کلیدی

*   **سیاست Fragment (ممنوعیت قطعی):** Fragment و UDP-noise در این نسخه عمداً هرگز ارسال نمی‌شوند و از تمام کانفیگ‌ها (unified و Custom JSON) حذف می‌شوند، چون ClientHello/QUIC را در شبکه‌های ایران خراب می‌کنند.
*   **فینگرپرینت Unsafe:** پشتیبانی از فینگرپرینت `unsafe` جهت مخفی‌سازی بهتر ترافیک و شبیه‌سازی دقیق‌تر کلاینت‌ها.
*   **تزریق هوشمند کانفیگ:** حفظ تمامی عملکردهای پیش‌فرض برنامه (مثل تونل‌زنی اسپلیت/Per-App Proxy و DNSهای محلی) در کنار اعمال تنظیمات سفارشی کاربر.
*   **رابط کاربری اختصاصی:** طراحی مدرن، روان و اختصاصی منوها و صفحه‌ی اصلی.

