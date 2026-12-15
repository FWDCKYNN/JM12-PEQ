# Riset Project PEQ JCally JM12 (tanpa flash firmware)

Tanggal: 2026-12-16

## Tujuan

Aplikasi Android lokal yang berfungsi sebagai remote PEQ untuk JCally JM12
(chip KT02H20, sama dengan FiiO JA11). Firmware JM12 tidak diganti.
Setting PEQ ditulis lewat USB HID dan disimpan permanen di flash DAC.

## Fakta terverifikasi dari sumber publik

- JM12: VID `0x31b2`, PID `0x0111`, nama USB `KT02H20 HIFI Audio`.
- PEQ 5 band: peak (PK), low shelf (LS), high shelf (HS).
- Batas aman menurut Contour (diuji di hardware JM12): gain -12..+12 dB
  (shelf -6..+6 dB), Q 0.2..10 (shelf 0.7..1.0), frekuensi 20 Hz..20 kHz.
- EQ tersimpan di DAC, tetap aktif setelah dicabut dan di perangkat lain.
- Setelah save, JM12 lepas dari USB 1-3 detik lalu muncul lagi.
- JM12 baru: EQ dalam keadaan off; penulisan pertama menyalakannya.
- Global gain JM12: -18..+3 dB, langkah 1.5 dB (menurut Contour).
  Ini berbeda dari JA11 (-12..+12 dB menurut ja11-config), jadi
  implementasi harus mengikuti batas JM12, bukan JA11.

## Koreksi penting setelah audit kode sumber (Contour, Apache-2.0)

Ada DUA protokol berbeda di chip yang sama:

1. **Firmware stok JM12** memakai protokol register KT Micro:
   - HID interface 3, report ID `0x4B`, payload 10 byte.
   - Byte 0 = nomor register, byte 4 = operasi
     (`0x52` baca, `0x57` tulis, `0x53` save), nilai 4 byte di byte 6-9.
   - Register `0x24` = saklar EQ (2=off, 3=on).
   - Band mulai `0x26`, dua register per band:
     gain+frekuensi, lalu Q+tipe. Tipe: 0=PK, 3=LS, 4=HS.
   - Gain disimpan persepuluh dB little-endian; frekuensi register =
     setengah frekuensi sebenarnya (desain biquad 24 kHz, stream 48 kHz);
     Q disimpan per-seribu.
   - Register `0x3B` = global gain analog, langkah 1-15,
     1.5 dB per langkah, -18..+3 dB, unit dikirim di langkah 9 (-6 dB).
   - Register `0x66` bukan preamp (diukur tidak mengubah level),
     jangan ditulis.
   - Setelah SAVE, unit lepas dari USB sekitar 0.8 detik lalu kembali.
     Kadang gagal kembali sampai dicabut-colok (2 dari ~45 save di Mac).
   - Teruji Contour 2026-11-10 di JM12 firmware 1.0.1, termasuk
     persistensi setelah cabut-colok dari HP Android.

2. **Firmware JA11** memakai protokol FiiO (`aa 0a ...`, report ID 0x02)
   yang didokumentasikan ja11-config di bawah. Protokol ini hanya
   berlaku kalau JM12 sudah di-flash firmware JA11, yang justru kita
   hindari. Jadi implementasi kita mengikuti protokol register stok.

## Protokol HID KT02H20 (dari ja11-config, EUPL-1.2)

- Report ID output: `0x02`, lewat interrupt OUT endpoint.
- Respons: input report lewat interrupt IN endpoint, diawali report ID.
- Paket tulis: `aa 0a 00 00 <cmd> <len> [payload] ee`
- Paket baca/respons: `bb 0b 00 00 <cmd> <sub> [payload] ee`
- Perintah penting:
  - 21 (0x15) FILTER_PARAMS: tulis satu band, payload 8 byte:
    `[index][gain BE x10][freq BE Hz][Q BE x100][type]`
    type: 0=PK, 1=LSQ, 2=HSQ. Band nonaktif ditulis gain 0.
  - 23 (0x17) GLOBAL_GAIN: baca/tulis, nilai x2560 little-endian.
  - 24 (0x18) APPLY: commit ke RAM (langsung terdengar).
  - 25 (0x19) SAVE_FLASH: simpan permanen. Catatan: kode ja11-config
    sendiri memberi komentar perintah ini mungkin sama dengan gain mode,
    jadi wajib diverifikasi di JM12 asli sebelum dipakai.
  - 17 (0x11) DAC_FILTER: jangan disentuh di versi awal. Ada laporan
    register filter/preamp di sebagian firmware KT02H20 bisa mengunci
    kontrol volume.
- Jeda antar penulisan band: 25 ms, lalu APPLY.

## Yang dibutuhkan

### Dari Sigir
- HP Android 9+ dengan USB host (OTG). JM12 langsung colok USB-C.
- JM12 + IEM buat pengujian nyata (aku tidak punya hardware-nya).
- Model IEM + target suara, buat preset pertama.
- Akun GitHub yang sudah ada, buat build APK via GitHub Actions.

### Teknis (disiapkan Muse)
- Kotlin native + Jetpack Compose, satu activity, tanpa dependency berat.
- Android USB Host API: UsbManager, izin USB, claim interface HID,
  bulkTransfer ke endpoint interrupt IN/OUT. Tanpa root.
- device_filter.xml berisi VID/PID JM12 agar app bisa auto-launch.
- Unit test untuk encode/decode paket (golden bytes dari protokol).
- GitHub Actions: build debug APK + jalankan unit test tiap push.

## Yang belum pasti, wajib diverifikasi di perangkat asli

1. Nomor interface HID dan alamat endpoint JM12 (dibaca saat runtime,
   app versi pertama menampilkan daftar interface/endpoint).
2. Panjang report persis dan kebutuhan padding ke 64 byte.
3. Perintah EQ on/off di firmware stok JM12 (Contour punya, ja11-config
   tidak membahasnya).
4. Perilaku SAVE_FLASH di JM12 stok + disconnect 1-3 detik setelahnya.
5. Global gain: apakah menulisnya aman untuk kontrol volume JM12 stok.
6. Batas gain/Q/freq yang benar-benar diterima firmware stok.

## Rencana bertahap (aman dulu)

1. App baca-saja: deteksi JM12, tampilkan interface/endpoint, baca 5 band
   + global gain, tampilkan log paket hex. Tidak menulis apa pun.
2. Cadangan otomatis hasil bacaan pertama ke penyimpanan HP.
3. Tulis satu band ke RAM saja (tanpa save flash), dengarkan, baca ulang.
4. UI lengkap 5 band + grafik kurva + preset lokal + import AutoEq.
5. Save flash + verifikasi cabut-colok.

## Referensi

- Ircama/ja11-config (EUPL-1.2): protokol HID KT02H20.
- Chronosauros/contour (Apache-2.0): app Android, dukungan JM12 teruji.
- jeromeof/devicePEQ: handler KT Micro untuk WebHID.
