# AesirRecorder 0.3.1

Minecraft Java **1.21.11 / Fabric / Java 21** istemci modu. Eski 0.2.0 / 0.3.0 JAR'ını mods klasöründen kaldır; aynı mod kimliği kullanılır. Kayıtların silinmesine gerek yok.

## Kurulum (GitHub)

1. ZIP'i ayıkla. ZIP'in kökünde `build.gradle`, `settings.gradle`, `gradle.properties`, `src` ve `.github` bulunur.
2. Yeni bir GitHub deposu oluştur. Ayıklanan klasörün içindeki dosyaları VE klasörleri (özellikle `src` ve `.github`) deponun köküne yükle. ZIP'i tek dosya olarak yükleme. Eski depo kullanılacaksa eski kaynakları ve iş akışlarını karıştırma.
3. Actions > Build AesirRecorder > Run workflow (veya push sonrası otomatik çalışmasını bekle). Derleme Java 21 ve Gradle 9.2.1 ile çalışır. JAR içinde Fabric metadata ve mod sınıfları kontrol edilir.
4. Başarılı çalışmanın Artifacts bölümünden AesirRecorder-JAR arşivini indir. Ayıkla. `aesir-recorder-0.3.1.jar` dosyasını AesirLauncher'ın mods klasörüne koy.
5. Fabric Loader 0.18.4+ ve Minecraft 1.21.11'e uygun Fabric API kurulu olmalı. FFmpeg'in PATH'te olduğundan emin ol (CMD: `ffmpeg -version`).

Alternatif: Java 21 JDK ve Gradle 9.2.1+ kuruluysa ayıklanan klasörde BUILD-WINDOWS.bat çalıştır. JAR build/libs içinde oluşur.

## Kullanım

- Dünyaya gir ve **F8** tuşuna bas.
- 720p veya 1080p; 30 veya 60 FPS; 8, 12 veya 20 Mbps hedef bitrate.
- Kaydı başlat. Menü kapanır. Sol üstte REC ve süre gösterilir. Kaydı durdurmak için F8 ve Kaydı durdur.
- MP4 tamamlanana kadar bekle. F8 paneli hem geçen süreyi hem yazılan video karelerinin süresini gösterir.
- **Kayıt klasörünü aç** Minecraft'ın gerçek oyun dizinindeki AesirRecorder klasörünü açar.
- **Son videoyu aç** tamamlanmış en yeni MP4'ü varsayılan video oynatıcısında açar.
- **Durumu kopyala** tam durum/hata mesajı ve kayıt klasörü yolunu panoya kopyalar.
- **Oyun + Voice Chat sesi: Açık/Kapalı** tek ayardır. Ses varsayılan olarak kapalıdır; açınca sistem sesi kaydedilmeye çalışılır.
- **REC simgesi: Açık/Kapalı** oyun içi göstergeyi açıp kapatır. F8 ekranındaki durum ve sayaç her zaman görünür. Ayarlar sonraki açılışta korunur.

## Ses

Sistem sesi açık seçilirse Windows'ta öncelikle Minecraft'ın zaten sağladığı JNA ile yerel WASAPI loopback kullanılır. FFmpeg'in WASAPI giriş desteği gerekmez ve varsayılan ses çıkış aygıtı yakalanır. Başarısız olursa DirectShow Stereo Mix denenir; iki yöntem de başarısız olursa video sessiz kaydedilir. Oyun ve Simple Voice Chat sesleri aynı varsayılan oynatma çıkışında olmalıdır; ayrı ayrı yakalanmaz. Bu yöntem o aygıtta oynatılan diğer uygulamaların seslerini de içerebilir. Mikrofon ayrı yakalanmaz. Konuşanların izniyle kayıt yap ve özel bildirimleri kapat. Ses ayarı kayıt başlamadan seçilir, REC simgesi ise kayıt sırasında da değiştirilebilir.

## Sınırlar

- Görüntü, Minecraft'ın ScreenshotRecorder framebuffer API'siyle render sonunda alınır. Oyun FPS'i veya kodlama hızı düşükse görüntü kareleri tekrarlanabilir; hedef FPS gerçek yakalama hızı garantisi değildir.
- F8 ayar paneli açıkken son oyun karesi tekrar kullanılır. Kayıt sırasında pencere boyutunu değiştirme.
- Video kodlama ve müzik/ses birleştirme arka plandadır. 1080p60 ağır olabilir; 720p30 ile başlamak mantıklı.
- Normal durdurma MP4'ü tamamlar. Minecraft'ı kapatmadan önce kaydın tamamlanmasını bekle. Bir hata halinde kurtarılabilir geçici .part.mp4 dosyaları kalabilir.
- Başarılı sonuç için FFmpeg çıkış kodu, dosya ve kare sayısı kontrol edilir; başarısız kayıtta tam hata panelden kopyalanabilir.

## Doğrulama

Java 21 ile bağımsız EncodingSession, WaveFile ve WindowsLoopback sınıfları JNA 5.17.0 kullanılarak derlendi. 720p/30 FPS H.264 sentetik görüntü testi başarılı. İlk kareden önce iptal testi başarılı. Sentetik 48 kHz iki kanallı WAVEFORMATEXTENSIBLE float WAV oluşturuldu ve FFmpeg ile H.264/AAC MP4'e birleştirildi; FFprobe iki adet 2 saniyelik ses/görüntü akışını doğruladı. GUID byte düzeni de test edildi.

Minecraft içi oyun testi, tam Fabric Gradle derlemesi ve gerçek Windows WASAPI/DirectShow ses kaydı henüz doğrulanmadı. Önceki yerel Gradle denemesinde Fabric Loom bağımlılığı çözülemedi; GitHub Actions'taki sonuç ayrıca kontrol edilmelidir.
