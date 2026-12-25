# 改変について（Altered source version）

このディレクトリは Sanqui 氏の [2048-gb](https://github.com/Sanqui/2048-gb)
（コミット `e44f94f`、zlib License、`LICENSE` 参照）を、RGBDS 1.0.x でビルドできるように
書き直した**改変版**です。原作者による公式版ではありません。

## 変更点

- `NAME EQU value` → `DEF NAME EQU value`
- `SECTION ..., HOME[addr]` → `SECTION ..., ROM0[addr]`
- `name: MACRO` → `MACRO name`、`Coord = ...` → `REDEF Coord = ...`
- ラベル `TitleTilemapEnd` に欠けていたコロンを追加
- ROM ヘッダ領域（`$100`〜`$14F`）を 0 で埋めるよう `ds $150 - @, 0` を追加
  （リンク時のパディング値 `0xff` がヘッダに残り、CGB フラグ（`$143`）が 0xFF になるのを防ぐため）
- OAM DMA ルーチン: `ld [$ff00+$46], a` を `ldh [$ff46], a`、`ld [$ff00+c], a` を `ldh [c], a` に変更。
  RGBDS 1.0 では前者が3バイトの `ld [$ff46], a` になりルーチンが1バイト伸びて、HRAM への
  コピー長（`ld b, $a` の直書き）から `ret` がはみ出し暴走したため、長さを `DMARoutineEnd - DMARoutine` で計算するよう変更
- **グラフィックを全面的に描き直し**: `gfx/make_gfx.py` が、タイル・スプライト・タイトル画面のすべてを
  新規に生成する（自作の 5x7 ビットマップフォント）。元のタイル絵（beware / GOMF）は含まない。
  タイトルのタイルマップは `gfx/title_tilemap.inc` に生成し、`2048.asm` から `INCLUDE`。
  タイトルのクレジットも変更（旧: 「Tile gfx by beware&GOMF」）。バナーの文言は
  「Try again」→「Retry」、「Continue」→「Go on」。
- `InitGame` で `H_CONTINUING` を 0 に戻すよう変更（勝利後に続行すると、次のゲームから
  「You win!」が出なくなる、原作からの不具合の修正）
- `Makefile`: 古い `rgbfix` オプション（`-i XXXX -k XX`、タイトル末尾の空白）を整理

## ビルド

```
make        # RGBDS 1.0.x が必要（動作確認: v1.0.4）
```

## 未確認

- 動作確認済み: PyBoy で、タイトル→盤面→タイルの結合→スコア加算、ゲームオーバー・勝利のバナーを確認（新しい絵で再確認済み、2026-12-19）。
- 動作確認済み: GBCam が使う gnuboy コア（`native/gb`）を PC 上で画面出力のみのハーネスで動かし、
  同じ流れ（タイトル→盤面→プレイ）と、CGB 判定なし（`cgb=0`）、SRAM のハイスコア保存・復元を確認（2026-12-19）。
- 未確認: 実機（α7R）での動作、音（この ROM は音を使うか未確認）、実機での入力割当。
- 新しい絵（`gfx/` 以下の絵のデータと、それを生成する `make_gfx.py`）は **CC0 1.0**（`gfx/LICENSE-CC0.txt`）。
  それ以外（ゲームのコード）は原作者 Sanqui 氏の zlib License（`LICENSE`）のまま。
