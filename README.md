# Universal Pult

Android telefonu evdəki cihazların pultuna çevirən proqram. Azərbaycan, türk, rus və ingilis dillərindədir.

**[Proqramı yüklə (APK)](https://github.com/KenanNeb/UniversalRemoteController/raw/apk/UniversalPult.apk)**, Android 8 və yuxarı.

1. Linki Android telefonda aç, faylı yüklə və üstünə bas.
2. Telefon soruşanda brauzerə "naməlum mənbədən quraşdırma" icazəsi ver.
3. Proqramı aç, **Cihaz əlavə et** seç.

Yeni versiya quraşdırılmırsa, əvvəl köhnəsini sil: hər yığım ayrı sınaq açarı ilə imzalanır.

## Nəyi idarə edir

| Necə | Cihazlar | Nə lazımdır |
|---|---|---|
| **İnfraqırmızı** | Televizor, kondisioner, səs sistemi, TV boks, proyektor, DVD, ventilyator, qızdırıcı, işıq | Telefonda infraqırmızı göndərici, **və ya** şəbəkədə Broadlink RM / Tasmota IR qutusu |
| **Wi‑Fi** | Aşağıdakı siyahı | Telefon və cihaz eyni şəbəkədə |
| **Bluetooth** | Klaviatura qəbul edən televizor, TV boks, kompüter | Android 9 və yuxarı |
| **Fayl** | Flipper Zero formatında istənilən `.ir` faylı | |

İnfraqırmızı bazada 405 kondisioner modeli (137 marka) və 400-dən çox adi pult var. Marka məlum deyilsə, proqram kodları növbə ilə yoxlayır.

### Wi‑Fi ilə işləyənlər

| Cihaz | Qoşulma |
|---|---|
| Android TV / Google TV (Xiaomi, TCL, Sony, Philips, Hisense, Chromecast və s.) | Ekrandakı kod |
| Samsung 2016 və sonrası; Samsung 2010–2013 | Televizorda icazə |
| LG webOS (2014 və sonrası) | Televizorda icazə |
| Sony Bravia | Ekrandakı kod |
| Philips 2010–2015, Panasonic Viera (şifrəsiz modellər) | Birbaşa |
| Vizio SmartCast | Ekrandakı kod |
| Fire TV və ADB açıq olan Android bokslar | Ekranda icazə |
| Roku, Kodi, Enigma2 (Dreambox, VU+) | Birbaşa / ad və parol |
| DLNA/UPnP səs cihazları, Yamaha MusicCast, Denon/Marantz, Onkyo/Pioneer | Birbaşa |
| Philips Hue | Körpünün düyməsi |
| Yeelight, WiZ, LIFX, Tasmota, Shelly | Birbaşa (cihazda yerli idarə açıq olmalıdır) |

Proqram yalnız yerli şəbəkə ünvanları ilə danışır və heç nəyi internetə göndərmir.

### Nə sınaqdan keçib

Avtomatik sınaqlar davam edir.

## Developer notes

- `core`: plain Kotlin, no Android. Infrared encoders, the code database reader, all network protocols, discovery. `URC_CORE_ONLY=1 ./gradlew :core:test` runs its tests without an Android SDK.
- `app`: Jetpack Compose user interface and the Android parts (infrared sender, Bluetooth HID, storage).
- `tools/build_irdb.py`: rebuilds the infrared database from its open sources; `tools/tv_codes.py` is the hand-written table of TV families.
- GitHub Actions builds the app, runs it on Android 10 and 15 emulators and puts the APK on the `apk` branch.

Sources and licences: [LICENSES.md](LICENSES.md).
