# Maha Video Downloader v2.0 (Advanced Android Studio Project)

**Maha Video Downloader** एक एडवांस, फुल-फीचर्ड Android वीडियो डाउनलोडर प्रोजेक्ट है (Kotlin + Material 3 + OkHttp + Coroutines + Media3 ExoPlayer)।

## एडवांस फीचर्स (Advanced Features)
1. **Smart Link & Webpage Parser**: डायरेक्ट वीडियो लिंक (`.mp4`, `.webm`, `.mkv`), HLS (`.m3u8`), DASH (`.mpd`) या सामान्य वेबपेज URL पेस्ट करने पर ऑटोमैटिक `<video>`, `<source>`, और `og:video` मेटाडेटा से वीडियो ढूंढता है।
2. **Format & Quality Selector (180p / 360p / 480p / 720p / 1080p)**: HLS (`.m3u8`) और DASH (`.mpd`) मैनिफेस्ट से उपलब्ध सभी रेज़ोल्यूशन और फाइल साइज निकालकर BottomSheet में दिखाता है।
3. **In-App Browser + Play-to-Detect**: बिल्ट-इन WebView ब्राउज़र में नेटवर्क इंटरसेप्शन + JavaScript `<video>` प्ले इवेंट डिटेक्शन है — जैसे ही कोई नॉन-DRM वीडियो प्ले होता है, फ्लोटिंग डाउनलोड बटन तुरंत एक्टिव हो जाता है। (Desktop Mode टॉगल सहित)
4. **Multi-Threaded Fast Downloader (HTTP Range)**: बड़ी फाइलों के लिए 4-थ्रेड पैरेलल डाउनलोडिंग (जहाँ सर्वर `Accept-Ranges` सपोर्ट करता है), लाइव स्पीड (MB/s), और **Pause / Resume / Cancel** सपोर्ट।
5. **Large File & Scoped Storage Safe**: 64KB स्ट्रीमिंग बफ़र और `MediaStore` इंटीग्रेशन के साथ बड़ी से बड़ी वीडियो फाइल बिना RAM क्रैश हुए सीधे फोन की गैलरी (`Movies/MahaVideoDownloader`) में सेव होती है।
6. **Built-in Media3 ExoPlayer + Share/Delete**: डाउनलोड किए गए वीडियो को ऐप के अंदर ही प्ले करें, शेयर करें या डिलीट करें।

> **DRM नोट**: यह ऐप केवल नॉन-DRM और यूज़र द्वारा अधिकृत पब्लिक मीडिया स्ट्रीम्स के लिए है। DRM-प्रोटेक्टेड (Widevine/PlayReady/SAMPLE-AES) स्ट्रीम्स को सुरक्षित रूप से स्किप किया जाता है।

## APK कैसे बनाएं (How to Build APK)
1. इस `.zip` फाइल को Extract करें।
2. **Android Studio** (Iguana / Jellyfish / Ladybug या नया वर्ज़न) में `MahaVideoDownloader` फ़ोल्डर खोलें।
3. इंटरनेट चालू रखकर **Gradle Sync** पूरा होने दें।
4. **Build -> Build Bundle(s) / APK(s) -> Build APK(s)** पर क्लिक करें।
5. तैयार APK `app/build/outputs/apk/debug/app-debug.apk` में मिल जाएगा।
