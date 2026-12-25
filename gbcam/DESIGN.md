# GBCam 設計書

Sony ILCE-7R（Android 2.3.7 / API 10）上で Game Boy / Game Boy Color の ROM を
実行する自作アプリの設計メモ。現状（2.5）と既知の問題、改善経緯をまとめる。

> 状態注記: 2.5でエミュレーション60fps（表示は30Hzサンプリング）を実機確認済み。
> 音声出力は標準・Sony双方のAPIで発音を確認できず一時断念（§7・§9参照）。
> 2.5はテスト音を無効化した最終構成で、ビルド成功までを確認した
> （実機への最終確認インストールは未実施。2.4とテスト音の有無のみ差異）。

---

## 1. 目的と対象

- 目的: カメラ上の自作 Android アプリとして、GB/GBC ROM を実機で動かす。
- 対象機: ILCE-7R（SoC CXD90014 = ARM Cortex-A5 ×4、ARMv7-A）。
  アプリの ABI は `armeabi-v7a`（本命）と `armeabi`（フォールバック）。
- 最初の目標ROM: 市販の GBC ソフト（本書では扱わない）
  （CGB専用フラグ `0xC0`、カートリッジ種別 `0x10` = MBC3 + RTC（タイマ）+ 電池、
  ROM 2MiB / 128バンク、RAM 64KiB / コード `0x05`、内蔵モノラルスピーカー＋
  ヘッドホン端子あり）。

## 2. 方針決定

| 候補 | 内容 | 採用可否と理由 |
| --- | --- | --- |
| coffee-gb 旧版（移植） | MIT、高精度Javaコア（約76ファイル）。ラムダ／`java.util.Objects` 等の Java8→6/API10 移植が必要 | 正確だが移植工数が大きく、Dalvik 上の速度も未知数。今回不採用 |
| Rin（Android版） | GPLv2、API8〜、ネイティブ C++。ただし JNI が専用 Java/UI と密結合 | 移植・改造範囲が大きく見えたため不採用 |
| **gnuboy + 自作フロントエンド** | GPLv2、sys バックエンド分離。MBC3+RTC、HDMA 対応 | **採用。** コアをそのまま活かし、Android 向け sys/JNI フロントを新規実装 |

- バイナリの逆コンパイルではなく、公開ソース（gnuboy commit
  `4c2f6c441eb3b364e3c8e211ec39241718d5e189`）を vendoring して
  カメラ専用にリビルドする方式。
- ブートROM（バイナリ）は同梱しない。gnuboy の「ブートROM無しでも
  動作（起動直後レジスタから開始）」挙動を使う。

## 3. アーキテクチャ

```
┌─ Java (API 10 / Java 6) ─────────────────────────────┐
│ MainActivity   ROM一覧（SD探索＋診断表示）               │
│ EmuActivity    画面表示・キー映射・スレッド管理・保存同期    │
│ BaseActivity   PMCADemo式: 表示色深度、AppInfo通知、       │
│                ScalarInputキー → フック変換              │
│ ScalingBitmapView  PMCADemo式: パネル/フレームバッファ比補正 │
│ AudioOutput    android.media.AudioTrack (48000Hz stereo) │
└──────────────┬─────────────────────────────────────────┘
               │ JNI (initBytes / run / pauseEmu / setPad /
               │      copyFrame / save / setAudioOutput ...)
┌─ Native (gnuboy core + frontend.c) ──────────────────┐
│ frontend.c   sysバックエンド: indexed FB、パッド変換、      │
│              U8 PCM → 16bit → AudioOutput.write()       │
│ gb/ (gnuboy) CPU・LCD・メモリ(MBC1/2/3/5, RTC)・音声mix・   │
│              HDMA・タイマ・セーブ（ファイル）                │
└───────────────────────────────────────────────────────┘
```

### スレッドモデル

- **UIスレッド**: `frameTask`（Handler、約16ms周期）がFPS表示を更新する。
  描画はJava経由ではなくネイティブ側の `ANativeWindow` 直接描画（2.0〜）で、
  `copyFrame()` によるBitmap経路はフォールバックとして残る。
  FPSと区間計測（core/snd/pcm/slp）は1秒窓で集計し、画面表示と
  SDの `GBCAM/LOG.TXT` へ1秒1行で保存する（書き込みは別スレッド。512KiBに達すると
  `LOG.TXT.OLD` に移して書き直す）。
- **エミュレーションスレッド**: `Native.run()` がブロック実行し、
  ポーズ時は戻って Java 側で待機、再開で再入する。ポーズ時は
  「run() が戻った」ことを確認してからセーブ書き出し（競合回避）。
  ウィンドウへ描画中は、バッファ取得のブロックだけで速度が決まる（独自の待ちは無い）。
  描画できないとき（Bitmap経路）だけ、時刻を基準にsleepで約60fpsに合わせる。表示は隔フレームを提示し、
  emu側は約60fpsで回る（表示側の実効は約30Hz）。
- **音声**: emuスレッドは `pcm_submit()` でリングバッファへコピーするだけで
  ブロックしない。専用の音声ライタースレッドがリングから取り出して
  `AudioOutput.write()`（AudioTrack）へ書く。ただし実機では無音（§7）。

## 4. ROM の読み込み（重要: SD直接読みができない）

実機実験で判明した制約:

1. Java の `File.listFiles()` では SD 上のROMが見える。
2. しかし同じファイルを Java `FileInputStream` でもネイティブ `fopen` でも
   開けず ENOENT になる（Mac から NTFS へコピーしたファイル）。
3. アプリ内部ストレージ（`getFilesDir()`）へ2MiBコピーすると ENOSPC。

そのため現行方式は **全て Java で読み、バイト列でネイティブへ渡す**:

```
ROM選択 → Javaで読む（SD のファイル、または APK assets/game.gbc）
       → byte[] → Native.initBytes()
       → Cで malloc コピー → loader_set_memory_rom()
       → loader_init("game.gbc") → emu_reset() → emu_run()
```

- `gb/loader.c` にメモリROM経路を追加（`rom_load` の冒頭分岐のみ変更）。
- 同梱ROMは一覧の先頭に「[同梱ROM]」として出す。SD から読めないときは
  エラーを表示し、同梱ROMへ自動では切り替えない（別のゲームが始まるため）。
- APK同梱ROMは任意（`GBCAM_ROM=/path/to/file.gbc ./build-gbcam.sh`）。
  ROM実体・assets・`.so`・APKは `.gitignore` 済みでリポジトリには入れない。
- SD ROM探索（`MainActivity.collect`）は「そのディレクトリのファイルを
  先に拾う2フェーズ方式」。DCIM/PRIVATE等の巨大ツリー再帰で予算を
  食い潰さないよう対象外にしている。拡張子判定は `isFile()` に依存しない。

## 5. セーブデータ

- 電池RAM: ネイティブの `getSaveData()` / `setSaveData()`（`ram.sbank` の
  コピー）で Java と受け渡し、Java が SD の `GBCAM/saves/<セーブ名>.sav` へ書く／読む。
  ネイティブのファイルセーブ（`.sav`）も内部savesへ並行して書かれる。
- RTC: 内部savesの `<セーブ名>.rtc`（小さいテキスト）をネイティブが読み書きし、
  Java が SD の `GBCAM/saves/<セーブ名>.rtc` と同期する。
- アプリ削除→再インストールのたびに内部データは消えるため、
  SD側 `GBCAM/saves/` を正として同期する設計。
- セーブ名は ROM ごとに分ける。SD の ROM は拡張子込みのファイル名
  （`2048.gb` → `2048.gb.sav`）、APK 同梱 ROM は `bundled-<ヘッダのタイトル>`。
  別フォルダにある同名の ROM は、同じセーブを使う。
- 書き込み中に電源が切れても壊れないように、`.TMP` に書き終えてから置き換える。
- 以前の版は全 ROM が `game.sav`／`game.rtc` を共用していた。どの ROM のものか
  判別できないため自動では引き継がない。使うときは、PC で上の名前に変更する。

## 6. 入力マッピング（仮配置・調整前提）

| カメラ側 | GB側 |
| --- | --- |
| コントロールホイール ↑↓←→ | 十字 |
| 中央ボタン（Enter） | A |
| Fn | B |
| AEL | START |
| 再生（Play） | SELECT |
| MENU / ゴミ箱（Delete） | 保存して終了 |

実装は PMCADemo の `BaseActivity` の ScalarInput スキャンコード変換に倣う。
シャッター／フォーカス／動画ボタン等はアプリ内で消費しカメラ動作を抑止する。

## 7. 音声設計（結論: 出力不可のため一時断念）

データ経路自体は完成しているが、実機で音は出なかった。試したこと:

- gnuboy の `pcm.buf` は符号なし8bit。ネイティブ側で16bitへ変換し、
  リングバッファ経由で音声ライタースレッドが `AudioOutput.write()` へ渡す。
- 標準 `android.media.AudioTrack` を 22050 / 44100 / 48000Hz、モノラル／
  ステレオ、STREAM_MUSIC で試行。いずれも書き込み自体は成功し
  （カウンタ増加・ring排出を確認）、テスト音も含めて一切発音しない。
  カメラ側音量を最大にしても、ヘッドホン装着でも無音だった。
- 起動時のストリーム種別テスト音（SYSTEM/MUSIC/NOTIFICATION/ALARM、
  44100Hz・MODE_STATIC）でも全て無音だった。
- Sony純正アプリ（デコンパイル参照集19本）は標準AudioTrackを使わず、
  `com.sony.scalar.media.AudioTrack`（DSPのDeviceBuffer併用）を使うが、
  実機プローブで同クラスは ILCE-7R に存在しなかった（`AudioManager` と
  `DeviceBuffer` のみ存在）。音量等のSony APIも PF API 7以降が条件で
  本機は PF 2.3 世代のため使えない。

このため音声出力は不可能と判断し、2.5ではテスト音を無効化して
音声経路（リング＋ライタースレッド）は将来の再調査用に残してある。
当時の計測では、書き込みブロック自体がFPS律速だった時期もあり、
現在のリング分離方式では `pcm` は0.0〜0.3ms/fまで改善している。

## 8. ビルドとインストール手順

```bash
# 1) ネイティブ（NDK r10e）→ jniLibs へ .so 配置
# 2) APK（pmca-build Docker: Gradle 2.14.1 / AGP 2.2.3 / SDK10）
GBCAM_ROM=/path/to/game.gbc ./build-gbcam.sh

# 3) 署名の鍵が前回と違うときは、旧GBCamをカメラ側で削除する
#    （同じパッケージで鍵が違うと、上書きできずエラー100になる。
#      鍵はリポジトリ直下の .android/ に残り、2回目からも同じものを使う）
# 4) カメラを MTP 接続してインストール
pmca-console install --apk app/build/outputs/apk/app-debug.apk
# 5) USBを抜き、電源オフ→オンしてGBCamを起動
```

- コアのテストは実機なしで `tests/host/run.sh /path/to/2048.gb` で動かせる（Linux、gcc と JDK が必要）。
  ROM の切り替え、セーブの分離、一時停止、速度を確認する。GitHub Actions でも同じものを実行する。
- ネイティブソースは `src/main/jni` ではなく `native/` に置く
  （AGP 2.2 の自動NDK検出を避け、`ndk-build` を自前制御するため）。
- `Application.mk`: `APP_ABI=armeabi-v7a armeabi`、`APP_PLATFORM=android-10`。
- `Android.mk`: `-O3`、armeabi-v7a のみ
  `-mcpu=cortex-a5 -mtune=cortex-a5 -mfpu=vfpv3-d16 -mfloat-abi=softfp`
  （softfp で ABI互換を保ちつつFPU命令を有効化）。
  実機の `/proc/cpuinfo` Features は `vfpv3 vfpv3e16 vfpv4` を含み `neon` は無いため、
  NEON命令は使わない（使えばSIGILLになる）。

## 9. 既知の問題と回避策

| 問題 | 回避策・状態 |
| --- | --- |
| 署名の鍵が変わると上書きインストール不可（エラー100） | `.android/` の鍵を使い続ける。鍵が変わったときは旧アプリを削除してから入れる |
| SD上のROMを Java/native 双方で開けない（ENOENT） | Javaで読んでメモリ渡し。読めないときは一覧の「[同梱ROM]」を使う。根本原因（NTFSコピー由来かカメラ側メディア管理か）は未調査 |
| 内部ストレージへ2MiBコピーで ENOSPC | ROMはファイルコピーせずメモリ渡し。セーブは Java 経由SD同期 |
| 音声が出ない | 一時断念（§7）。データ経路は動作するが発音せず、Sony専用APIも本機に無い |
| フレームレートが低い（初期） | 解決。emu側60fpsを実機確認（表示は30Hzサンプリング）。内訳は§10参照 |

## 10. パフォーマンス改善計画（目標60fps）

0.7 時点は体感のみで数値が無いため、計測を先行させる。

1. **計測**（0.8にFPS表示を投入済み。区間計測は次版）
   - FPS（1秒窓）。次にネイティブ区間時間（CPU/LCD描画/音声mix/変換）を
     累積表示し、律速層を特定する。スロットル無効時の最大fps比較も行う。
2. **コンパイル最適化**（0.8投入済み・未検証）
   - `-O3`、softfp FPU。Thumb/ARM の比較もFPSで判定する。
3. **音声負荷の実験**
   - 無音でも毎フレーム `sound_mix()` が回る。計測で重ければ生成間引き等を検討。
4. **表示パス**
   - `Bitmap.setPixels` + ImageView 全面拡大描画が律速なら、SurfaceView
     直描き／フィルタ無効最近傍拡大／ネイティブ側整数拡大を比較する。
5. **コア最適化**（最終手段）
   - gnuboy CPUインタプリタのホットパス最適化（ARM asm コアはgnuboyに無い）。

### 実施結果（2.5時点）

- 計測（0.9〜1.2）で、律速はコアではなく `pcm_submit`（最大117ms）と
  `sys_sleep` のオーバーシュート（約12ms要求で123ms実測）の2点と特定した。
- 音声をリングバッファ＋専用ライタースレッドに分離（1.1〜）し、
  ペーシングはsleepもスピンもやめて上限なしにした（1.6）。
  スピン待ちはスレッド飢餓で悪化（約1fps）したため不採用。
- 描画はJavaビットマップ経路から `ANativeWindow` 直接描画に変更（2.0）。
  表示側は約30Hzで頭打ちだったため、隔フレーム表示（2.3）で
  エミュレーション側を約60fpsに戻した。実機ログでは emu 60.0fps、
  core平均3.6ms、snd 0.2ms、pcm 0.3ms、slp 0ms を確認した。
- 表示が30Hzなのは供給側（バッファ数制御APIなし、SF側の消費レート）の制約とみられ、
  60Hz表示の手がかりは得られていない。ゲーム速度と音声生成レートは
  60fps側に合わせてある。

## 11. 今後の課題

- [x] 区間計測の投入と律速特定、エミュレーション側60fps達成（2.3〜2.5）
- [x] 音声出力の可否調査（標準/Sony双方とも不可と結論、§7）
- [ ] SD ROM が読めない根本原因の解明（MTP転送ファイルなら読めるか等）。
      解明できれば assets 同梱なしで SD から複数ROMを選べるようにする
- [ ] キーマッピングの操作性調整（実機プレイ感に基づく）
- [ ] リリース時の整理: 診断テキスト（MainActivity）は残置、FPS表示も残置。
      ライセンス表記（NOTICE.md）の最新化
