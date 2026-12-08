# IING-STD Remote Control V1.1

Aplikasi Android 10–16 untuk bantuan jarak jauh dengan persetujuan di HP yang dibagikan. Satu APK, dua peran. Tanpa root, iklan, akun aplikasi, atau layanan relay.

## Pasangkan dua HP

1. Pasang APK di kedua HP. Hubungkan ke Wi-Fi lokal yang sama atau ke jaringan privat Tailscale yang sama.
2. Di HP tujuan, pilih **Mulai berbagi** dan izinkan notifikasi serta berbagi layar Android. Jika ingin mengizinkan kontrol, aktifkan layanan **Kontrol sesi IING-STD** di Aksesibilitas.
3. Di HP pengendali, cari HP melalui **Cari HP di Wi-Fi lokal** atau masukkan IP Wi-Fi/Tailscale. Lalu isi PIN dan fingerprint SHA-256 yang ditampilkan HP tujuan. Cocokkan fingerprint dari perangkat atau kanal tepercaya.
4. Ketuk **Hubungkan**. Di HP tujuan, buka **Tinjau permintaan sesi**, cocokkan alamat pengendali, lalu pilih akses lihat layar atau layar dan kontrol.
5. Akhiri dari tombol **Putus** di HP pengendali atau **Hentikan** pada notifikasi HP tujuan.

## Implementasi

- TLS 1.2/1.3 dan sertifikat lokal Android Keystore. Pengendali memeriksa fingerprint penuh sebelum PIN dikirim.
- PIN sekali pakai, 2 menit, maksimal lima kegagalan per aktivasi. Pemilik HP tujuan memilih izin ulang untuk setiap sesi.
- Streaming gambar JPEG sampai sekitar delapan frame per detik pada sisi maksimum 960 piksel. Rotasi memakai resize VirtualDisplay. Layar aman Android dapat tampil hitam.
- Kontrol ketuk, swipe, Home, dan Back. Service aksesibilitas tidak meminta kemampuan membaca isi jendela atau bidang input. Ketik lewat keyboard layar HP tujuan. Sesi berakhir ketika layar tujuan mati, koneksi terputus, atau 30 menit telah berlalu. Pakai V1.1 di kedua HP karena protokol berubah.
- Suhu yang ditampilkan adalah suhu baterai dari Android. Penemuan otomatis memakai mDNS, dengan IP manual untuk Wi-Fi yang memblokir multicast dan Tailscale. Gunakan port TCP 38741 di jaringan privat.
- Tidak ada server eksternal atau izin berbagi layar yang dipakai ulang. Sesi berakhir saat koneksi terputus.
- CI mengompilasi APK release tanpa kunci privat. Tanda tangani dengan kunci rilis di luar repo sebelum distribusi. Kunci rilis berbeda dari sertifikat debug V1.0.

## Build

JDK 17, Gradle 8.9, Android SDK 35. Jalankan `bash tests/run.sh` dan `gradle :app:assembleRelease`. GitHub Actions menjalankan pemeriksaan protokol, memeriksa APK release dan menyediakan artefak unsigned. Uji pada dua HP fisik masih diperlukan untuk jalur MediaProjection, Aksesibilitas, penemuan Wi-Fi, dan Tailscale.

## Play Protect

Kontrol gestur masih memakai layanan aksesibilitas Android dengan persetujuan eksplisit. Play Protect dapat tetap membatasi pemasangan melalui browser. Tanda tangan rilis tidak menjamin persetujuan Play Protect.
