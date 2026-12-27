# Universal Pult

Telefonu evdəki cihazların pultuna çevirən proqram: televizor, kondisioner, tozsoran, lampa, dron, oyuncaq maşın və s. Android və iPhone üçündür; Azərbaycan, türk, rus və ingilis dillərindədir.

## Quraşdırma

**Android** (8 və yuxarı): **[UniversalPult.apk](https://github.com/KenanNeb/UniversalRemoteController/raw/apk/UniversalPult.apk)**

1. Linki Android telefonda aç, faylı yüklə və üstünə bas.
2. Telefon soruşanda brauzerə "naməlum mənbədən quraşdırma" icazəsi ver.
3. Yeni versiya quraşdırılmırsa, əvvəl köhnəsini sil: hər yığım ayrı sınaq açarı ilə imzalanır.

**iPhone** (iOS 15 və yuxarı): **[UniversalPult.ipa](https://github.com/KenanNeb/UniversalRemoteController/raw/apk/UniversalPult.ipa)**

1. Faylı Windows kompüterə yüklə, [Sideloadly](https://sideloadly.io) proqramını quraşdır və iPhone-u kabel ilə qoş.
2. `.ipa` faylını Sideloadly pəncərəsinə at, Apple ID yaz, **Start** bas. Pulsuz Apple ID bəs edir.
3. iPhone-da **Parametrlər > Ümumi > VPN və cihaz idarəsi** bölməsində öz Apple ID-ni təsdiqlə, sonra **Parametrlər > Gizlilik və təhlükəsizlik > Tərtibatçı rejimi**-ni yandır.
4. Pulsuz Apple ID ilə proqram 7 gün işləyir; sonra 2-ci addımı təkrarla, cihazların yadda qalır.

## Nəyi idarə edir

| Necə | Cihazlar | Nə lazımdır | Android | iPhone |
|---|---|---|---|---|
| **İnfraqırmızı** | Televizor, kondisioner, səs sistemi, TV boks, proyektor, DVD, ventilyator, qızdırıcı, işıq, tozsoran, oyuncaq | Telefonun öz infraqırmızı işığı | ✓ | – |
| | | Telefona taxılan adapter (aşağıda) | ✓ | ElkSmart / Ocrustar |
| | | Səs yuvasına taxılan adapter | ✓ | ✓ |
| | | Şəbəkədə Broadlink RM və ya Tasmota IR qutusu | ✓ | ✓ |
| **Wi‑Fi** | Aşağıdakı siyahı | Telefon və cihaz eyni şəbəkədə | ✓ | ✓ |
| **Bluetooth pult** | Klaviatura qəbul edən televizor, TV boks, kompüter | Android 9 və yuxarı | ✓ | – |
| **Sürmək** | Tello dron, Syma S107/S105 vertolyot, LEGO, Sphero, Arduino maşını | Cihazdan asılıdır | ✓ | ✓ |
| **Fayl** | Flipper Zero formatında istənilən `.ir` faylı | | ✓ | ✓ |

### Telefona taxılan infraqırmızı adapter

Adapteri taxan kimi proqram onu özü tanıyır; Android bir dəfə icazə soruşur. Tanınanlar:

- **ElkSmart / Ocrustar** (USB nömrəsi 045C ilə başlayır; EKX5S-T və oxşar kiçik adapterlər): göndərir, həm də köhnə pultun düymələrini öyrənir.
- **Tiqiaa / ZaZa** (10C4:8468, 045E:8468): göndərir, yalnız Android.

Tanınmayan adapterin nömrələri **Parametrlər** ekranında görünür: həmin ekranın şəklini göndərsən, onu da əlavə etmək olar. iPhone proqrama yalnız Apple-ın öz protokolu ilə danışan adapterləri göstərir, ona görə bəzi adapterlər iPhone-da görünməyə bilər.

### Tozsoran, dron və oyuncaqlar

| Cihaz | Necə |
|---|---|
| iRobot Roomba (Wi‑Fi olan modellər) | Wi‑Fi, tozsoranın düyməsi ilə qoşulur |
| Valetudo quraşdırılmış tozsoranlar | Wi‑Fi |
| Xiaomi / Roborock (köhnə miIO protokolu) | Wi‑Fi, 32 işarəlik "token" lazımdır |
| DJI / Ryze Tello dron | Telefon dronun öz Wi‑Fi şəbəkəsinə qoşulur |
| Syma S107 / S105 vertolyot, LEGO Power Functions | İnfraqırmızı |
| LEGO Powered Up / Technic / Boost, Sphero Mini / BOLT, Arduino və ESP32 maşınları | Bluetooth |

Öz radio pultu olan oyuncaqları (2.4 GHz, 27/40 MHz) heç bir telefon idarə edə bilmir, çünki telefonda belə radio yoxdur.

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

Hər dəyişiklikdən sonra GitHub-da avtomatik yoxlanır:

- **Android 10 və 15 (virtual telefon):** proqram quraşdırılır, televizor, kondisioner və vertolyot əlavə olunur, düymələr basılır, yenidən açanda hamısı yerindədir.
- **iPhone (virtual):** 7 ekran açılır, kod bazası, yaddaş, səs və şifrəli qoşulma yoxlanır; düymələrə basılmır.
- **Protokollar:** infraqırmızı kodlar, adapter mesajları və Wi‑Fi cihazların hamısı üçün 45 avtomatik sınaq; cihazların yerində onları təqlid edən proqramlar dayanır.
- **ADB:** əsl Android sistemi ilə yoxlanıb.
- **Google TV:** virtual televizorda ekrandakı kodla tanışlıq işləyir. Ondan sonrakı idarə orada yoxlana bilmir: virtual televizor bütün proqramların qoşulmasını kəsir. Əsl televizorda yoxlanmayıb.

Əsl cihazla **yoxlanmayıb**: infraqırmızı adapterlər və telefonun öz işığı, televizor və kondisionerlər, tozsoranlar, dron, oyuncaqlar, Bluetooth. Orada nəsə işləmirsə, bu proqramın səhvi ola bilər.

## Developer notes

- `core`: Kotlin Multiplatform, no user interface. Infrared encoders, the code database reader, adapters, all network protocols, vehicles, discovery. `urc.core.sys` is the thin layer each system fills in (sockets, TLS, encryption). `URC_CORE_ONLY=1 ./gradlew :core:jvmTest` runs its tests without an Android SDK.
- `ui`: the screens, shared by both apps (Compose).
- `app`: the Android half (infrared light, USB adapters, Bluetooth, storage).
- `ios`: the iPhone half (Network.framework, External Accessory, Core Bluetooth). `tools/iphone.sh device` builds an unsigned `.ipa` on a Mac.
- `walk`: a test that walks through the Android app like a person.
- `tools/build_irdb.py`: rebuilds the infrared database from its open sources; `tools/tv_codes.py` is the hand-written table of TV families.
- GitHub Actions builds both apps, tries them in emulators and puts them on the `apk` branch.

Sources and licences: [LICENSES.md](LICENSES.md).
