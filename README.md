# JM12 PEQ

Aplikasi Android native untuk membaca dan menulis PEQ 5 band ke JCally JM12
(chip KT02H20, firmware stok) lewat USB HID. Tanpa flash firmware, tanpa PC.

Settingan ditulis ke register DSP dan disimpan permanen di DAC, jadi tetap
aktif setelah dicabut dan di perangkat lain.

## Cara pakai

1. Install APK, colok JM12 ke HP (USB-C, HP harus mendukung USB host/OTG).
2. Tekan **Baca dari DAC**, setujui izin USB. Bacaan pertama otomatis
   tersimpan sebagai cadangan di HP.
3. Atur 5 band, saklar EQ, dan global gain.
4. Tekan **Kirim + Simpan permanen**. DAC lepas dari USB sebentar setelah
   simpan, lalu app membaca ulang untuk verifikasi.
5. **Pulihkan cadangan** menulis kembali settingan awal.

Batas nilai mengikuti hasil pengukuran JM12: peak ±12 dB Q 0.2-10,
shelf ±6 dB Q 0.7-1.0, frekuensi 20-20000 Hz.

## Keamanan

- Hanya register terdokumentasi yang ditulis: saklar EQ `0x24`,
  band `0x26`-`0x2F`, global gain `0x3B`, perintah SAVE `0x53`.
- Setiap penulisan didahului pembacaan dan diverifikasi baca ulang.
- Perangkat `31B2:0111` selain JM12 ditolak berdasarkan nama USB.

## Kredit

Protokol register KT Micro dipelajari dari proyek open-source
[Contour](https://github.com/Chronosauros/contour) (Apache-2.0),
[devicePEQ](https://github.com/jeromeof/devicePEQ) (0BSD), dan
[ja11-config](https://github.com/Ircama/ja11-config) (EUPL-1.2).
Project ini tidak berafiliasi dengan JCally, FiiO, atau KTMicro.

## Lisensi

Copyright (C) 2026 Sigit (FWDCKYNN)

Project ini dilisensikan di bawah GNU General Public License v3.0.
Lihat file [LICENSE](LICENSE) untuk teks lengkapnya. Siapa pun boleh
memakai, mempelajari, dan mengembangkan kode ini, dengan syarat
versi ubahan yang dibagikan tetap membuka kode sumbernya di bawah
lisensi yang sama dan kredit pembuat aslinya tetap dicantumkan.
