# PMCAを2048倍楽しむ本 -暇つぶし編- サンプルコード

同人誌「PMCAを2048倍楽しむ本 -暇つぶし編-」（ぺんぎん海岸Z、コミックマーケット 109）で使うソースコードとスクリプトです。
本に出てくるコマンドを、このリポジトリを取得したディレクトリで、そのまま実行できるようにしてあります。

対象機は ILCE-7R（α7R）だけです。ほかの機種では試していません。カメラへのアプリのインストールは自己責任で行ってください。

## 中身

| 場所 | 中身 | 本の章 |
|---|---|---|
| `Dockerfile` | ビルド環境 `pmca-build`（JDK 8、Android SDK platform 10、build-tools 25.0.2、Gradle 2.14.1、NDK r10e） | 第 3 章・第 4 章 |
| `build-demo.sh` | [ma1co/PMCADemo](https://github.com/ma1co/PMCADemo) を取得して、APK を作る | 第 3 章 |
| `gradle-build.sh` | 上と下のビルドスクリプトから呼ばれる、Gradle の実行部分（直接は使わない） | − |
| `gbcam/` | GBCam（gnuboy を組み込んだ、カメラ上で動く Game Boy エミュレータ）と、そのビルドスクリプト | 第 4 章 |
| `rom/2048-gb/` | 2048-gb（Sanqui 氏の移植）を RGBDS 1.0.x 向けに直し、絵を描き直した改変版 | 第 4 章 |

## 用意するもの

- Docker（イメージは NDK 込みで 6 GB 弱になります）
- [PMCA-RE RELOADED](https://github.com/ma1co/Sony-PMCA-RE) の `pmca-console`（配布元から取得してください。このリポジトリには含みません）
- RGBDS 1.0.x（2048-gb をビルドするときだけ）

## 手順

### 第 3 章: ビルド環境を作り、PMCADemo を入れる

```bash
docker build -t pmca-build .
./build-demo.sh                 # 最後に APK のパスを表示する
pmca-console install --apk external/PMCADemo/app/build/outputs/apk/PMCADemo-debug-*.apk
```

`build-demo.sh` は PMCADemo を `external/` に取得し、`pmca-build` のコンテナの中で `gradle assembleDebug` を実行します。
PMCADemo が使っている jcenter はもう使えないので、取得した `build.gradle` の jcenter を、別のミラーに書き換えてからビルドします。
いつ実行しても同じものができるように、PMCADemo と OpenMemories-Framework は、動作を確かめた版に固定しています。書き換えたぶん、APK の名前の末尾に `-dirty` が付きます。

ダウンロードしたライブラリは、Docker のボリューム `pmca-gradle` に残し、2 回目からはそれを使います。
ミラーの一時的なエラーで取得に失敗したときは、自動で 3 回までやり直します。それでも失敗したら、時間をおいて同じコマンドを実行してください。

### 第 4 章: 2048.gb と GBCam を作る

```bash
cd rom/2048-gb
make            # -> 2048.gb
cd ../../gbcam
./build-gbcam.sh
pmca-console install --apk app/build/outputs/apk/app-debug.apk
```

`2048.gb` は SD カードのルートか `GBCAM/` フォルダに置きます。
APK に ROM を同梱したいときは、`GBCAM_ROM=/path/to/2048.gb ./build-gbcam.sh` のように指定します。
同梱した ROM は、アプリの一覧の先頭に「[同梱ROM]」と表示されます。SD カードの ROM が読めないときは、こちらを使ってください。

### 署名の鍵について

初回のビルドで、デバッグ用の署名の鍵がリポジトリ直下の `.android/` に作られます。2 回目からは同じ鍵を使います。
鍵が変わると、同じアプリの上書きインストールがエラー 100 で失敗します。そのときは、カメラ側で古いアプリを削除してから入れ直してください。
別の場所の鍵を使いたいときは、`PMCA_KEYSTORE_DIR` で指定します。`.android/` は公開しないでください（`.gitignore` 済み）。

## ROM について

このリポジトリには、ROM イメージもセーブデータも含みません。GBCam で動かすのは、自分でビルドした `2048.gb` だけを想定しています。

## ライセンス

場所ごとにライセンスが違います。

| 場所 | ライセンス |
|---|---|
| `gbcam/` | GPLv2（gnuboy を含むため。`gbcam/LICENSE`）。PMCADemo 由来のクラスは MIT、`native/xz/` は public domain。詳しくは `gbcam/NOTICE.md` |
| `rom/2048-gb/` のコード | zlib License（`rom/2048-gb/LICENSE`）。改変点は `rom/2048-gb/MODIFIED.md` |
| `rom/2048-gb/gfx/` の絵と `make_gfx.py` | CC0 1.0（`rom/2048-gb/gfx/LICENSE-CC0.txt`） |
| `Dockerfile`、`build-demo.sh`、`gradle-build.sh` | MIT License（`LICENSE`） |

本書の内容および筆者は、ソニーグループ株式会社およびその関連会社と一切関係ありません。
