# JM12 PEQ

Halo! Ini aplikasi Android buat membuka PEQ 5 band yang sebenarnya sudah
ada di dalam JCally JM12 (chip KT02H20), tapi selama ini tidak ada
aplikasi resminya dari JCally.

Tanpa flash firmware, tanpa PC. Cukup HP Android dan kabel USB-C.
Settingan yang kamu simpan nempel permanen di chip DAC, jadi tetap aktif
setelah dicabut, dan tetap ikut waktu JM12 dicolok ke perangkat lain,
termasuk iPhone.

Dibuat oleh individual modal HP doang, dibantu Muse AI. Gratis, buat
berbagi ke komunitas.

## Cara pakai

1. Install APK, colok JM12 ke HP (HP harus mendukung USB host/OTG,
   Android 9 ke atas).
2. Tekan **Muat setting DAC**, setujui izin USB. Bacaan pertama otomatis
   tersimpan sebagai cadangan, jadi settingan bawaanmu aman.
3. Atur 5 band EQ dan preamp sesukamu. Geser slider atau ketik angkanya
   langsung.
4. Tekan **Save**, pilih **Simpan ke chip DAC (permanen)**. DAC akan
   lepas dari USB sebentar, itu normal. Aplikasi lalu membaca ulang
   untuk memastikan settingan benar-benar tersimpan.
5. Mau balik ke awal? Tekan **Pulihkan cadangan**.

Ada juga preset dan impor AutoEq kalau mau cepat.

Catatan kecil: slider di aplikasi itu cuma editor, suara baru berubah
setelah Save berhasil. Matikan Dolby Atmos / EQ bawaan HP biar tidak
dobel proses.

Batas nilai mengikuti hasil pengukuran JM12: peak ±12 dB Q 0.2-10,
shelf ±6 dB Q 0.7-1.0, frekuensi 20-20000 Hz. Preamp melangkah 1,5 dB
karena itu batas hardware chip-nya.

## Keamanan

- Tidak ada flash firmware. Yang ditulis hanya register PEQ yang sudah
  terdokumentasi dan teruji: saklar EQ `0x24`, band `0x26`-`0x2F`,
  global gain `0x3B`, dan perintah SAVE `0x53`.
- Setiap penulisan didahului pembacaan dan diverifikasi dengan baca
  ulang. Kalau DAC tidak kembali setelah simpan, cabut-colok lalu muat
  lagi settingnya.
- Perangkat lain yang USB ID-nya sama (`31B2:0111`) ditolak berdasarkan
  nama USB, jadi tidak akan salah sasaran.

## Kredit

Cara bicara ke chip-nya dipelajari dari proyek open-source
[Contour](https://github.com/Chronosauros/contour) (Apache-2.0),
[devicePEQ](https://github.com/jeromeof/devicePEQ) (0BSD), dan
[ja11-config](https://github.com/Ircama/ja11-config) (EUPL-1.2).
Terima kasih buat mereka yang sudah membuka jalannya.

Project ini tidak berafiliasi dengan JCally, FiiO, atau KTMicro.

## Lisensi

Copyright (C) 2026 FWDCKYNN

Project ini dilisensikan di bawah GNU General Public License v3.0.
Lihat file [LICENSE](LICENSE) untuk teks lengkapnya. Siapa pun boleh
memakai, mempelajari, dan mengembangkan kode ini secara gratis, dengan
syarat versi ubahan yang dibagikan tetap membuka kode sumbernya di
bawah lisensi yang sama dan kredit pembuat aslinya tetap dicantumkan.
