# GBCam

Sony ILCE-7R (Android 2.3.7 / API 10) 向けの Game Boy / Game Boy Color
エミュレータアプリ。gnuboy コアを Android 用にフロントエンドを作り直して組み込む。

## gnuboy について

`native/gb/` 以下のコアは
[gnuboy](https://github.com/rofl0r/gnuboy)（commit
`4c2f6c441eb3b364e3c8e211ec39241718d5e189`、`Copyright (C) 2000-2001 Laguna
and Gilgamesh`、GPLv2）から vendoring したもの。ライセンス全文は
`native/GNUBOY-COPYING` にある。

GBCam 側の変更点:

- デスクトップ版 `main.c` / `menu.c` は使わず、`frontend.c` に Android 用
  sys バックエンド（video/input/sound stub）と JNI 入口を新規実装。
- `menu_exports` / `vid_exports` / `joy_exports` / `pcm_exports` の空スタブを
  `frontend.c` で提供（`exports.c` の参照用）。
- `gb/loader.c` の RAM サイズ表インデックス 5（64KiB、64KiB RAM のカートリッジ等）
  を 4 バンク → 8 バンクに修正（Pan Docs の表に合わせた）。
- `gb/loader.c` / `gb/loader.h` に、ROM をファイルではなくメモリから読み込む経路を追加。
- `gb/emu.c` / `gb/emu.h` に区間計測を追加し、フレームごとの待ち方を変更
  （ウィンドウに描画中は待たず、描画できないときだけ時刻を基準に待つ）。
- ブートROM（バイナリ）は同梱しない。`bootrom_load()` でファイルが無い場合は
  起動直後のレジスタ状態から開始する gnuboy の標準挙動を使う。

## ROM / セーブデータ

ROM イメージ（`.gb` / `.gbc`）やセーブデータ（`.sav` / `.rtc`）はリポジトリに
含まない（`.gitignore` 済み）。実機では SD カードのルートまたは `GBCAM/`
フォルダに置き、セーブは `GBCAM/saves/` に書き出される。

## 画面レイアウト・キー映射

PMCADemo（BaseActivity / ScalingBitmapView のパターン）に倣い、Sony の
画面サイズ／フレームバッファのアスペクト差補正と ScalarInput キー変換を行う。
キーマッピングは `EmuActivity.java` のコメント参照（実機での操作性で調整予定）。

## そのほかの由来とライセンス

GBCam 全体は gnuboy を含むため GPLv2 で配布する（`LICENSE`）。次の部分は、それぞれ元のライセンスのまま取り込んでいる。

- `BaseActivity.java` と `ScalingBitmapView.java` は
  [ma1co/PMCADemo](https://github.com/ma1co/PMCADemo)（MIT License、Copyright (c) 2015 ma1co）の
  同名クラスを元にしている。ライセンス全文は `LICENSE-PMCADemo.txt`。
- `native/xz/` は XZ Embedded（Lasse Collin、Igor Pavlov）。各ファイルの先頭にあるとおり public domain。
- ビルド時に JitPack から
  [OpenMemories-Framework](https://github.com/ma1co/OpenMemories-Framework)（`framework` と `stubs`）を取得する。
  リポジトリには含まない。
