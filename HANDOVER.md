# 引き継ぎメモ (HANDOVER)

このリポジトリは Railway 上の EaglercraftX サーバー (Paper 1.12.2) です。サービス名は eaglercraftx、ワールドはボリューム `/data` にあります。

## デプロイの流れ
- サービスは **system-chat ブランチ** からデプロイされます (main ではない)。PR の向き先は system-chat にすること。
- system-chat にマージすると自動で再デプロイされます。
- プラグインは Dockerfile の中でソースからビルドされ、起動のたびに `/data/plugins` へコピーされます (entrypoint.sh)。

## プラグイン
- `plugin/` : AdminTag (管理者タグ、/system、/refresh、Discord 連携など)
- `illusionstar/` : IllusionStar 1.4.0 (Maven 形式のソース。Dockerfile が javac で jar 化)
  - `/star` `/chess` `/illusion` `/illu` `/gomu` `/phantom` `/lotus`
  - `/luminosity` (別名 `/lumi`): Sol's RNG の Luminosity。`quick` で演出を飛ばす、`off` で解除、`use <技名>` で技を直接発動。
    右クリック=Annihilate / Shift+右クリック=Brilliance / F=Blinding Witness / Shift+F=Prism / Q=Lightspeed

## ローカルで検証する方法
paper-api 1.12.2 と bungeecord-chat を classpath に入れて `javac --release 8` でコンパイルできる。
実サーバーでの起動確認は `jars/paper-1.12.2-1620.jar` を使う (初回は Mojang から vanilla jar を取得)。

## 注意
- Luminosity の見た目はクライアントで確認していない。粒の位置や大きさは実際に見て調整が必要。
- ワールドはボリューム上のみ。プランが切れる前にバックアップを取ること。
- プロセスを止めるときは名前指定の pkill を使わず、PID で止める。
