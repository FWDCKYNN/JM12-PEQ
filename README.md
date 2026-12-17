# JM12 PEQ

JM12 PEQ adalah aplikasi Android untuk mengakses parametric equalizer
5 band yang terintegrasi pada JCally JM12 (chip KT02H20). Fitur PEQ
tersebut tersedia di perangkat keras, namun JCally tidak menyediakan
aplikasi resmi untuk mengonfigurasinya. Aplikasi ini mengisi celah
tersebut.

Konfigurasi dilakukan langsung dari ponsel Android melalui USB-C,
tanpa PC dan tanpa memodifikasi firmware. Pengaturan yang disimpan
ditulis secara permanen ke memori chip DAC, sehingga tetap aktif
setelah perangkat dilepas dan tetap berlaku saat JM12 digunakan pada
perangkat lain, termasuk iPhone.

## Fitur

- Editor PEQ 5 band (peak, low shelf, high shelf) dengan kurva respons
  frekuensi langsung.
- Kontrol preamp (global gain) sesuai langkah perangkat keras chip.
- Pembacaan pengaturan aktif dari DAC dan pencadangan otomatis pada
  pembacaan pertama.
- Verifikasi baca ulang setelah penyimpanan untuk memastikan
  pengaturan benar-benar tersimpan di chip.
- Preset lokal serta impor preset dari file dan teks format AutoEq /
  Squiglink, termasuk baris `Preamp:`.

## Persyaratan

- Android 9 atau lebih baru.
- Ponsel mendukung USB host/OTG.
- JCally JM12 asli (USB ID `31B2:0111`, nama USB
  `KT02H20 HIFI Audio`).

## Cara penggunaan

1. Pasang APK, lalu hubungkan JM12 ke ponsel.
2. Tekan **Muat setting DAC** dan setujui izin USB. Bacaan pertama
   tersimpan otomatis sebagai cadangan pengaturan bawaan.
3. Atur 5 band EQ dan preamp. Nilai dapat diubah melalui slider atau
   diketik langsung.
4. Tekan **Save**, lalu pilih **Simpan ke chip DAC (permanen)**. DAC
   akan terlepas dari USB sesaat selama proses penyimpanan; ini
   normal. Aplikasi kemudian membaca ulang pengaturan untuk
   verifikasi.
5. Untuk mengembalikan pengaturan awal, gunakan **Pulihkan cadangan**.

Catatan: perubahan pada editor baru diterapkan ke suara setelah
penyimpanan berhasil. Nonaktifkan Dolby Atmos dan EQ bawaan ponsel
untuk menghindari pemrosesan ganda.

Batas nilai mengikuti hasil pengukuran JM12: peak ±12 dB dengan Q
0,2–10, shelf ±6 dB dengan Q 0,7–1,0, frekuensi 20–20000 Hz. Preamp
bergerak dalam langkah 1,5 dB sesuai batas perangkat keras chip.

## Keamanan

- Tidak ada flashing firmware. Penulisan dibatasi pada register PEQ
  yang terdokumentasi dan teruji: saklar EQ `0x24`, band
  `0x26`–`0x2F`, global gain `0x3B`, dan perintah SAVE `0x53`.
- Setiap penulisan didahului pembacaan dan diverifikasi dengan baca
  ulang. Apabila DAC tidak kembali setelah penyimpanan, cabut dan
  colok kembali, lalu muat ulang pengaturannya.
- Perangkat lain dengan USB ID yang sama (`31B2:0111`) ditolak
  berdasarkan nama USB untuk mencegah salah sasaran.

## Kredit

Protokol komunikasi chip dipelajari dari proyek open-source
[Contour](https://github.com/Chronosauros/contour) (Apache-2.0),
[devicePEQ](https://github.com/jeromeof/devicePEQ) (0BSD), dan
[ja11-config](https://github.com/Ircama/ja11-config) (EUPL-1.2).

Proyek ini tidak berafiliasi dengan JCally, FiiO, atau KTMicro.

## Lisensi

Copyright (C) 2026 FWDCKYNN

Proyek ini dilisensikan di bawah GNU General Public License v3.0.
Lihat file [LICENSE](LICENSE) untuk teks lengkapnya. Kode ini dapat
digunakan, dipelajari, dan dikembangkan, dengan syarat versi ubahan
yang dibagikan tetap membuka kode sumbernya di bawah lisensi yang sama
dan kredit pembuat aslinya tetap dicantumkan.
